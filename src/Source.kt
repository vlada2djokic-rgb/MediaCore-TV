package rs.mediacore.tv

import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import rs.mediacore.alpha.Pipes
import rs.mediacore.alpha.Pipes.Entry
import rs.mediacore.alpha.Pipes.Found
import java.io.ByteArrayOutputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection

/** Kinds of items. The first three come from [Pipes]. */
object Kind {
    const val VIDEO = "Snimak"
    const val CHANNEL = "Kanal"
    const val LIST = "Lista"
    /** Only the sound is played, over a cover. */
    const val SONG = "Pesma"
    const val RADIO = "Radio"
    fun playable(kind: String) = kind == VIDEO || kind == SONG || kind == RADIO
}

object Source {
    const val VIDEO = "YouTube"
    const val RADIO = "Radio"
    /** Radio stations of one country. The query is its two letter code. */
    const val COUNTRY = "Radio države"
    const val GENRE = "Radio žanr"
    /** What can be searched. */
    val all = listOf(VIDEO, RADIO)
    /** Why the last request failed, short, for the message on the screen. */
    var reason = ""; private set

    fun find(source: String, query: String): Found = when (source) {
        RADIO -> Found("", stations("name=${Uri.encode(query)}"), null)
        COUNTRY -> Found("", stations("countrycode=${Uri.encode(query)}"), null)
        GENRE -> Found("", stations("tag=${Uri.encode(query)}"), null)
        else -> Pipes.search(source, query)
    }
    fun open(e: Entry): Found = Pipes.open(e)

    private fun stations(filter: String) = JSONArray(String(download("https://de1.api.radio-browser.info/json/stations/search?hidebroken=true&is_https=true&limit=60&order=clickcount&reverse=true&$filter"))).stations()

    fun download(address: String, limit: Int = 8_000_000): ByteArray {
        require(address.startsWith("https://"))
        val c = URL(address).openConnection() as HttpsURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "MediaCore TV")
        try {
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val b = ByteArray(16384)
                while (true) { val n = input.read(b); if (n < 0) break; require(out.size() + n < limit); out.write(b, 0, n) }
            }
            return out.toByteArray()
        } finally { c.disconnect() }
    }

    /** Runs a request off the main thread. Returns null when the source does not answer. */
    suspend fun <T> ask(what: () -> T): T? = withContext(Dispatchers.IO) {
        try { what() } catch (e: CancellationException) { throw e } catch (e: Exception) { failed(e) } catch (e: LinkageError) { failed(e) }
    }
    private fun failed(e: Throwable): Nothing? {
        Log.w("MediaCoreTV", "Source failed", e)
        val from = generateSequence(e) { it.cause }.last()
        reason = when { Pipes.reason(e) == "captcha" -> "YouTube odbija zahteve"; from is UnknownHostException -> "nema interneta"; from is SocketTimeoutException -> "spora veza"; else -> from.javaClass.simpleName }
        return null
    }
}

fun JSONArray.stations(): List<Entry> = read { o: JSONObject ->
    val about = listOf(o.optString("country"), o.optString("tags").substringBefore(',')).filter { it.isNotBlank() }.joinToString(" • ")
    Entry(o.optString("name").trim(), o.optString("url_resolved"), Kind.RADIO, about, o.optString("favicon").takeIf { it.startsWith("https://") }.orEmpty())
}.filter { it.url.startsWith("https://") && it.title.isNotEmpty() }.distinctBy { it.url }

/** Vertical clips do not suit a big screen. Items without a known length stay, because they can be live. */
fun List<Entry>.forScreen() = filter { it.kind == Kind.SONG || it.kind == Kind.RADIO || it.kind == Kind.VIDEO && it.seconds !in 1..60 }

/** One row of items. It loads when it is first shown and keeps the result, so moving between pages does not ask again. */
class Shelf(val id: String, val title: String, val removable: Topic? = null, private val load: () -> List<Entry>) {
    var items by mutableStateOf<List<Entry>?>(null); private set
    var failed by mutableStateOf(false); private set
    private var time = 0L
    private var busy = false
    private companion object { val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    /** Runs apart from the page, so a row that leaves the screen still gets its items. */
    fun fill(again: Boolean = false) {
        if (busy || !again && items != null && System.currentTimeMillis() - time < 30 * 60_000) return
        busy = true
        failed = false
        scope.launch {
            try {
                val found = Source.ask(load)
                if (found != null) { Log.i("MediaCoreTV", "Row $id: ${found.size}"); items = found; time = System.currentTimeMillis() } else if (items == null) failed = true
            } finally { busy = false }
        }
    }
}

object Shelves {
    private val known = HashMap<String, Shelf>()
    fun of(t: Topic): Shelf = known.getOrPut("${t.source}:${t.query}") { Shelf("${t.source}:${t.query}", t.title, t) { Source.find(t.source, t.query).items.forScreen() } }

    /** The newest videos of one channel. */
    fun channel(c: Entry): Shelf = known.getOrPut("channel:${c.url}") { Shelf("channel:${c.url}", c.title) { Source.open(c).items.forScreen() } }

    /** Loads the rows that had no answer, for example because the television started before its network. */
    fun retry() = known.values.filter { it.failed }.forEach { it.fill() }

    /** The newest item of every followed channel comes first, then the second one, and so on. */
    fun news(channels: List<Entry>): Shelf = known.getOrPut("news:" + channels.joinToString { it.url }) {
        Shelf("news", "Novo na kanalima koje pratiš") {
            val lists = channels.take(12).mapNotNull { c -> runCatching { Source.open(c).items.forScreen().take(6) }.getOrNull() }
            if (lists.isEmpty()) error("No channel answered")
            mix(lists)
        }
    }
    val radio = listOf(
        Topic("Srbija", "RS", Source.COUNTRY),
        Topic("Bosna i Hercegovina", "BA", Source.COUNTRY),
        Topic("Hrvatska", "HR", Source.COUNTRY),
        Topic("Najslušanije u svetu", "", Source.RADIO),
        Topic("Pop", "pop", Source.GENRE),
        Topic("Rok", "rock", Source.GENRE),
        Topic("Osamdesete", "80s", Source.GENRE),
        Topic("Elektronska", "dance", Source.GENRE),
        Topic("Džez", "jazz", Source.GENRE),
        Topic("Klasična", "classical", Source.GENRE),
    )
}
fun <T> mix(lists: List<List<T>>): List<T> = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }
