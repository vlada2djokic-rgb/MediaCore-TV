package rs.mediacore.tv

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Grows while the key is held, so a long film can be crossed quickly. */
fun step(repeats: Int): Long = when { repeats < 6 -> 10_000; repeats < 16 -> 30_000; else -> 60_000 }

/** Full screen playback. It ends together with the screen. */
class PlayerActivity : ComponentActivity() {
    companion object {
        /** The player on the screen, for the phone. */
        var open: Engine? = null; private set
        private const val MORE = "Još 30 minuta"
        /** Keys that Android would otherwise give to the player itself. */
        private val media = listOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_HEADSETHOOK)
    }
    private var engine by mutableStateOf<Engine?>(null)
    /** Buttons are visible. */
    private var controls by mutableStateOf(false)
    /** An open list: quality, subtitles or speed. */
    private var menu by mutableStateOf("")
    /** Chosen place while the arrows are pressed, or -1. */
    private var target by mutableLongStateOf(-1L)
    private var touched by mutableLongStateOf(0L)
    private var stopped = -1L
    private var seeking: Job? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // Android ended the process and the queue is gone.
        if (Queue.current == null) return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        fullScreen()
        setContent { Theme { engine?.let { Screen(it) } } }
    }
    override fun onStart() {
        super.onStart()
        if (Queue.current != null && engine == null) engine = Engine(this, lifecycleScope) { finish() }.also { open = it; it.start(stopped); if (it.item?.kind != Kind.VIDEO) controls = true }
    }
    override fun onStop() {
        stopped = engine?.close() ?: -1
        if (open === engine) open = null
        engine = null
        HomeRow.refresh()
        super.onStop()
    }

    /** Remembers the chosen button while a list is open over it. */
    private val bar = Page("player", over = true)

    private fun show() { if (!controls) bar.wants = "play"; controls = true; touched = System.currentTimeMillis() }
    private fun closeMenu() { menu = ""; bar.wants = if (controls) bar.focused else null; show() }

    private fun move(e: Engine, by: Int, repeats: Int) {
        if (e.live || e.length <= 0) return show()
        target = ((if (target >= 0) target else e.position) + by * step(repeats)).coerceIn(0, e.length)
        touched = System.currentTimeMillis()
        // Load only the last chosen place.
        seeking?.cancel()
        seeking = lifecycleScope.launch { delay(500); e.seek(target); target = -1 }
    }

    // The function is public in Android. The library only marks its own copy as internal.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val e = engine ?: return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        val once = down && event.repeatCount == 0
        e.touched = android.os.SystemClock.elapsedRealtime()
        // Only the message about the time is on the screen, and its digits.
        if (e.state == Engine.State.TIME) {
            if (event.keyCode in media) return true
            if (event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_ESCAPE) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) { if (menu.isNotEmpty()) menu = "" else finish() }
            return true
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_SPACE -> { if (once) { e.toggle(); show() }; return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (once) { e.player.play(); show() }; return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (once) { e.player.pause(); show() }; return true }
            KeyEvent.KEYCODE_MEDIA_STOP -> { if (once) finish(); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> { if (once) e.next(); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (once) e.previous(); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down) move(e, 1, event.repeatCount); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) move(e, -1, event.repeatCount); return true }
            KeyEvent.KEYCODE_CAPTIONS -> { if (once && e.item?.kind == Kind.VIDEO) menu = "Titl"; return true }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                // Act on release: a press that closes this screen must not reach the one under it.
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) when { menu.isNotEmpty() -> closeMenu(); controls && e.item?.kind == Kind.VIDEO && e.state != Engine.State.FAILED -> controls = false; else -> finish() }
                return true
            }
        }
        if (controls || menu.isNotEmpty() || e.state == Engine.State.FAILED) { if (down) bar.moved(event); touched = System.currentTimeMillis(); return super.dispatchKeyEvent(event) }
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { if (once) { e.toggle(); wait = true }; if (event.action == KeyEvent.ACTION_UP && wait) { wait = false; show() } }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (once && e.skipped != null) e.unskip() else if (down) move(e, -1, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) move(e, 1, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> if (event.action == KeyEvent.ACTION_UP) show()
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }
    /** The buttons appear after OK is released. Otherwise the release would press one of them. */
    private var wait = false

    @Composable private fun Screen(e: Engine) {
        val item = e.item ?: return
        val video = item.kind == Kind.VIDEO
        // Songs and stations have no picture to cover, so their buttons stay.
        LaunchedEffect(controls, touched, e.playing, menu) { if (controls && e.playing && menu.isEmpty() && video) { delay(5000); controls = false } }
        Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) {
            if (video) {
                BoxWithConstraints(Modifier.fillMaxSize(), Alignment.Center) {
                    val wide = maxWidth / maxHeight > e.ratio
                    AndroidView({ SurfaceView(it).also { v -> v.isFocusable = false; e.player.setVideoSurfaceView(v) } }, (if (wide) Modifier.fillMaxHeight() else Modifier.fillMaxWidth()).aspectRatio(e.ratio, wide), onRelease = { })
                }
                // Hide the last picture of the previous item.
                if (e.state == Engine.State.LOADING && e.height == 0) Box(Modifier.fillMaxSize().background(Color.Black))
                if (e.cues.isNotEmpty()) Text(e.cues, Modifier.align(Alignment.BottomCenter).padding(bottom = if (controls) 312.dp else 44.dp).widthIn(max = 760.dp).background(Color(0xa6000000), RoundedCornerShape(6.dp)).padding(horizontal = 12.dp, vertical = 5.dp),
                    style = TextStyle(color = Color.White, fontSize = 26.sp, lineHeight = 33.sp, textAlign = TextAlign.Center, fontWeight = FontWeight.Medium))
            } else Cover(e)
            when (e.state) {
                Engine.State.FAILED -> Column(Modifier.background(Color(0xd9141518), RoundedCornerShape(20.dp)).padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CompositionLocalProvider(LocalPage provides remember(e.item) { Page("failed", over = true) }) {
                        Text(e.reason, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(item.title, Modifier.padding(top = 6.dp, bottom = 22.dp), color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Knob("retry", Icons.Retry, "Pokušaj ponovo", first = true) { e.retry() }
                            if (Queue.index < Queue.items.size - 1) Knob("skip", Icons.Next, "Sledeći") { e.next() }
                        }
                    }
                }
                Engine.State.TIME -> Column(Modifier.fillMaxSize().background(back), Arrangement.Center, Alignment.CenterHorizontally) {
                    CompositionLocalProvider(LocalPage provides remember(menu) { Page("time", over = true) }) {
                        Icon(Icons.Timer, null, Modifier.size(64.dp), tint = accent)
                        Text("Za danas je dosta gledanja", Modifier.padding(top = 18.dp), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        Text("Vidimo se sutra!", Modifier.padding(top = 6.dp, bottom = 26.dp), color = muted, style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Knob("leave", Icons.Back, "Izađi", first = true) { finish() }
                            Knob("more", Icons.Lock, "Još 30 minuta") { menu = MORE }
                        }
                    }
                }
                Engine.State.OFFLINE -> Text("Nema interneta. Nastavlja se kad se veza vrati.", Modifier.background(Color(0xd9141518), RoundedCornerShape(16.dp)).padding(26.dp, 18.dp), style = MaterialTheme.typography.titleMedium)
                else -> if (e.buffering || e.state == Engine.State.LOADING) CircularProgressIndicator(Modifier.size(58.dp), color = paper, strokeWidth = 5.dp)
            }
            val visible = e.state != Engine.State.FAILED && e.state != Engine.State.TIME
            AnimatedVisibility(e.skipped != null && !controls && target < 0, Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 48.dp), fadeIn(), fadeOut()) {
                Column(Modifier.background(Color(0xe6141518), RoundedCornerShape(14.dp)).padding(20.dp, 12.dp)) {
                    Text("Preskočeno: ${Skips.names[e.skipped?.kind] ?: "reklama"}", fontWeight = FontWeight.SemiBold)
                    Text("Strelica levo vraća nazad", color = muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            AnimatedVisibility(visible && (controls || target >= 0 || e.state == Engine.State.LOADING && video), Modifier.align(Alignment.BottomCenter), fadeIn(), fadeOut()) { Bottom(e) }
        }
        if (menu.isNotEmpty()) Menu(e)
    }

    @Composable private fun Cover(e: Engine) {
        val item = e.item ?: return
        Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
            Picture(item.image, "", Modifier.fillMaxSize(), 320)
            Box(Modifier.fillMaxSize().background(Color(0xdd0c0d0f)))
            Row(Modifier.padding(top = 70.dp, start = 60.dp, end = 60.dp).fillMaxWidth(), Arrangement.spacedBy(36.dp), Alignment.CenterVertically) {
                Picture(item.image, item.title, Modifier.size(230.dp).clip(RoundedCornerShape(18.dp)), 720)
                Column(Modifier.weight(1f)) {
                    Text(item.title, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(item.author, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleLarge, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable private fun Bottom(e: Engine) {
        val item = e.item ?: return
        val video = item.kind == Kind.VIDEO
        CompositionLocalProvider(LocalPage provides bar) {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, .35f to Color(0xb3000000), 1f to Color(0xf2000000))).padding(top = 60.dp, bottom = 26.dp)) {
                if (video) Column(Modifier.padding(horizontal = 48.dp)) {
                    Text(item.title.ifBlank { e.media?.title.orEmpty() }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(listOf(item.author.ifBlank { e.media?.author.orEmpty() }, if (e.height > 0) qualityName(e.height) else "", e.chapters.lastOrNull { it.start <= e.position }?.title.orEmpty()).filter { it.isNotBlank() }.joinToString("   •   "), color = muted, maxLines = 1)
                }
                if (target >= 0) Glance(e, target)
                Timeline(e, Modifier.padding(horizontal = 48.dp, vertical = 12.dp))
                if (controls) {
                    Row(Modifier.padding(horizontal = 48.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                        Knob("previous", Icons.Previous, "Prethodni", showTitle = false) { e.previous() }
                        Knob("play", if (e.playing || e.buffering) Icons.Pause else Icons.Play, if (e.playing || e.buffering) "Pauza" else "Pusti", first = true) { e.toggle() }
                        Knob("next", Icons.Next, "Sledeći", showTitle = false) { e.next() }
                        Spacer(Modifier.width(10.dp))
                        if (!Profiles.child) Knob("save", if (Store.isSaved(item.url)) Icons.Heart else Icons.HeartEmpty, "Sačuvaj", on = Store.isSaved(item.url), showTitle = false) { Store.save(item) }
                        if (video) {
                            if (!e.live) Knob("subtitles", Icons.Subtitles, "Titl", on = Store.subtitles.isNotEmpty() && e.media?.subs?.any { it.code == Store.subtitles } == true) { menu = "Titl" }
                            if (e.chapters.isNotEmpty()) Knob("chapters", Icons.Queue, "Poglavlja") { menu = "Poglavlja" }
                            Knob("quality", Icons.Settings, if (Store.quality == 0) "Kvalitet" else qualityName(Store.quality)) { menu = "Kvalitet" }
                            if (!e.live) Knob("speed", Icons.Speed, if (e.speed == 1f) "Brzina" else speedName(e.speed), on = e.speed != 1f) { menu = "Brzina" }
                        }
                    }
                    Next(e)
                }
            }
        }
    }

    /** The rest of the queue. When there is none, what the source suggests. */
    @OptIn(ExperimentalFoundationApi::class)
    @Composable private fun Next(e: Engine) {
        val rest = Queue.items.drop(Queue.index + 1)
        // What the source suggests is not from approved channels.
        val list = if (Profiles.child) rest else rest.ifEmpty { e.media?.related.orEmpty().filter { it.kind == Kind.VIDEO }.map { if (e.item?.kind == Kind.SONG) it.copy(Kind.SONG) else it }.forScreen() }
        if (list.isEmpty()) return
        Text(if (rest.isEmpty()) "Slično" else if (Queue.program != null) "Moj program" else "Sledeće", Modifier.padding(start = 48.dp, top = 16.dp, bottom = 2.dp), style = MaterialTheme.typography.titleSmall, color = muted)
        CompositionLocalProvider(LocalBringIntoViewSpec provides pivot(48.dp)) {
            LazyRow(state = rememberLazyListState(), contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                itemsIndexed(list, key = { _, i -> i.url }) { i, next ->
                    val wide = next.kind == Kind.VIDEO
                    Choice("n|${next.url}", { bar.wants = "play"; if (rest.isEmpty()) e.jump(list, i) else e.ahead(i + 1) }, label = next.title) { focused ->
                        Row(Modifier.width(270.dp).background(if (focused) paper else panel).height(66.dp), verticalAlignment = Alignment.CenterVertically) {
                            Picture(next.image, next.title, Modifier.fillMaxHeight().aspectRatio(if (wide) 16 / 9f else 1f))
                            Text(next.title, Modifier.padding(horizontal = 10.dp), color = if (focused) ink else paper, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }

    /** A small picture and the chapter of the chosen place, above the line. */
    @Composable private fun Glance(e: Engine, at: Long) = BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 48.dp)) {
        val frames = e.media?.frames
        val place = frames?.at(at)
        val chapter = e.chapters.lastOrNull { it.start <= at }?.title.orEmpty()
        if (place == null && chapter.isEmpty()) return@BoxWithConstraints
        val address = place?.let { frames.sheets[it[0]] }.orEmpty()
        // The last sheet stays until the next one arrives, so the picture does not blink.
        var sheet by remember(e.item) { mutableStateOf<Pair<String, ImageBitmap>?>(null) }
        LaunchedEffect(address) { if (address.isNotEmpty()) withContext(Dispatchers.IO) { Images.load(address, 4096) }?.let { sheet = address to it.asImageBitmap() } }
        val width = 232.dp
        val x = ((maxWidth - 120.dp) * (at.toFloat() / maxOf(1, e.length)) + 60.dp - width / 2).coerceIn(0.dp, maxWidth - width)
        Column(Modifier.offset(x = x).width(width), horizontalAlignment = Alignment.CenterHorizontally) {
            val ready = sheet?.takeIf { it.first == address }?.second
            if (place != null) Canvas(Modifier.fillMaxWidth().aspectRatio(16 / 9f).clip(RoundedCornerShape(10.dp)).background(panel)) {
                if (ready != null) drawImage(ready, IntOffset(place[1] * frames.width, place[2] * frames.height), IntSize(frames.width, frames.height), dstSize = IntSize(size.width.toInt(), size.height.toInt()))
            }
            if (chapter.isNotEmpty()) Text(chapter, Modifier.padding(top = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
        }
    }

    @Composable private fun Timeline(e: Engine, modifier: Modifier) = Row(modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        if (e.live) { Box(Modifier.background(love, RoundedCornerShape(5.dp)).padding(horizontal = 9.dp, vertical = 2.dp)) { Text("UŽIVO", color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }; return@Row }
        val at = if (target >= 0) target else e.position
        // The length from the search is shown until the player finds the exact one.
        val length = if (e.length > 0) e.length else maxOf(0, e.item?.seconds ?: 0) * 1000
        val total = if (length > 0) length else Long.MAX_VALUE
        Text(clock(at), Modifier.widthIn(min = 52.dp), fontWeight = if (target >= 0) FontWeight.Bold else FontWeight.Normal, color = if (target >= 0) accent else paper)
        Box(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x55ffffff))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth((e.buffered.toFloat() / total).coerceIn(0f, 1f)).background(Color(0x55ffffff)))
            Box(Modifier.fillMaxHeight().fillMaxWidth((at.toFloat() / total).coerceIn(0f, 1f)).background(accent))
            // Skipped parts are red and chapters are divided by gaps.
            if (e.length > 0) Canvas(Modifier.fillMaxSize()) {
                e.skips.forEach { s -> drawRect(love, Offset(size.width * s.from / e.length, 0f), Size(size.width * (s.to - s.from) / e.length, size.height)) }
                e.chapters.drop(1).forEach { c -> drawRect(Color.Black, Offset(size.width * c.start / e.length - 1.5.dp.toPx(), 0f), Size(3.dp.toPx(), size.height)) }
            }
        }
        Text(clock(length))
    }

    @Composable private fun Menu(e: Engine) = SidePanel(menu) {
        fun close() = closeMenu()
        when (menu) {
            MORE -> PinPad("Unesi PIN roditelja") { menu = ""; Profiles.extend(); e.resume() }
            "Kvalitet" -> {
                // 0 is known only after the list arrives. Offer everything until then.
                val known = e.media?.save.orEmpty().filter { it.video }.maxOfOrNull { it.quality } ?: 0
                qualities.filter { it == 0 || known == 0 || it <= known }.forEach { q -> Line("q$q", qualityName(q), on = q == Store.quality, first = q == Store.quality) { Store.chooseQuality(q); close(); e.reload() } }
            }
            "Titl" -> {
                val subs = e.media?.subs.orEmpty()
                val chosen = Store.subtitles.takeIf { c -> subs.any { it.code == c } }.orEmpty()
                Line("none", "Bez titla", on = chosen.isEmpty(), first = chosen.isEmpty()) { Store.chooseSubtitles(""); close(); e.reload() }
                subs.forEach { s -> Line("s|${s.code}", s.name.replaceFirstChar { it.uppercase() } + if (s.auto) " (automatski)" else "", on = s.code == chosen, first = s.code == chosen) { Store.chooseSubtitles(s.code); close(); e.reload() } }
                if (subs.isEmpty()) Text("Ovaj video nema titlove.", Modifier.padding(14.dp), color = muted)
            }
            "Poglavlja" -> {
                val now = e.chapters.indexOfLast { it.start <= e.position }
                e.chapters.forEachIndexed { i, c -> Line("c$i", "${clock(c.start)}   ${c.title}", on = i == now, first = i == maxOf(0, now)) { e.seek(c.start); close() } }
            }
            "Brzina" -> listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { s -> Line("v$s", speedName(s), on = s == e.speed, first = s == e.speed) { e.changeSpeed(s); close() } }
        }
    }
    private fun speedName(s: Float) = (if (s % 1 == 0f) "${s.toInt()}" else "$s".replace('.', ',')) + "×"
}
