package rs.mediacore.tv

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import rs.mediacore.alpha.Pipes.Entry
import rs.mediacore.alpha.Pipes.Found
import kotlin.random.Random

/** One source of the program: a topic from the home page or a followed channel. */
class Feed(val id: String, val title: String, val open: () -> Found)

/** Length of the videos: 0 any, 1 up to 20 minutes, 2 longer. */
fun fits(e: Entry, length: Int) = when (length) { 1 -> e.seconds in 1..1200; 2 -> e.seconds > 1200; else -> true }

/** Takes from every source in turn, in a slightly different order each time, and never the same video twice. */
fun blend(lists: List<List<Entry>>, given: MutableSet<String>, random: Random): List<Entry> =
    mix(lists.map { l -> l.chunked(5).flatMap { it.shuffled(random) } }.shuffled(random)).filter { given.add(it.url) }

/** A channel made from chosen topics. It plays until somebody stops it. */
class Program(feeds: List<Feed>, private val length: Int, watched: Set<String>, private val random: Random = Random.Default) {
    private val next = feeds.map { it.open as (() -> Found)? }.toMutableList()
    private val given = watched.toMutableSet()

    /** The next part of the program, or an empty list when nothing is left. A source that does not answer waits for the next round. */
    suspend fun more(): List<Entry> {
        repeat(4) {
            val open = next.indices.filter { next[it] != null }.shuffled(random).take(6)
            if (open.isEmpty()) return emptyList()
            val lists = coroutineScope {
                open.map { i -> async {
                    val f = Source.ask(next[i]!!) ?: return@async emptyList()
                    next[i] = f.more?.let { m -> { m.load() } }
                    f.items.forScreen().filter { it.kind == Kind.VIDEO && fits(it, length) }
                } }.awaitAll()
            }
            val part = blend(lists, given, random)
            if (part.isNotEmpty()) return part
        }
        return emptyList()
    }

    companion object {
        /** A child gets only its approved channels. */
        fun feeds(): List<Feed> = (if (Profiles.child) emptyList() else Store.topics.filter { it.source == Source.VIDEO }.map { t -> Feed("t|${t.query}", t.title) { Source.find(t.source, t.query) } }) +
            Store.follows.map { c -> Feed("c|${c.url}", c.title) { Source.open(c) } }
        var busy by mutableStateOf(false); private set
        var failed by mutableStateOf(false); private set

        fun start(from: Main) {
            if (busy) return
            busy = true
            failed = false
            App.scope.launch {
                val p = Program(feeds().filter { it.id !in Store.muted }, Store.length, Store.history.filter { !it.unfinished }.map { it.item.url }.toSet())
                val first = p.more()
                busy = false
                if (first.isEmpty()) { failed = true; return@launch }
                Queue.program(p, first)
                from.show()
            }
        }
    }
}

@Composable fun Main.ProgramPage(page: Page) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 30.dp, end = 40.dp, top = 30.dp, bottom = 40.dp), Arrangement.spacedBy(10.dp)) {
    val feeds = Program.feeds()
    Text("Moj program", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Text(if (Profiles.child) "Pušta snimke sa tvojih kanala jedan za drugim." else "Tvoj TV kanal: pušta snimke iz izabranih tema i kanala, jedan za drugim, dok ga ne zaustaviš.", color = muted)
    if (feeds.isEmpty()) { Text(if (Profiles.child) "Roditelj još nije odobrio nijedan kanal." else "Dodaj red na početnu ili prati neki kanal, pa će se ovde pojaviti."); return@Column }
    val none = feeds.all { it.id in Store.muted }
    Knob("start", Icons.Play, if (Program.busy) "Sastavljam program…" else "Pusti program", Modifier.padding(vertical = 10.dp), first = true) { if (!none) Program.start(this@ProgramPage) }
    if (none) Text("Izaberi bar jednu temu ili kanal.", color = love)
    else if (Program.failed) Text("Nema snimaka za ovaj izbor, ili izvor ne odgovara. Probaj drugu dužinu ili drugu temu.", color = love)
    if (Profiles.child) return@Column
    @Composable fun Head(s: String) = Text(s, Modifier.padding(top = 14.dp, bottom = 2.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Head("Dužina snimaka")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { listOf("Bilo koja", "Do 20 minuta", "Duži od 20 minuta").forEachIndexed { i, s -> Knob("length|$i", null, s, on = Store.length == i) { Store.chooseLength(i) } } }
    Head("Teme i kanali")
    feeds.chunked(3).forEach { part -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { part.forEach { f -> (f.id !in Store.muted).let { on -> Knob("feed|${f.id}", if (on) Icons.Check else Icons.Add, f.title, on = on) { Store.mute(f.id) } } } } }
}
