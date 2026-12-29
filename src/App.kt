package rs.mediacore.tv

import android.app.Application
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONArray
import org.json.JSONObject
import rs.mediacore.alpha.Pipes.Entry

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        Profiles.load()
        Phones.start(this)
    }
    /** The whole app left the screen, so its pictures only take memory from others. */
    override fun onTrimMemory(level: Int) { super.onTrimMemory(level); if (level >= TRIM_MEMORY_UI_HIDDEN) Images.clear() }
    companion object {
        lateinit var app: App
            private set
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }
}

/** An item that was played, with the place where it stopped. */
data class Seen(val item: Entry, val at: Long, val length: Long, val time: Long = System.currentTimeMillis()) {
    /** The last minutes are usually credits, so such an item counts as watched. */
    val unfinished get() = length > 0 && at > 15_000 && at < length * 95 / 100
}
/** A row on a page, filled by a search. */
data class Topic(val title: String, val query: String, val source: String = Source.VIDEO)

fun Entry.json(): JSONObject = JSONObject().put("url", url).put("title", title).put("kind", kind).put("author", author).put("image", image).put("seconds", seconds).put("channel", channel)
fun JSONObject.entry() = Entry(optString("title"), getString("url"), getString("kind"), optString("author"), optString("image"), optLong("seconds", -1), optString("channel"))
fun <T> JSONArray.read(make: (JSONObject) -> T): List<T> = (0 until length()).mapNotNull { i -> runCatching { make(getJSONObject(i)) }.getOrNull() }
fun Entry.copy(kind: String) = Entry(title, url, kind, author, image, seconds, channel)

/** Everything the app remembers. All of it stays on the device, and what a guest does is never written. */
object Store {
    private var prefs: SharedPreferences? = null
    private fun write(change: SharedPreferences.Editor.() -> Unit) { prefs?.edit()?.apply(change)?.apply() }
    var saved by mutableStateOf(listOf<Entry>()); private set
    var follows by mutableStateOf(listOf<Entry>()); private set
    var history by mutableStateOf(listOf<Seen>()); private set
    var topics by mutableStateOf(listOf<Topic>()); private set
    var recent by mutableStateOf(listOf<String>()); private set
    /** Playlists that came from a phone. */
    var lists by mutableStateOf(listOf<Pair<String, List<Entry>>>()); private set
    /** Highest picture, or 0 to follow the speed of the connection. */
    var quality by mutableStateOf(0); private set
    /** Language of the subtitles, or empty. */
    var subtitles by mutableStateOf(""); private set
    var autoplay by mutableStateOf(true); private set
    /** What to skip: 0 nothing, 1 advertising, 2 also openings and endings. */
    var skip by mutableStateOf(1); private set
    /** Length of the videos in the program and the sources that are left out. */
    var length by mutableStateOf(0); private set
    var muted by mutableStateOf(setOf<String>()); private set

    /** @param from null for a guest, who starts with the default settings */
    fun load(from: SharedPreferences?) {
        prefs = from
        fun list(name: String) = runCatching { JSONArray(from?.getString(name, "[]") ?: "[]") }.getOrDefault(JSONArray())
        saved = list("saved").read { it.entry() }
        follows = list("follows").read { it.entry() }
        history = list("history").read { Seen(it.getJSONObject("item").entry(), it.optLong("at"), it.optLong("length"), it.optLong("time")) }
        topics = if (from?.contains("topics") == true) list("topics").read { Topic(it.getString("title"), it.getString("query"), it.optString("source", Source.VIDEO)) } else defaults
        lists = list("lists").read { it.getString("name") to it.getJSONArray("items").read { e -> e.entry() } }
        recent = list("recent").let { a -> List(a.length()) { a.optString(it) } }
        quality = from?.getInt("quality", 0) ?: 0
        subtitles = from?.getString("subtitles", "").orEmpty()
        autoplay = from?.getBoolean("autoplay", true) ?: true
        skip = from?.getInt("skip", 1) ?: 1
        length = from?.getInt("length", 0) ?: 0
        muted = from?.getStringSet("muted", emptySet()).orEmpty().toSet()
    }
    private fun put(name: String, value: JSONArray) = write { putString(name, value.toString()) }
    private fun List<Entry>.array() = JSONArray(map { it.json() })

