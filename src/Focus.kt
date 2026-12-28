package rs.mediacore.tv

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rs.mediacore.alpha.Pipes.Entry

/**
 * One page with the place where the remote stopped. A page that is shown again gets the focus back on the same item.
 * [wants] names the item that should take the focus when it appears; [FIRST] is any item marked as the first one.
 */
class Page(val tab: String, val item: Entry? = null, private val over: Boolean = false) {
    /** A page under an open panel waits with the focus until the panel closes. */
    val covered get() = !over && Nav.covered
    var focused = ""
    var wants by mutableStateOf<String?>(FIRST)
    val list = LazyListState()
    val grid = LazyGridState()
    private val rows = HashMap<String, LazyListState>()
    fun row(id: String) = rows.getOrPut(id) { LazyListState() }
    /** The focused item, for the picture behind the page. */
    var shown by mutableStateOf<Entry?>(null)
    /** An arrow means that the person has chosen another place, so a late item must not take the focus. */
    fun moved(e: android.view.KeyEvent) { if (e.keyCode in android.view.KeyEvent.KEYCODE_DPAD_UP..android.view.KeyEvent.KEYCODE_DPAD_RIGHT) wants = null }
    companion object { const val FIRST = "*" }
}
val LocalPage = staticCompositionLocalOf { Page("") }

/** Keeps the focused item at a fixed place near the start, so the next ones are always visible. */
@OptIn(ExperimentalFoundationApi::class)
@Composable fun pivot(lead: Dp): BringIntoViewSpec {
    val px = with(LocalDensity.current) { lead.toPx() }
    return remember(px) { object : BringIntoViewSpec { override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = offset - px } }
}

/**
 * Anything the remote can choose. OK runs [onClick]; holding OK or pressing Menu runs [onMenu].
 * @param id unique on the page, so the focus can return to it
 */
@Composable fun Choice(
    id: String, onClick: () -> Unit, modifier: Modifier = Modifier, first: Boolean = false, onMenu: (() -> Unit)? = null, onFocus: () -> Unit = {},
    corner: Dp = 12.dp, grow: Float = 1.06f, label: String = "", content: @Composable BoxScope.(focused: Boolean) -> Unit
) {
    val page = LocalPage.current
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) grow else 1f, label = "focus")
    val wanted = !page.covered && page.wants.let { it != null && (it == id || it == Page.FIRST && first) }
    if (wanted) LaunchedEffect(Unit) {
        withFrameNanos { }
        if (runCatching { requester.requestFocus() }.isSuccess) page.wants = null
    }
    var held by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(corner)
    Box(modifier
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .focusRequester(requester)
        .onFocusChanged { focused = it.isFocused; if (it.isFocused) { page.focused = id; if (page.wants == id) page.wants = null; onFocus() } }
        .onPreviewKeyEvent { e ->
            val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
            when {
                onMenu == null -> false
                e.key == Key.Menu -> { if (e.type == KeyEventType.KeyUp) onMenu(); true }
                ok && !held && e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount > 0 -> { held = true; onMenu(); true }
                ok && held -> { if (e.type == KeyEventType.KeyUp) held = false; true }
                else -> false
            }
        }
        .semantics { if (label.isNotEmpty()) contentDescription = label }
        .clip(shape)
        .clickable(remember { MutableInteractionSource() }, null, onClick = onClick)
        .then(if (focused) Modifier.border(3.dp, paper, shape) else Modifier)) { content(focused) }
}

/** A button with an icon, a text or both. */
@Composable fun Knob(id: String, icon: ImageVector?, title: String, modifier: Modifier = Modifier, on: Boolean = false, first: Boolean = false, showTitle: Boolean = true, onClick: () -> Unit) =
    Choice(id, onClick, modifier, first, corner = 24.dp, grow = 1.05f, label = title) { focused ->
        Row(Modifier.background(if (focused) paper else if (on) Color(0xff33363b) else panel).heightIn(min = 44.dp).padding(horizontal = if (showTitle) 18.dp else 11.dp, vertical = 8.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
            val color = if (focused) ink else if (on) accent else paper
            if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = color)
            if (showTitle) Text(title, color = color, maxLines = 1, style = MaterialTheme.typography.labelLarge)
        }
    }

@Composable fun Picture(address: String, title: String, modifier: Modifier, size: Int = 320, scale: ContentScale = ContentScale.Crop) {
    val bitmap by produceState(Images.cached(address, size), address, size) {
        value = Images.cached(address, size)
        if (value == null && address.isNotEmpty()) value = withContext(Dispatchers.IO) { Images.load(address, size) }
    }
    val b = bitmap
    if (b != null) Image(remember(b) { b.asImageBitmap() }, null, modifier, contentScale = scale)
    else Box(modifier.background(plain(title).copy(alpha = .55f)), Alignment.Center) { Text(title.trim().take(1).uppercase(), color = paper.copy(alpha = .8f), fontWeight = FontWeight.Bold, fontSize = 30.sp) }
}

/** An item as a picture with a title. Channels, songs and stations are square. */
@Composable fun ItemCard(row: String, e: Entry, width: Dp, first: Boolean = false, onMenu: () -> Unit, onClick: () -> Unit) {
    val page = LocalPage.current
    val wide = e.kind == Kind.VIDEO || e.kind == Kind.LIST
    Column(Modifier.width(width)) {
        Choice("$row|${e.url}", onClick, Modifier.fillMaxWidth(), first, onMenu, { page.shown = e }, corner = if (e.kind == Kind.CHANNEL) 200.dp else 12.dp, label = e.title) {
            Picture(e.image, e.title, Modifier.fillMaxWidth().aspectRatio(if (wide) 16 / 9f else 1f))
            if (e.seconds > 0) Text(clock(e.seconds * 1000), Modifier.align(Alignment.BottomEnd).padding(7.dp).background(Color(0xcc000000), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 1.dp), style = MaterialTheme.typography.labelMedium)
            if (e.kind == Kind.LIST) Text("Lista", Modifier.align(Alignment.TopStart).padding(7.dp).background(Color(0xcc000000), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 1.dp), style = MaterialTheme.typography.labelMedium)
            val done = Store.progress(e.url)
            if (done > 0f) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x99000000))) { Box(Modifier.fillMaxHeight().fillMaxWidth(done).background(accent)) }
        }
        Text(e.title, Modifier.padding(start = 2.dp, top = 10.dp), maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(e.author, Modifier.padding(start = 2.dp, top = 1.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = muted)
    }
}
