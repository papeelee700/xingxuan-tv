package com.xingxuan.tv.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.focus.focusRequester
import com.xingxuan.tv.data.AppEntry
import com.xingxuan.tv.data.Catalog
import com.xingxuan.tv.data.formatStars
import com.xingxuan.tv.install.InstallState

private val aliases = mapOf(
    "video" to "player video media 播放器 影音",
    "game" to "game emulator 游戏 模拟器 retro",
    "tool" to "tool 工具",
    "launcher" to "launcher home 桌面 主屏 启动器",
    "screensaver" to "screensaver 屏保 wallpaper",
    "smarttube" to "youtube",
    "bbll" to "bilibili 哔哩哔哩 b站",
    "bv" to "bilibili 哔哩哔哩 b站",
    "s0undtv" to "twitch",
    "smarttwitch" to "twitch",
    "jellyfin" to "emby media server",
    "wholphin" to "jellyfin",
    "dune" to "jellyfin",
    "streamyfin" to "jellyfin",
    "moonlight" to "sunshine gamestream nvidia stream",
    "artemis" to "moonlight apollo sunshine stream",
    "localsend" to "airdrop send file share 传文件",
    "tvbro" to "browser web 浏览器",
    "leankeyboard" to "keyboard input ime 输入法",
    "matvt" to "mouse cursor 鼠标",
    "flicky" to "fdroid store",
)

fun searchApps(catalog: Catalog, q: String): List<AppEntry> {
    val needle = q.trim().lowercase()
    if (needle.isEmpty()) return emptyList()
    return catalog.apps.filter { a ->
        listOf(a.name, a.id, a.repo, a.packageName ?: "", a.subtitle, aliases[a.category] ?: "", aliases[a.id] ?: "")
            .joinToString(" ").lowercase().contains(needle)
    }.sortedWith(compareByDescending<AppEntry> { it.name.lowercase().startsWith(needle) }.thenByDescending { it.stars })
}

@Composable
fun SearchScreen(catalog: Catalog, states: Map<String, InstallState>, list: LazyListState) {
    var q by remember { mutableStateOf("") }
    val results = remember(q, catalog) { searchApps(catalog, q) }
    Box(
        Modifier.onPreviewKeyEvent { e ->
            // A Bluetooth / phone-remote keyboard types straight into the query.
            val ch = e.nativeKeyEvent.unicodeChar
            if (e.type == KeyEventType.KeyDown && ch > 0 && (Character.isLetterOrDigit(ch) || ch == ' '.code)) {
                q += ch.toChar().lowercaseChar(); true
            } else false
        },
    ) {
        PageColumn(list, top = 172) {
            item("query") {
                Row(Modifier.fillMaxWidth().height(90.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    if (q.isEmpty()) Txt("搜索应用、开发者或类别", ts(60, 500, Palette.tertiary))
                    else Txt(q, ts(64, 600, tracking = -0.01f))
                    Caret()
                }
            }
            item("keyboard") { LinearKeyboard(onKey = { q += it }, onDelete = { q = q.dropLast(1) }, onClear = { q = "" }) }
            item("results-title") {
                Column(Modifier.padding(top = 40.dp)) {
                    if (q.isBlank()) SectionTitle("大家在搜")
                    else SectionTitle("搜索结果", if (results.isEmpty()) "没有找到“$q”" else "“$q” · ${results.size} 个应用")
                }
            }
            if (q.isBlank()) {
                item("trending") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 120.dp).padding(top = 30.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        listOf("哔哩哔哩" to "bilibili", "YouTube" to "youtube", "Jellyfin" to "jellyfin", "模拟器" to "emulator", "传文件" to "send", "屏保" to "screensaver")
                            .forEach { (label, query) -> PillButton(label, height = 60.dp) { q = query } }
                    }
                }
            } else {
                tileGrid(
                    "search", results, entry = false, caption = { "${it.subtitle.take(12)} · ★ ${formatStars(it.stars)}" },
                    badge = { (states[it.id] as? InstallState.Installed)?.update == true },
                )
            }
        }
    }
}

@Composable
private fun Caret() {
    // Off screen (page kept alive in the background) the endless blink would keep the frame clock running.
    if (!LocalPageActive.current) {
        Box(Modifier.padding(start = 6.dp).width(4.dp).height(62.dp).background(Palette.text, RoundedCornerShape(2.dp)))
        return
    }
    val t = rememberInfiniteTransition(label = "caret")
    val a = t.animateFloat(
        1f, 1f,
        infiniteRepeatable(keyframes { durationMillis = 1100; 1f at 0; 1f at 500; 0f at 560; 0f at 1040 }, RepeatMode.Restart),
        label = "a",
    )
    // Blink in the layer only: the caret used to re-compose the whole query row every frame.
    Box(Modifier.padding(start = 6.dp).width(4.dp).height(62.dp).graphicsLayer { alpha = a.value }.background(Palette.text, RoundedCornerShape(2.dp)))
}

@Composable
private fun LinearKeyboard(onKey: (Char) -> Unit, onDelete: () -> Unit, onClear: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 34.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        val entry = LocalEntryFocus.current
        ('a'..'z').forEach { c -> Key(c.toString(), modifier = if (c == 'a') Modifier.focusRequester(entry) else Modifier) { onKey(c) } }
        ('0'..'9').take(0).forEach { _ -> }
        Key("空格", wide = true) { onKey(' ') }
        Key("⌫", wide = true, onClick = onDelete)
        Key("清除", wide = true, onClick = onClear)
    }
}

@Composable
private fun Key(label: String, wide: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val p = animateFloatAsState(if (focused) 1f else 0f, tween(200, easing = TvEase), label = "k")
    Box(
        modifier
            .zIndex(if (focused) 1f else 0f)
            .graphicsLayer {
                val s = 1f + 0.28f * p.value
                scaleX = s; scaleY = s
                shadowElevation = 14.dp.toPx() * p.value
                shape = RoundedCornerShape(16.dp); clip = true
            }
            .background(if (focused) Color.White else Color.Transparent)
            .tvClickable(onFocus = { focused = it }, onClick = onClick)
            .width(if (wide) 96.dp else 56.dp)
            .height(72.dp),
        contentAlignment = Alignment.Center,
    ) {
        Txt(label, ts(if (wide) 24 else 34, 500, if (focused) Color.Black else Palette.secondary))
    }
}
