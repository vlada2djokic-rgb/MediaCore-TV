package rs.mediacore.tv

import android.annotation.SuppressLint
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rs.mediacore.alpha.Pipes.Entry

/** Boxes made for phones show the system bars also on a television. */
fun ComponentActivity.fullScreen() {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    WindowInsetsControllerCompat(window, window.decorView).apply { hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }
}

/** The open pages. The player is a separate activity, so the page under it keeps its place. */
object Nav {
    const val HOME = "Početna"
    const val PROGRAM = "Moj program"
    private const val SEARCH = "Pretraga"
    class Tab(val name: String, val icon: ImageVector)
    private val every = listOf(Tab("Početna", Icons.Home), Tab(PROGRAM, Icons.Tv), Tab("Pretraga", Icons.Search), Tab("Radio", Icons.Radio), Tab("Biblioteka", Icons.Library), Tab("Podešavanja", Icons.Settings))
    /** A child has no search, radio or settings. */
    val tabs get() = if (Profiles.child) every.take(2) else every
    private var roots = every.associate { it.name to Page(it.name) }
    private var stack by mutableStateOf(listOf(roots.getValue("Početna")))
    /** The last pressed key was the left arrow, the only way into the main menu. */
    var left = false
    /** An item with an open menu. */
    var menu by mutableStateOf<Entry?>(null)
    /** Another panel, for example the changes of a profile. */
    class Panel(val title: String, val content: @Composable () -> Unit)
    var panel by mutableStateOf<Panel?>(null); private set
    fun panel(title: String, content: @Composable () -> Unit) { menu = null; panel = Panel(title, content) }

    /** A panel lies over the page. */
    val covered get() = menu != null || panel != null || Profiles.asking || Updates.offered != null

    val page get() = stack.last()
    val deep get() = stack.size > 1

    private fun show(next: List<Page>) { next.last().let { it.wants = it.focused.ifEmpty { Page.FIRST } }; stack = next }
    fun go(tab: String) = show(listOf(roots.getValue(tab)))
    fun open(e: Entry) { menu = null; show(stack + Page(page.tab, e)) }
    /** A search typed on the phone. */
    fun search(text: String) { menu = null; if (page.tab != SEARCH || deep) go(SEARCH); Finder.query = text; Finder.source = Source.VIDEO; Finder.search(page) }
    fun back() = show(stack.dropLast(1))
    /** Closes the menu and gives the focus back to its item. */
    /** Another person has their own pages. */
    fun reset() { roots = every.associate { it.name to Page(it.name) }; menu = null; panel = null; stack = listOf(roots.getValue(HOME)) }
    fun closeMenu() { menu = null; panel = null; page.wants = page.focused }
}

class Main : ComponentActivity() {
    companion object { private var alive = 0 }
    private var leaving = false
    /** Closes the app and gives all its memory back. Android alone would keep the process for a faster return. */
    fun leave() { leaving = true; finishAndRemoveTask() }
    override fun onDestroy() {
        super.onDestroy()
        alive--
        if (!isFinishing) return
        Profiles.leave()
        if (!leaving) return
        App.scope.launch {
            // The settings are already written: Android waits for them in onStop.
            withContext(Dispatchers.IO) { Updates.atExit() }
            delay(400)
            // The person opened the app again in the meantime.
            if (alive == 0) android.os.Process.killProcess(android.os.Process.myPid())
        }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        alive++
        if (state == null) wish(intent)
        fullScreen()
        setContent { Theme { Screen() } }
        App.scope.launch(Dispatchers.IO) { Images.trim() }
    }

