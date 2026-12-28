package rs.mediacore.tv

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

val accent = Color(0xffcefa83)
val ink = Color(0xff1b1a1d)
val paper = Color(0xfff6f4f2)
val muted = Color(0xffb4b1b4)
val back = Color(0xff0c0d0f)
val panel = Color(0xff1e1f23)
val love = Color(0xffff6f5e)
private val palettes = listOf(0xffc4553bL, 0xff17808aL, 0xff3a6ea8L, 0xff8a4a74L, 0xffb07c1fL, 0xff4f8468L)
/** The color behind an item without a picture. */
fun plain(title: String) = Color(palettes[(title.hashCode() and Int.MAX_VALUE) % palettes.size])

@OptIn(ExperimentalTextApi::class)
private val onest = FontFamily(listOf(400, 500, 600, 700).map { Font(R.font.onest, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })
private val letters = Typography().run {
    fun TextStyle.own(tight: Boolean = false) = copy(fontFamily = onest, letterSpacing = if (tight) (-.02).em else 0.sp)
    Typography(displayLarge.own(true), displayMedium.own(true), displaySmall.own(true), headlineLarge.own(true), headlineMedium.own(true), headlineSmall.own(true),
        titleLarge.own(true), titleMedium.own(), titleSmall.own(), bodyLarge.own(), bodyMedium.own(), bodySmall.own(), labelLarge.own(), labelMedium.own(), labelSmall.own())
}

/** Always dark: a bright page on a television in a dark room is unpleasant. */
@Composable fun Theme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(primary = accent, onPrimary = ink, background = back, onBackground = paper, surface = back, onSurface = paper, onSurfaceVariant = muted, surfaceVariant = panel, surfaceContainerHigh = panel)
    MaterialTheme(scheme, typography = letters) { CompositionLocalProvider(LocalContentColor provides paper, content = content) }
}

fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
