@file:OptIn(ExperimentalFoundationApi::class)

package com.xingxuan.tv.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.xingxuan.tv.data.AppEntry
import com.xingxuan.tv.data.Collection
import com.xingxuan.tv.data.Featured
import com.xingxuan.tv.install.InstallState

// ------------------------------------------------------------------ text

@Composable
fun Txt(
    text: String, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE, color: Color? = null,
) {
    BasicText(
        text, modifier, style = if (color != null) style.copy(color = color) else style,
        maxLines = maxLines, overflow = TextOverflow.Ellipsis, softWrap = maxLines != 1,
    )
}

/** Text whose colour is animated: [color] is read at draw time, so a fade never re-composes or re-lays-out the text. */
@Composable
fun Txt(text: String, style: androidx.compose.ui.text.TextStyle, color: ColorProducer, modifier: Modifier = Modifier, maxLines: Int = 1) {
    BasicText(
        text, modifier, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        softWrap = maxLines != 1, color = color,
    )
}

@Composable
fun SectionTitle(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    Row(modifier.padding(horizontal = 120.dp), verticalAlignment = Alignment.Bottom) {
        Txt(title, ts(34, 600))
        if (subtitle != null) {
            Spacer(Modifier.width(18.dp))
            Txt(subtitle, ts(24, 400, Palette.tertiary), Modifier.padding(bottom = 3.dp))
        }
    }
}

// ------------------------------------------------------------------ shelves

/** A horizontal shelf that remembers its last focused item and never lets a tile touch the screen edge. */
@Composable
fun Shelf(
    title: String?, subtitle: String? = null, gap: Dp = 48.dp, topGap: Dp = 30.dp,
    content: LazyListScope.() -> Unit,
) {
    // Each shelf is its own render layer, so scrolling the page moves layers instead of re-drawing every title.
    Column(Modifier.fillMaxWidth().graphicsLayer()) {
        if (title != null) {
            SectionTitle(title, subtitle)
            Spacer(Modifier.height(topGap))
        }
        val pad = with(LocalDensity.current) { 120.dp.toPx() }
        CompositionLocalProvider(LocalBringIntoViewSpec provides remember(pad) { RowBringIntoView(pad) }) {
            LazyRow(
                Modifier.fillMaxWidth().focusRestorer(),
                contentPadding = PaddingValues(horizontal = 120.dp, vertical = 34.dp),
                horizontalArrangement = Arrangement.spacedBy(gap),
                content = content,
            )
        }
    }
}