    // The function is public in Android. The library only marks its own copy as internal.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) { Nav.left = event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT; Nav.page.moved(event) }
        return super.dispatchKeyEvent(event)
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) {
            if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) lifecycleScope.launch { Shelves.retry(); Phones.locate() }
        }
    }
    override fun onStart() { super.onStart(); Profiles.resumed(); Updates.check(false); getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network) }
    override fun onStop() { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network); super.onStop(); Profiles.paused() }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); wish(intent) }
    /** An item chosen on the home screen of the television. Only items from the history are accepted. */
    private fun wish(intent: Intent) {
        if (intent.action != HomeRow.CONTINUE) return
        val url = intent.getStringExtra("url") ?: return
        Profiles.with(intent.getStringExtra("profile").orEmpty()) { Store.history.find { it.item.url == url }?.let { play(it.item, listOf(it.item)) } }
    }

    /** Plays an item. The rest of its row becomes the queue. */
    fun play(e: Entry, all: List<Entry>) {
        val queue = all.filter { it.kind == e.kind }.let { if (it.any { o -> o.url == e.url }) it else listOf(e) }
        Queue.set(queue, queue.indexOfFirst { it.url == e.url })
        show()
    }
    fun show() = startActivity(Intent(this, PlayerActivity::class.java))
    fun choose(e: Entry, all: List<Entry>) = if (Kind.playable(e.kind)) play(e, all) else Nav.open(e)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable private fun Main.Screen() {
    val modes = LocalInputModeManager.current
    // A television has no touch screen, but some boxes start in touch mode and then nothing can take the focus.
    LaunchedEffect(Unit) { modes.requestInputMode(InputMode.Keyboard) }
    val page = Nav.page
    // One press too many must not close the app.
    var sure by remember { mutableStateOf(false) }
    LaunchedEffect(sure) { if (sure) { delay(3000); sure = false } }
    BackHandler { if (Profiles.asking) { if (Profiles.closable) Profiles.dismiss() else leave() } else if (Nav.menu != null || Nav.panel != null) Nav.closeMenu() else if (Updates.offered != null) Updates.later() else if (Nav.deep) Nav.back() else if (page.tab != "Početna") Nav.go("Početna") else if (sure) leave() else sure = true }
    Box(Modifier.fillMaxSize().background(back)) {
        CompositionLocalProvider(LocalPage provides page) {
            Behind(page)
            Fallback(page)
            Box(Modifier.fillMaxSize().padding(start = 76.dp)
                // Only the left arrow leads into the main menu.
                .focusProperties { exit = { if (it == FocusDirection.Up || it == FocusDirection.Down) FocusRequester.Cancel else FocusRequester.Default } }.focusGroup()) {
                key(page) {
                    when {
                        page.item != null -> Listing(page, page.item)
                        page.tab == Nav.PROGRAM -> ProgramPage(page)
                        page.tab == "Pretraga" -> SearchPage(page)
                        page.tab == "Radio" -> RadioPage(page)
                        page.tab == "Biblioteka" -> LibraryPage(page)
                        page.tab == "Podešavanja" -> SettingsPage(page)
                        else -> HomePage(page)
                    }
                }
            }
            Rail(page)
        }
        Nav.menu?.let { ItemMenu(it) }
        Nav.panel?.let { p -> key(p) { SidePanel(p.title) { p.content() } } }
        if (Nav.menu == null && Nav.panel == null && !Profiles.asking && !Profiles.child) Updates.offered?.let { UpdatePanel(it) }
        if (Profiles.asking) Gate()
        else if (sure) Text("Pritisni Nazad još jednom za izlaz", Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp).background(Color(0xf52a2c31), androidx.compose.foundation.shape.RoundedCornerShape(22.dp)).padding(22.dp, 11.dp), style = MaterialTheme.typography.titleSmall)
    }
}

/** A finished or removed item is no longer in its row. The first item takes its place. */
@Composable private fun Fallback(page: Page) {
    val wants = page.wants
    LaunchedEffect(page, wants) {
        if (wants == null || wants == Page.FIRST) return@LaunchedEffect
        delay(700)
        page.list.requestScrollToItem(0)
        page.grid.requestScrollToItem(0)
        page.wants = Page.FIRST
    }
}

/** A dimmed large picture of the focused item. */
@Composable private fun Behind(page: Page) {
    var shown by remember { mutableStateOf<Entry?>(null) }
    val next = page.shown.takeIf { page.item == null && page.tab == "Početna" }
    // Wait until the remote stops, so a fast move does not load every picture on the way.
    LaunchedEffect(next) { delay(350); shown = next }
    Box(Modifier.fillMaxSize(), Alignment.TopEnd) {
        Box(Modifier.fillMaxWidth(.68f).aspectRatio(16 / 9f)) {
            Crossfade(shown, label = "behind") { e ->
                val b by produceState<android.graphics.Bitmap?>(null, e) { value = if (e == null || e.kind == Kind.RADIO) null else withContext(Dispatchers.IO) { Images.load(e.image, 1280) } }
                b?.let { androidx.compose.foundation.Image(remember(it) { it.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop, alpha = .55f) }
            }
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to back, .55f to Color.Transparent)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.25f to Color.Transparent, 1f to back)))
        }
    }
}

