package rs.mediacore.tv

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import rs.mediacore.alpha.Pipes
import rs.mediacore.alpha.Pipes.Entry

/** Televisions can cut off the edges of the picture. */
private val side = 30.dp
private val edge = 40.dp

@Composable fun Main.HomePage(page: Page) {
    val unfinished = Store.history.filter { it.unfinished }.map { it.item }
    val shelves = if (Profiles.child) Store.follows.map { Shelves.channel(it) } else Store.topics.map { Shelves.of(it) }
    if (Profiles.child && Store.follows.isEmpty()) { Message(Icons.Lock, "Još nema odobrenih kanala", "Roditelj ih dodaje iz svog profila: drži OK na snimku ili kanalu, pa „Odobri kanal”.", "Promeni profil") { Profiles.ask() }; return }
    Column(Modifier.fillMaxSize()) {
        About(page.shown, Modifier.padding(start = side, end = edge, top = 30.dp).height(170.dp))
        Rows(page) {
            if (unfinished.isNotEmpty()) item("unfinished") { ItemRow(page, "unfinished", "Nastavi gledanje", unfinished, true) }
            // A child has a row for each channel, so one channel would be there twice.
            val news = Store.follows.size > if (Profiles.child) 1 else 0
            if (news) item("news") { ShelfRow(page, Shelves.news(Store.follows), unfinished.isEmpty()) }
            itemsIndexed(shelves, key = { _, s -> s.id }) { i, s -> ShelfRow(page, s, i == 0 && unfinished.isEmpty() && !news) }
        }
    }
}

@Composable fun Main.RadioPage(page: Page) = Column(Modifier.fillMaxSize()) {
    About(page.shown, Modifier.padding(start = side, end = edge, top = 30.dp).height(120.dp))
    Rows(page) { itemsIndexed(Shelves.radio, key = { _, t -> t.source + t.query }) { i, t -> ShelfRow(page, Shelves.of(t), i == 0) } }
}