/** The tvOS app tile: 16:10 artwork, name + caption that slide down and brighten on focus. */
@Composable
fun AppTile(
    app: AppEntry,
    key: String,
    width: Dp = 400.dp,
    caption: String = app.categoryLabel,
    rank: Int? = null,
    badge: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val nav = LocalNav.current
    var focused by remember { mutableStateOf(false) }
    // Label slide + brighten: read only in the offset / draw lambdas below (no per-frame recomposition).
    val p = animateFloatAsState(if (focused) 1f else 0f, tween(FOCUS_MS, easing = TvEase), label = "label")
    val nameColor = remember { ColorProducer { lerp(Palette.secondary, Palette.text, p.value) } }
    val captionColor = remember { ColorProducer { lerp(Palette.secondary, Palette.text, p.value).let { it.copy(alpha = it.alpha * 0.8f) } } }
    Column(Modifier.width(width)) {
        LiftCard(
            modifier.returnFocus(key).width(width).height(width * 0.625f),
            shape = RoundedCornerShape(width * 0.04f),
            onFocus = { focused = it; if (it) nav.prefetch(app) }, onLongClick = { nav.menu(app) },
            onClick = onClick ?: { nav.openApp(app, key) },
        ) {
            AsyncImage(app.tileUri, app.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (badge) {
                Box(Modifier.align(Alignment.TopEnd).padding(14.dp).size(16.dp).clip(CircleShape).background(Palette.systemBlue))
            }
        }
        // Own layer: when the shelf scrolls or the label slides, only this layer moves — the text isn't re-recorded.
        Row(Modifier.padding(top = 20.dp).graphicsLayer { translationY = 20.dp.toPx() * p.value }) {
            if (rank != null) {
                Txt("$rank", LabelRank, nameColor, Modifier.padding(end = 14.dp))
            }
            Column {
                Txt(app.name, LabelName, nameColor)
                Txt(caption, LabelCaption, captionColor, Modifier.padding(top = 4.dp))
            }
        }
    }
}

private val LabelRank = ts(26, 600)
private val LabelName = ts(26, 500)
private val LabelCaption = ts(22, 400)

// ------------------------------------------------------------------ buttons

/**
 * The white focus pill behind a button or tab, with its shadow, in a layer of its own whose alpha is [progress]: the
 * shadow fades with the fill. A see-through white with a full-strength shadow under it reads as a grey pill mid-fade.
 */
@Composable
fun BoxScope.FocusFill(progress: () -> Float, elevation: Dp) {
    Box(
        Modifier.matchParentSize().graphicsLayer {
            alpha = progress()
            shadowElevation = elevation.toPx()
            shape = RoundedCornerShape(50); clip = true
        }.background(Palette.focus)
    )
}

/** Capsule button: black-8% at rest, white + lift + shadow when focused. */
@Composable
fun PillButton(
    text: String? = null,
    modifier: Modifier = Modifier,
    minWidth: Dp = 0.dp,
    height: Dp = 80.dp,
    /** Set for one of a group of choices (a segmented switch, an option row): null is a plain button. */
    selected: Boolean? = null,
    enabled: Boolean = true,
    onFocus: (Boolean) -> Unit = {},
    icon: (@Composable (Color) -> Unit)? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val p = animateFloatAsState(if (focused) 1f else 0f, tween(260, easing = TvEase), label = "pill")
    // No grey pill at rest: only focus fills a button (white, faded in with the lift). In a group of choices the
    // chosen one is marked by its darker label.
    val fg = when {
        !enabled -> Palette.tertiary
        focused -> Palette.onFocus
        selected == false -> Palette.tabIdle
        else -> Palette.text
    }
    Box(
        modifier
            .graphicsLayer { val s = 1f + 0.08f * p.value; scaleX = s; scaleY = s }
            .tvClickable(onFocus = { focused = it; onFocus(it) }, enabled = true, onClick = { if (enabled) onClick() })
            .height(height)
            .widthIn(min = maxOf(minWidth, height)),
        contentAlignment = Alignment.Center,
    ) {
        FocusFill({ p.value }, 18.dp)
        // The padding sits on the label, not the button: FocusFill matches the button's content box.
        Row(
            Modifier.padding(horizontal = if (text == null) 0.dp else height * 0.62f),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            icon?.invoke(fg)
            if (text != null) Txt(text, ts((height.value * 0.36f).toInt(), 600, fg), maxLines = 1)
        }
    }
}

/**
 * The App Store "Get" button and the states it walks through. It is always the same capsule (one focus
 * node), only its content changes, so focus stays put while it turns into a progress ring and back.
 */
@Composable
fun GetButton(state: InstallState?, modifier: Modifier = Modifier, onFocus: (Boolean) -> Unit = {}, onClick: () -> Unit) {
    val ring = state is InstallState.Downloading || state == InstallState.Verifying || state == InstallState.Installing
    val label = when (state) {
        is InstallState.Installed -> if (state.update) "更新" else "打开"
        is InstallState.Incompatible -> "不支持"
        is InstallState.Failed -> "重试"
        else -> "获取"
    }
    val dot = state is InstallState.Installed && state.update
    PillButton(
        if (ring) null else label, modifier, minWidth = if (ring) 260.dp else 260.dp,
        enabled = state !is InstallState.Incompatible, onFocus = onFocus, onClick = onClick,
        icon = when {
            ring -> { fg ->
                val progress = (state as? InstallState.Downloading)?.progress
                if (progress != null) ProgressRing(progress, fg) else Spinner(fg)
            }
            dot -> { _ -> Box(Modifier.size(12.dp).clip(CircleShape).background(Palette.systemBlue)) }
            else -> null
        },
    )
}

@Composable
private fun ProgressRing(progress: Float, fg: Color) {
    Canvas(Modifier.size(60.dp)) {
        val stroke = 5.dp.toPx()
        val inset = stroke / 2 + 6.dp.toPx()
        val arcSize = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2)
        val tl = androidx.compose.ui.geometry.Offset(inset, inset)
        drawArc(fg.copy(alpha = 0.18f), 0f, 360f, false, tl, arcSize, style = Stroke(stroke))
        drawArc(fg, -90f, 360f * progress, false, tl, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        val sq = 13.dp.toPx()
        drawRoundRect(fg, androidx.compose.ui.geometry.Offset((size.width - sq) / 2, (size.height - sq) / 2),
            androidx.compose.ui.geometry.Size(sq, sq), androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
    }
}

/** Indeterminate spinner. Only composed while verifying / installing, so its endless animation never runs otherwise. */
@Composable
private fun Spinner(fg: Color) {
    val spin = rememberInfiniteTransition(label = "spin")
    val angle = spin.animateFloat(0f, 360f, infiniteRepeatable(tween(1000, easing = LinearEasing)), label = "a")
    Canvas(Modifier.size(60.dp)) {
        val stroke = 5.dp.toPx()
        val inset = stroke / 2 + 6.dp.toPx()
        val arcSize = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2)
        drawArc(fg, angle.value - 90f, 90f, false, androidx.compose.ui.geometry.Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}

// ------------------------------------------------------------------ cards

/** Featured hero card: 1050×392 (70% of the original 1500×560 design, per review). */
@Composable
fun FeaturedBanner(app: AppEntry, feature: Featured, onFocus: (Boolean) -> Unit, onClick: () -> Unit) {
    LiftCard(
        Modifier.width(1050.dp).height(392.dp), RoundedCornerShape(20.dp), focusedScale = 1.05f,
        focusElevation = 28.dp, onFocus = onFocus, onClick = onClick,
    ) {
        val c = parseColor(app.color)
        val d = parseColor(app.colorDark)
        if (feature.hero != null) {
            AsyncImage(imageUri(feature.hero), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(d, c.copy(alpha = 0.9f).compositeOn(d)))))
            AsyncImage(
                app.tileUri, null,
                Modifier.align(Alignment.CenterEnd).padding(end = 90.dp).width(420.dp).height(262.dp)
                    .graphicsLayer { shadowElevation = if (Perf.lite) 0f else 28.dp.toPx(); shape = RoundedCornerShape(18.dp); clip = true },
                contentScale = ContentScale.Crop,
            )
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0xD9040816), 0.42f to Color(0x66040816), 0.68f to Color.Transparent)))
        Column(Modifier.align(Alignment.BottomStart).padding(start = 45.dp, bottom = 40.dp).width(540.dp)) {
            if (feature.hero != null) {
                AsyncImage(app.tileUri, null, Modifier.width(84.dp).height(52.dp).clip(RoundedCornerShape(7.dp)), contentScale = ContentScale.Crop)
                Spacer(Modifier.height(17.dp))
            }
            Txt(feature.eyebrow, ts(18, 500, Color.White.copy(alpha = 0.72f)))
            Txt(app.name, ts(50, 600, Color.White, tracking = -0.02f), Modifier.padding(top = 4.dp), maxLines = 1)
            Txt(feature.headline, ts(21, 400, Color.White.copy(alpha = 0.86f), lineHeight = 30.sp()), Modifier.padding(top = 7.dp))
        }
    }
}

