package com.xingxuan.tv.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.xingxuan.tv.R

/** tvOS palette (see the design canvas, "浅色 token"). */
object Palette {
    val bgTop = Color(0xFFE4E4EA)
    val bg = Color(0xFFF4F4F7)
    val text = Color(0xFF1D1D1F)
    /** Text on a white focused surface (pill buttons, the focused tab). */
    val onFocus = Color(0xFF1D1D1F)
    val secondary = Color(0x9E3C3C43)   // rgba(60,60,67,.62)
    val tertiary = Color(0x6B3C3C43)    // rgba(60,60,67,.42)
    /** Long-form text (detail page descriptions, release notes). */
    val body = Color(0xCC3C3C43)
    val separator = Color(0x1A000000)
    val hairline = Color(0x14000000)
    val card = Color(0xB8FFFFFF)        // white 72%
    val cardSolid = Color(0xFFFBFBFD)   // white 72% over bg, but opaque (no shadow showing through)
    val cardFocused = Color.White
    val bar = Color(0xE6D6D6DD)         // the floating tab bar: frosted grey, so the white focused tab stands out
    val tabIdle = Color(0xB81D1D1F)
    val dot = Color(0x33000000)         // carousel page dots
    val placeholder = Color(0xFFE9E9EE) // image placeholders
    val surface = Color.White           // toast
    val focus = Color.White
    val systemBlue = Color(0xFF0A84FF)
    val pageBrush = Brush.verticalGradient(0f to bgTop, 0.33f to bg, 1f to bg)
}

/**
 * Low-end mode for boxes with little RAM (Android Go / 512 MB–1 GB): no resting shadows, no image
 * cross-fades, 16-bit bitmaps and a smaller image cache. Decided once at start-up in [com.xingxuan.tv.XingXuanApp].
 */
object Perf {
    @Volatile var lite: Boolean = false
}

/** tvOS-like focus motion: quick start, long soft settle. */
val TvEase = CubicBezierEasing(0.2f, 0.9f, 0.25f, 1f)
const val FOCUS_MS = 340

private fun geist(w: Int) = Font(R.font.geist, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

// Latin + digits from Geist; Chinese glyphs fall back to the system CJK font automatically.
val Geist = FontFamily(geist(400), geist(500), geist(600), geist(700))

fun ts(size: Int, weight: Int = 400, color: Color = Palette.text, lineHeight: TextUnit = TextUnit.Unspecified, tracking: Float = 0f) =
    TextStyle(
        fontFamily = Geist, fontWeight = FontWeight(weight), fontSize = size.sp, color = color,
        lineHeight = lineHeight, letterSpacing = (tracking * size).sp,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )

/**
 * Lay the whole app out on the 1920×1080 design grid: 1.dp == 1 design pixel on any TV,
 * whatever density the box reports (the Dangbei box says 240dpi, most TVs 320dpi).
 */
@Composable
fun DesignScale(content: @Composable () -> Unit) {
    val dm = LocalContext.current.resources.displayMetrics
    val scale = maxOf(dm.widthPixels, dm.heightPixels) / 1920f
    CompositionLocalProvider(LocalDensity provides Density(scale, 1f), content = content)
}

fun parseColor(hex: String, fallback: Color = Color(0xFF5A6478)): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)