@Composable fun Main.LibraryPage(page: Page) {
    val saved = Store.saved
    val seen = Store.history.map { it.item }
    if (saved.isEmpty() && seen.isEmpty() && Store.follows.isEmpty() && Store.lists.isEmpty()) { Message(Icons.Library, "Biblioteka je prazna", "Drži OK na snimku da ga sačuvaš ili da otvoriš njegov kanal."); return }
    Column(Modifier.fillMaxSize()) {
        Text("Biblioteka", Modifier.padding(start = side, top = 30.dp, bottom = 10.dp), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        // A playlist can have the same name as one of these rows.
        val groups = (listOf("Sačuvano" to saved, "Kanali koje pratiš" to Store.follows, "Istorija" to seen).map { Triple(it.first, it.first, it.second) } + Store.lists.map { Triple("list|${it.first}", it.first, it.second) }).filter { it.third.isNotEmpty() }
        Rows(page) { itemsIndexed(groups, key = { _, g -> g.first }) { i, g -> ItemRow(page, g.first, g.second, g.third, i == 0) } }
    }
}

/** Title and author of the focused item. */
@Composable private fun About(e: Entry?, modifier: Modifier) = Column(modifier.fillMaxWidth(.62f), Arrangement.Bottom) {
    if (e != null) {
        Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(listOf(e.author, if (e.seconds > 0) clock(e.seconds * 1000) else "").filter { it.isNotBlank() }.joinToString("   •   "), Modifier.padding(top = 6.dp), color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    } else Text("MediaCore TV", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun Rows(page: Page, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) =
    CompositionLocalProvider(LocalBringIntoViewSpec provides pivot(46.dp)) {
        LazyColumn(Modifier.fillMaxSize(), page.list, PaddingValues(top = 14.dp, bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun RowOf(page: Page, id: String, title: String, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) = Column {
    Text(title, Modifier.padding(start = side, bottom = 4.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    CompositionLocalProvider(LocalBringIntoViewSpec provides pivot(side)) {
        LazyRow(state = page.row(id), contentPadding = PaddingValues(start = side, end = edge, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), content = content)
    }
}
private fun width(e: Entry) = if (e.kind == Kind.VIDEO || e.kind == Kind.LIST) 224.dp else 140.dp

@Composable private fun Main.ItemRow(page: Page, id: String, title: String, items: List<Entry>, first: Boolean) = RowOf(page, id, title) {
    itemsIndexed(items, key = { _, e -> e.url }) { i, e -> ItemCard(id, e, width(e), first && i == 0, { Nav.menu = e }) { choose(e, items) } }
}

@Composable private fun Main.ShelfRow(page: Page, shelf: Shelf, first: Boolean) {
    LaunchedEffect(shelf) { shelf.fill() }
    val items = shelf.items
    // When the placeholder had the focus, the first loaded item takes it over.
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(items) { if ((held || page.focused == "${shelf.id}|retry") && !items.isNullOrEmpty()) { held = false; page.wants = "${shelf.id}|${items[0].url}" } }
    if (items != null && items.isEmpty()) return
    RowOf(page, shelf.id, shelf.title) {
        when {
            items != null -> itemsIndexed(items, key = { _, e -> e.url }) { i, e -> ItemCard(shelf.id, e, width(e), first && i == 0, { Nav.menu = e }) { choose(e, items) } }
            shelf.failed -> item("failed") { Knob("${shelf.id}|retry", Icons.Retry, "Izvor ne odgovara (${Source.reason}). Pokušaj ponovo", first = first) { Shelves.retry() } }
            else -> items(5) { i ->
                if (i == 0) Choice("${shelf.id}|wait", {}, first = first, onFocus = { held = true }) { Box(Modifier.size(224.dp, 126.dp).background(panel)) }
                else Box(Modifier.size(224.dp, 126.dp).background(panel, RoundedCornerShape(12.dp)))
            }
        }
    }
}

@Composable fun Message(icon: ImageVector, title: String, about: String, action: String = "", onClick: () -> Unit = {}) = Column(Modifier.fillMaxSize().padding(60.dp), Arrangement.Center, Alignment.CenterHorizontally) {
    Icon(icon, null, Modifier.size(54.dp), tint = muted)
    Text(title, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    Text(about, Modifier.padding(top = 6.dp, bottom = 20.dp), color = muted, textAlign = TextAlign.Center)
    if (action.isNotEmpty()) Knob("message", Icons.Retry, action, first = true, onClick = onClick)
}

/** Results that grow as the remote reaches the end. */
class Results(private val scope: CoroutineScope) {
    var items by mutableStateOf(listOf<Entry>()); private set
    var name by mutableStateOf(""); private set
    var busy by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    private var next: Pipes.More? = null
    private var job: Job? = null
    private var again: () -> Pipes.Found = { error("") }

    fun load(find: () -> Pipes.Found) {
        job?.cancel()
        again = find
        items = emptyList()
        next = null
        busy = true
        failed = false
        job = scope.launch {
            val f = Source.ask(find)
            busy = false
            if (f == null) failed = true else { name = f.name; next = f.more; items = f.items.distinctBy { it.url } }
        }
    }
    fun retry() = load(again)
    fun clear() { job?.cancel(); items = emptyList(); next = null; busy = false; failed = false; name = "" }
    fun more() {
        val page = next ?: return
        if (busy) return
        busy = true
        job = scope.launch {
            val f = Source.ask { page.load() }
            busy = false
            if (f == null) return@launch
            val fresh = (items + f.items).distinctBy { it.url }
            // A page without anything new would ask for the next one for ever.
            next = if (fresh.size == items.size) null else f.more
            items = fresh
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun Main.Grid(page: Page, results: Results, first: Boolean, head: @Composable () -> Unit = {}) =
    CompositionLocalProvider(LocalBringIntoViewSpec provides pivot(92.dp)) {
        LazyVerticalGrid(GridCells.Fixed(4), Modifier.fillMaxSize(), page.grid, PaddingValues(start = side, end = edge, top = 14.dp, bottom = 50.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item("head", { GridItemSpan(maxLineSpan) }) { head() }
            itemsIndexed(results.items, key = { _, e -> e.url }) { i, e ->
                if (i >= results.items.size - 8) LaunchedEffect(results.items.size) { results.more() }
                Box(Modifier.fillMaxWidth(), Alignment.TopCenter) { ItemCard("g", e, if (e.kind == Kind.VIDEO || e.kind == Kind.LIST) 200.dp else 140.dp, first && i == 0, { Nav.menu = e }) { choose(e, results.items) } }
            }
            if (results.busy) item("busy", { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(34.dp)) } }
        }
    }

/** A channel or a playlist. */
internal val opened = HashMap<Page, Results>()
@Composable fun Main.Listing(page: Page, e: Entry) {
    // The results stay while the page is open, also under another page.
    val results = remember(page) { opened.getOrPut(page) { opened.keys.retainAll { it.item != null }; Results(App.scope).also { it.load { Source.open(e) } } } }
    val title = e.title.ifBlank { results.name }
    if (results.failed) { Message(Icons.Retry, "Izvor trenutno ne odgovara", "Razlog: ${Source.reason}. Proveri internet pa pokušaj ponovo.", "Pokušaj ponovo") { results.retry() }; return }
    Grid(page, results, true) {
        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            val playable = results.items.filter { Kind.playable(it.kind) }
            if (playable.isNotEmpty()) Knob("all", Icons.Play, "Pusti sve") { play(playable[0], playable) }
            if (Profiles.child) return@Row
            if (e.kind == Kind.CHANNEL) Knob("follow", if (Store.isFollowed(e.url)) Icons.Bell else Icons.BellEmpty, if (Store.isFollowed(e.url)) "Pratiš" else "Prati", on = Store.isFollowed(e.url)) { Store.follow(Entry(title, e.url, Kind.CHANNEL, "", e.image.ifEmpty { results.items.firstOrNull()?.image.orEmpty() })) }
            else Knob("save", if (Store.isSaved(e.url)) Icons.Heart else Icons.HeartEmpty, if (Store.isSaved(e.url)) "Sačuvano" else "Sačuvaj", on = Store.isSaved(e.url)) { Store.save(Entry(title, e.url, e.kind, e.author, e.image.ifEmpty { results.items.firstOrNull()?.image.orEmpty() })) }
        }
    }
}

object Finder {
    var query by mutableStateOf("")
    var source by mutableStateOf(Source.VIDEO)
    /** The query that is shown now. */
    var shown by mutableStateOf("")
    val results = Results(App.scope)
    /** The next person does not see what the previous one was looking for. */
    fun reset() { query = ""; shown = ""; source = Source.VIDEO; results.clear(); opened.clear() }
    fun search(page: Page) {
        val q = query.trim()
        if (q.isEmpty()) return
        val from = source
        Store.searched(q)
        shown = q
        page.wants = Page.FIRST
        results.load { Source.find(from, q) }
    }
}

@Composable fun Main.SearchPage(page: Page) {
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val said = if (r.resultCode == Activity.RESULT_OK) r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() else null
        if (!said.isNullOrBlank()) { Finder.query = said; Finder.search(page) }
    }
    val speech = remember { Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE, "sr-RS") }
    val canSpeak = remember { speech.resolveActivity(packageManager) != null }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = side, end = edge, top = 30.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            SearchField(page, Modifier.weight(1f)) { Finder.search(page) }
            if (canSpeak) Knob("voice", Icons.Mic, "Glas", showTitle = false) { try { voice.launch(speech) } catch (_: ActivityNotFoundException) { } }
        }
        Row(Modifier.padding(start = side, end = edge, top = 12.dp), Arrangement.spacedBy(10.dp)) {
            Source.all.forEach { s -> Knob("source|$s", null, s, on = Finder.source == s) { Finder.source = s; if (Finder.query.isNotBlank()) { Finder.search(page); page.wants = null } } }
            val t = Topic(Finder.shown, Finder.shown, Finder.source)
            if (Finder.shown.isNotEmpty() && Finder.source == Source.VIDEO && Store.topics.none { it.query.equals(t.query, true) }) Knob("topic", Icons.Add, "Dodaj na početnu") { Store.addTopic(t); page.wants = "source|${Source.VIDEO}" }
        }
        when {
            Finder.results.failed -> Message(Icons.Retry, "Izvor trenutno ne odgovara", "Razlog: ${Source.reason}. Proveri internet pa pokušaj ponovo.", "Pokušaj ponovo") { Finder.results.retry() }
            Finder.shown.isEmpty() -> Column(Modifier.padding(start = side, end = edge, top = 22.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                if (Store.recent.isNotEmpty()) Text("Nedavne pretrage", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Store.recent.forEach { q -> Knob("recent|$q", Icons.History, q) { Finder.query = q; Finder.search(page) } }
            }
            !Finder.results.busy && Finder.results.items.isEmpty() -> Message(Icons.Search, "Nema rezultata", "Probaj drugi pojam ili drugi izvor.")
            else -> Grid(page, Finder.results, true)
        }
    }
}

@Composable private fun SearchField(page: Page, modifier: Modifier, search: () -> Unit) {
    if (page.wants == Page.FIRST && Finder.shown.isEmpty()) page.wants = "field"
    Field("field", Finder.query, { Finder.query = it }, modifier, "Video, kanal ili radio stanica", Icons.Search, search)
}

/** A line of text. The arrows leave it when they have nowhere to go inside the text. */
@Composable fun Field(id: String, value: String, change: (String) -> Unit, modifier: Modifier, hint: String, icon: ImageVector?, done: () -> Unit) {
    val page = LocalPage.current
    val focus = LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val wanted = !page.covered && page.wants == id
    if (wanted) LaunchedEffect(Unit) { withFrameNanos { }; if (runCatching { requester.requestFocus() }.isSuccess) page.wants = null }
    val shape = RoundedCornerShape(24.dp)
    BasicTextField(value, change, modifier.focusRequester(requester)
        .onFocusChanged { focused = it.isFocused; if (it.isFocused) page.focused = id }
        .onPreviewKeyEvent { e ->
            // Arrows that cannot move inside the text move to the next control.
            val to = when (e.key) { Key.DirectionDown -> FocusDirection.Down; Key.DirectionUp -> FocusDirection.Up; Key.DirectionLeft -> FocusDirection.Left.takeIf { value.isEmpty() }; Key.DirectionRight -> FocusDirection.Right.takeIf { value.isEmpty() }; else -> null }
            if (to != null && e.type == KeyEventType.KeyDown) focus.moveFocus(to)
            to != null
        },
        singleLine = true, textStyle = MaterialTheme.typography.titleMedium.copy(color = paper), cursorBrush = SolidColor(accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { done(); keyboard?.hide() }),
        decorationBox = { inner ->
            Row(Modifier.background(panel, shape).then(if (focused) Modifier.border(3.dp, paper, shape) else Modifier).height(50.dp).padding(horizontal = 18.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = muted)
                Box(Modifier.weight(1f)) { if (value.isEmpty()) Text(hint, color = muted); inner() }
            }
        })
}

@Composable fun Main.SettingsPage(page: Page) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = side, end = edge, top = 30.dp, bottom = 40.dp), Arrangement.spacedBy(10.dp)) {
    @Composable fun Head(s: String) = Text(s, Modifier.padding(top = 14.dp, bottom = 2.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Text("Podešavanja", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Head("Profili")
    ProfileSettings()
    Head("Kvalitet videa")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { qualities.forEach { q -> Knob("q|$q", null, qualityName(q), on = Store.quality == q) { Store.chooseQuality(q) } } }
    Head("Kad se snimak završi")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Knob("next", null, "Pusti sledeći", on = Store.autoplay) { Store.chooseAutoplay(true) }; Knob("stop", null, "Stani", on = !Store.autoplay) { Store.chooseAutoplay(false) } }
    Head("Telefon kao daljinski i tastatura")
    PhoneSettings()
    Head("Preskoči delove snimka")
    Text("Prema zajedničkoj bazi SponsorBlock. Servis ne saznaje koji snimak gledaš.", color = muted, style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { listOf("Ne preskači", "Reklame", "Reklame, uvode i odjave").forEachIndexed { i, s -> Knob("skip|$i", null, s, on = Store.skip == i) { Store.chooseSkip(i) } } }
    Head("Početni ekran TV-a")
    Knob("row", Icons.Play, if (HomeRow.on) "Započeti snimci se prikazuju" else "Započeti snimci se ne prikazuju", on = HomeRow.on) { HomeRow.choose(!HomeRow.on) }
    Head("Ažuriranje")
    val release = Updates.found
    if (!Updates.possible) Text("Probna verzija se ne ažurira sama.", color = muted, style = MaterialTheme.typography.bodySmall)
    else if (release != null) Knob("update", Icons.Download, "Instaliraj verziju ${release.version}") { Updates.offer() }
    else Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) { Knob("update", Icons.Retry, "Proveri sada") { Updates.check(true) }; Text(Updates.message, color = muted) }
    Head("Redovi na početnoj")
    Text("Izaberi red da ga ukloniš. Nov red dodaješ iz pretrage.", color = muted, style = MaterialTheme.typography.bodySmall)
    Store.topics.chunked(3).forEach { part -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { part.forEach { t -> Knob("t|${t.query}", Icons.Close, t.title) { Store.removeTopic(t); page.wants = "reset" } } } }
    Knob("reset", Icons.Retry, "Vrati početne redove") { Store.resetTopics() }
    if (Store.lists.isNotEmpty()) {
        Head("Plejliste sa telefona")
        Store.lists.chunked(3).forEach { part -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { part.forEach { l -> Knob("list|${l.first}", Icons.Close, l.first) { Store.removeList(l.first); page.wants = "clear" } } } }
    }
    Head("Istorija")
    Knob("clear", Icons.Delete, "Obriši istoriju gledanja i pretrage") { Store.clearHistory() }
    Text("MediaCore TV ${BuildVersion.name(this@SettingsPage)}  •  GPLv3  •  github.com/vlada2djokic-rgb/MediaCore-TV", Modifier.padding(top = 18.dp), color = muted, style = MaterialTheme.typography.bodySmall)
}
object BuildVersion { fun name(a: Activity): String = a.packageManager.getPackageInfo(a.packageName, 0).versionName.orEmpty() }

/** A list on the right side, over the page or the video. The remote cannot leave it, only close it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable fun SidePanel(title: String, content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxSize().background(Color(0x99000000)), Alignment.CenterEnd) {
    CompositionLocalProvider(LocalPage provides remember { Page("panel", over = true) }) {
        Column(Modifier.focusProperties { exit = { FocusRequester.Cancel } }.focusGroup().width(340.dp).fillMaxHeight().background(Color(0xf5141518)).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 36.dp), Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.padding(bottom = 12.dp), maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            content()
        }
    }
}
@Composable fun Line(id: String, title: String, icon: ImageVector? = null, on: Boolean = false, first: Boolean = false, onClick: () -> Unit) = Choice(id, onClick, Modifier.fillMaxWidth(), first, grow = 1.02f, label = title) { focused ->
    Row(Modifier.fillMaxWidth().background(if (focused) paper else Color.Transparent).heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        val color = if (focused) ink else if (on) accent else paper
        if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = color)
        Text(title, Modifier.weight(1f), color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (on) Icon(Icons.Check, null, Modifier.size(20.dp), tint = color)
    }
}