    fun isSaved(url: String) = saved.any { it.url == url }
    fun save(e: Entry) { saved = if (isSaved(e.url)) saved.filter { it.url != e.url } else listOf(e) + saved; put("saved", saved.array()) }
    fun isFollowed(url: String) = follows.any { it.url == url }
    fun follow(e: Entry) { follows = if (isFollowed(e.url)) follows.filter { it.url != e.url } else follows + e; put("follows", follows.array()) }

    /** Adds a library from a phone. What is already here stays, and a playlist with the same name is replaced. */
    fun receive(newSaved: List<Entry>, newFollows: List<Entry>, newLists: List<Pair<String, List<Entry>>>): Int {
        val before = saved.size + follows.size
        saved = (saved + newSaved.filter { it.kind != Kind.CHANNEL }).distinctBy { it.url }.take(5000); put("saved", saved.array())
        follows = (follows + newFollows.filter { it.kind == Kind.CHANNEL }).distinctBy { it.url }.take(500); put("follows", follows.array())
        val full = newLists.filter { it.second.isNotEmpty() }.map { it.first to it.second.distinctBy { e -> e.url }.take(500) }.distinctBy { it.first }.take(50)
        storeLists(lists.filter { l -> full.none { it.first == l.first } } + full)
        return saved.size + follows.size - before + full.size
    }
    fun removeList(name: String) = storeLists(lists.filter { it.first != name })
    private fun storeLists(next: List<Pair<String, List<Entry>>>) { lists = next; put("lists", JSONArray(next.map { JSONObject().put("name", it.first).put("items", it.second.array()) })) }

    fun at(url: String) = history.find { it.item.url == url }?.takeIf { it.unfinished }?.at ?: 0L
    fun progress(url: String) = history.find { it.item.url == url }?.let { if (it.length > 0) (it.at.toFloat() / it.length).coerceIn(0f, 1f) else 0f } ?: 0f
    fun seen(s: Seen) { if (prefs == null) return; history = (listOf(s) + history.filter { it.item.url != s.item.url }).take(200); storeHistory() }
    fun forget(url: String) { history = history.filter { it.item.url != url }; storeHistory() }
    fun clearHistory() { history = emptyList(); storeHistory(); recent = emptyList(); put("recent", JSONArray()) }
    private fun storeHistory() = put("history", JSONArray(history.map { JSONObject().put("item", it.item.json()).put("at", it.at).put("length", it.length).put("time", it.time) }))

    fun addTopic(t: Topic) { if (topics.none { it.query.equals(t.query, true) && it.source == t.source }) keepTopics(listOf(t) + topics) }
    fun removeTopic(t: Topic) = keepTopics(topics - t)
    fun resetTopics() = keepTopics(defaults)
    private fun keepTopics(next: List<Topic>) { topics = next; put("topics", JSONArray(next.map { JSONObject().put("title", it.title).put("query", it.query).put("source", it.source) })) }

    fun searched(q: String) { if (prefs == null) return; recent = (listOf(q) + recent.filter { !it.equals(q, true) }).take(12); put("recent", JSONArray(recent)) }
    fun chooseQuality(q: Int) { quality = q; write { putInt("quality", q) } }
    fun chooseSubtitles(code: String) { subtitles = code; write { putString("subtitles", code) } }
    fun chooseAutoplay(on: Boolean) { autoplay = on; write { putBoolean("autoplay", on) } }

    fun chooseSkip(level: Int) { skip = level; write { putInt("skip", level) } }

    fun chooseLength(i: Int) { length = i; write { putInt("length", i) } }
    fun mute(id: String) { muted = if (id in muted) muted - id else muted + id; write { putStringSet("muted", muted) } }

    val defaults = listOf(
        Topic("Muzički spotovi", "official music video"),
        Topic("Domaći spotovi", "domaća muzika official video"),
        Topic("Dokumentarni filmovi", "dokumentarni film"),
        Topic("Koncerti", "full concert live"),
        Topic("Priroda", "nature documentary 4k"),
        Topic("Nauka i svemir", "space documentary"),
        Topic("Putovanja", "travel documentary"),
        Topic("Sport", "sport highlights"),
        Topic("Kuvanje", "recepti kuvanje"),
    )
}