/** The main menu. It is narrow until the remote enters it. */
@Composable private fun Main.Rail(page: Page) {
    var open by remember { mutableStateOf(false) }
    val width by animateDpAsState(if (open) 208.dp else 76.dp, label = "rail")
    val focus = LocalFocusManager.current
    // The menu is not a part of the page, so it must not replace the remembered item.
    val menu = remember { Page("menu").also { it.wants = null } }
    // The menu is without focus for a moment while the choice moves from one line to another.
    val moving = remember { booleanArrayOf(false) }
    Column(Modifier.width(width).fillMaxHeight().background(if (open) Color(0xf5121316) else Color(0x66000000))
        // The remote enters on the open page, not on the nearest one.
        .onFocusChanged {
            if (it.hasFocus && !open && !moving[0]) {
                if (Nav.left) menu.wants = "tab|${page.tab}"
                // Android gives the focus to the first control when a window opens or a menu closes. It belongs to the page.
                else page.wants = page.focused.ifEmpty { Page.FIRST }
            }
            open = it.hasFocus
        }
        .onPreviewKeyEvent { e ->
            val step = when (e.key) { Key.DirectionDown -> 1; Key.DirectionUp -> -1; else -> 0 }
            moving[0] = step != 0
            when {
                e.key != Key.DirectionRight && step == 0 -> false
                e.type != KeyEventType.KeyDown -> true
                // Return to the item the remote came from, not to the nearest one.
                step == 0 -> { if (page.focused.isEmpty()) focus.moveFocus(FocusDirection.Right) else page.wants = page.focused; true }
                // The open menu lies over the page, so the nearest control below could be a part of the page.
                else -> { val names = Nav.tabs.map { "tab|${it.name}" } + "tab|" + "exit"; names.getOrNull(names.indexOf(menu.focused) + step)?.let { menu.wants = it }; true }
            }
        }.padding(horizontal = 14.dp), Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        Nav.tabs.forEach { t ->
            val here = t.name == page.tab
            CompositionLocalProvider(LocalPage provides menu) {
                Choice("tab|${t.name}", { Nav.go(t.name) }, Modifier.fillMaxWidth(), corner = 14.dp, grow = 1f, label = t.name) { focused ->
                    Row(Modifier.fillMaxWidth().background(if (focused) paper else if (here) Color(0xff2a2c31) else Color.Transparent).height(48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(t.icon, null, Modifier.size(24.dp), tint = if (focused) ink else if (here) accent else paper)
                        if (open) Text(t.name, Modifier.padding(start = 14.dp), color = if (focused) ink else paper, maxLines = 1, style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
        }
        CompositionLocalProvider(LocalPage provides menu) {
            Choice("tab|", { Profiles.ask() }, Modifier.fillMaxWidth(), corner = 14.dp, grow = 1f, label = "Promeni profil") { focused ->
                Row(Modifier.fillMaxWidth().background(if (focused) paper else Color.Transparent).height(48.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    val p = Profiles.current
                    Box(Modifier.size(28.dp).background(plain(p.name + p.id), androidx.compose.foundation.shape.CircleShape), Alignment.Center) { Text(p.name.take(1).uppercase(), color = paper, style = MaterialTheme.typography.labelLarge) }
                    if (open) Text(p.name, Modifier.padding(start = 12.dp), color = if (focused) ink else paper, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                }
            }
            Choice("exit", { leave() }, Modifier.fillMaxWidth(), corner = 14.dp, grow = 1f, label = "Izađi iz aplikacije") { focused ->
                Row(Modifier.fillMaxWidth().background(if (focused) paper else Color.Transparent).height(48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Exit, null, Modifier.size(24.dp), tint = if (focused) ink else paper)
                    if (open) Text("Izađi", Modifier.padding(start = 14.dp), color = if (focused) ink else paper, maxLines = 1, style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}

/** What can be done with an item. It opens on a long press of OK or with the Menu key. */
@Composable private fun Main.ItemMenu(e: Entry) {
    SidePanel(e.title) {
        if (Kind.playable(e.kind)) {
            Line("m|play", "Pusti", Icons.Play, first = true) { Nav.closeMenu(); play(e, listOf(e)) }
            if (Store.at(e.url) > 0) Line("m|start", "Pusti od početka", Icons.Retry) { Store.forget(e.url); Nav.closeMenu(); play(e, listOf(e)) }
        } else Line("m|open", "Otvori", Icons.Open, first = true) { Nav.menu = null; Nav.open(e) }
        if (Profiles.child) return@SidePanel
        // The channel of a video, or the channel itself.
        val channel = if (e.kind == Kind.CHANNEL) e else if (e.channel.isNotEmpty() && Skips.id(e.url) != null) Entry(e.author, e.channel, Kind.CHANNEL, "", "") else null
        if (e.kind == Kind.CHANNEL) Line("m|follow", if (Store.isFollowed(e.url)) "Prestani da pratiš" else "Prati kanal", Icons.Bell) { Store.follow(e); Nav.closeMenu() }
        else Line("m|save", if (Store.isSaved(e.url)) "Ukloni iz sačuvanog" else "Sačuvaj", Icons.Heart) { Store.save(e); Nav.closeMenu() }
        if (e.channel.isNotEmpty()) Line("m|channel", "Kanal: ${e.author}", Icons.Library) { Nav.menu = null; Nav.open(Entry(e.author, e.channel, Kind.CHANNEL, "", "")) }
        if (channel != null && !Profiles.guest) Profiles.children.forEach { p ->
            val yes = Profiles.changes.let { Profiles.approved(p).any { it.url == channel.url } }
            Line("m|child|${p.id}", if (yes) "Zabrani kanal za: ${p.name}" else "Odobri kanal za: ${p.name}", Icons.Lock, on = yes) { Profiles.approve(p, channel); Nav.closeMenu() }
        }
        if (Store.history.any { it.item.url == e.url }) Line("m|forget", "Ukloni iz istorije", Icons.Delete) { Store.forget(e.url); Nav.closeMenu() }
    }
}