private fun Color.compositeOn(bg: Color): Color = Color(
    red = red * alpha + bg.red * (1 - alpha), green = green * alpha + bg.green * (1 - alpha),
    blue = blue * alpha + bg.blue * (1 - alpha), alpha = 1f,
)

private fun Int.sp() = androidx.compose.ui.unit.TextUnit(this.toFloat(), androidx.compose.ui.unit.TextUnitType.Sp)

@Composable
fun CollectionCard(collection: Collection, apps: List<AppEntry>, onClick: () -> Unit) {
    val colors = collection.colors.map { parseColor(it) }
    LiftCard(Modifier.width(760.dp).height(428.dp), RoundedCornerShape(22.dp), focusedScale = 1.06f, onClick = onClick) {
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(colors)))
        val fan = apps.take(3)
        Box(Modifier.align(Alignment.TopEnd).padding(top = 52.dp, end = 52.dp).width(330.dp).height(230.dp)) {
            val spots = listOf(Triple(0.dp, 40.dp, -8f), Triple(124.dp, 80.dp, 6f), Triple(56.dp, 0.dp, 0f))
            fan.reversed().forEachIndexed { i, a ->
                val (x, y, r) = spots[(i + (3 - fan.size)).coerceIn(0, 2)]
                AsyncImage(
                    a.tileUri, null,
                    Modifier.offset(x, y).width(208.dp).height(130.dp).graphicsLayer {
                        rotationZ = r; shadowElevation = if (Perf.lite) 0f else 18.dp.toPx(); shape = RoundedCornerShape(12.dp); clip = true
                    },
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Column(Modifier.align(Alignment.BottomStart).padding(start = 48.dp, bottom = 44.dp)) {
            Txt("专题 · ${apps.size} 款", ts(22, 500, Color.White.copy(alpha = 0.78f)))
            Txt(collection.title, ts(48, 600, Color.White, tracking = -0.01f), Modifier.padding(top = 8.dp))
            Txt(collection.subtitle, ts(24, 400, Color.White.copy(alpha = 0.84f)), Modifier.padding(top = 6.dp))
        }
    }
}

/** White card used for categories and "支持" items; turns solid white and lifts on focus. */
@Composable
fun SoftCard(modifier: Modifier, onClick: () -> Unit = {}, content: @Composable (Boolean) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    LiftCard(
        modifier, RoundedCornerShape(22.dp), focusedScale = 1.06f, restElevation = 2.dp, focusElevation = 24.dp,
        onFocus = { focused = it }, onClick = onClick, glare = false,
    ) {
        // Opaque: a see-through fill let the card's own shadow show inside it (the "frame within a frame").
        Box(Modifier.fillMaxSize().background(if (focused) Palette.cardFocused else Palette.cardSolid)) { content(focused) }
    }
}

// ------------------------------------------------------------------ misc

@Composable
fun QrCode(text: String, size: Dp, modifier: Modifier = Modifier) {
    val bmp = remember(text) {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
        val b = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.RGB_565)
        for (x in 0 until m.width) for (y in 0 until m.height) b.setPixel(x, y, if (m[x, y]) 0xFF1D1D1F.toInt() else -1)
        b.asImageBitmap()
    }
    Image(bmp, null, modifier.size(size), contentScale = ContentScale.FillBounds, filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
}

fun timeAgo(iso: String): String {
    val t = runCatching { java.time.Instant.parse(iso) }.getOrNull() ?: return ""
    val days = java.time.Duration.between(t, java.time.Instant.now()).toDays()
    return when {
        days <= 0 -> "今天"
        days == 1L -> "昨天"
        days < 30 -> "$days 天前"
        days < 365 -> "${days / 30} 个月前"
        else -> "${days / 365} 年前"
    }
}

fun dateZh(iso: String): String {
    val t = runCatching { java.time.OffsetDateTime.parse(iso) }.getOrNull() ?: return ""
    return "${t.year} 年 ${t.monthValue} 月 ${t.dayOfMonth} 日"
}
