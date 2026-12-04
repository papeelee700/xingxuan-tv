@file:OptIn(ExperimentalFoundationApi::class)

package com.xingxuan.tv.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.xingxuan.tv.data.Abi
import com.xingxuan.tv.data.AppEntry
import com.xingxuan.tv.data.Catalog
import com.xingxuan.tv.data.formatSize
import com.xingxuan.tv.data.formatStars
import com.xingxuan.tv.install.InstallState
import kotlinx.coroutines.delay

private fun lh(v: Int) = TextUnit(v.toFloat(), TextUnitType.Sp)

@Composable
fun DetailScreen(app: AppEntry, catalog: Catalog, states: Map<String, InstallState>) {
    val nav = LocalNav.current
    val state = states[app.id]
    val list = rememberLazyListState()
    val getFocus = remember { FocusRequester() }
    var textDialog by remember { mutableStateOf<Pair<String, String>?>(null) }
    val hero = remember(app, catalog) { detailHero(catalog, app) }
    val ambient = remember(app) { detailAmbient(app) }
    val asset = remember(app) { Abi.pick(app.release.assets) }
    val similar = remember(app, catalog) {
        catalog.apps.filter { it.id != app.id && it.category == app.category }
            .sortedByDescending { it.stars }.take(8)
    }

    LaunchedEffect(app.id) { delay(80); runCatching { getFocus.requestFocus() } }

    Box(Modifier.fillMaxSize()) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val keep = remember(density) { with(density) { KeepVisibleBringIntoView(110.dp.toPx(), 150.dp.toPx()) } }
        PageColumn(list, top = 0, spec = keep) {
            item("header") {
                Box(Modifier.fillMaxWidth().height(1050.dp)) {
                    // Artwork band that scrolls with the page and fades into the light background.
                    Box(Modifier.fillMaxWidth().height(HERO_H.dp)) {
                        // The app's own colour always lies underneath: while a screenshot is still loading the band
                        // is tinted (not a blank light area that the image then darkens — the "flash").
                        val c = parseColor(app.color)
                        Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(c.copy(alpha = 0.55f), c.copy(alpha = 0.18f)))))
                        // Bundled blurred backdrop from the app's own tile: every app has one, it loads from the
                        // APK in a frame, and it stays visible when the network picture is slow or unreachable.
                        if (ambient != null) {
                            AsyncImage(rememberSizedRequest(ambient, HERO_W, HERO_H), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        }
                        if (hero != null) {
                            AsyncImage(rememberSizedRequest(hero, HERO_W, HERO_H), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        }
                        // Fade into the page early enough that the dark title and description (from ~300dp down)
                        // sit on a mostly light veil even over dark screenshots.
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                            0.3f to Color.Transparent, 0.56f to Palette.bg.copy(alpha = 0.72f),
                            0.8f to Palette.bg.copy(alpha = 0.93f), 0.94f to Palette.bg,
                        )))
                    }
                    // Coming back up into the top row (from 预览 or anything below) always lands on 获取/更新/打开,
                    // not on whichever button happens to be nearest; moves inside the row are unaffected.
                    Row(
                        Modifier.padding(start = 120.dp, end = 120.dp, top = 300.dp).fillMaxWidth()
                            .focusProperties { onEnter = { runCatching { getFocus.requestFocus() } } }
                            .focusGroup(),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom,
                    ) {
                        Column(Modifier.width(980.dp)) {
                            AsyncImage(
                                rememberSizedRequest(app.tileUri, DETAIL_TILE_W, DETAIL_TILE_H), app.name,
                                Modifier.width(DETAIL_TILE_W.dp).height(DETAIL_TILE_H.dp).graphicsLayer {
                                    shadowElevation = 22.dp.toPx(); shape = RoundedCornerShape(18.dp); clip = true
                                },
                                contentScale = ContentScale.Crop,
                            )
                            Txt(app.name, ts(76, 600, tracking = -0.02f), Modifier.padding(top = 30.dp), maxLines = 1)
                            Txt("${app.owner} · ${app.subtitle}", ts(28, 400, Palette.secondary), Modifier.padding(top = 10.dp), maxLines = 1)
                            Row(Modifier.padding(top = 36.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.focusRequester(getFocus)) { GetButton(state) { nav.primary(app) } }
                                if (state is InstallState.Installed) {
                                    PillButton("卸载") { nav.installs.uninstallIntent(app)?.let(nav.startActivity) }
                                }
                                PillButton("源码仓库") { nav.showQr(app.name, app.repoUrl) }
                            }
                            Txt(statusLine(app, state, asset), ts(22, 400, Palette.secondary), Modifier.padding(top = 18.dp).height(30.dp), maxLines = 1)
                        }
                        Column(Modifier.width(600.dp).padding(bottom = 48.dp)) {
                            Txt(app.description, ts(27, 400, Palette.body, lineHeight = lh(43)), maxLines = 5)
                            Box(Modifier.padding(top = 12.dp)) {
                                PillButton("更多", height = 52.dp) { textDialog = app.name to (app.description + "\n\n" + app.repoDescription).trim() }
                            }
                        }
                    }
                    InfoStrip(app, asset, Modifier.align(Alignment.BottomStart))
                }
            }
            if (app.screenshots.isNotEmpty()) {
                item("shots") {
                    Shelf("预览", topGap = 20.dp) {
                        items(app.screenshots) { url ->
                            LiftCard(Modifier.width(800.dp).height(450.dp), RoundedCornerShape(18.dp), focusedScale = 1.06f, onClick = {}) {
                                AsyncImage(url, null, Modifier.fillMaxSize().background(Palette.placeholder), contentScale = ContentScale.Crop)
                            }
                        }
                    }
                }
            }
            item("about") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 120.dp).padding(top = 30.dp),
                    horizontalArrangement = Arrangement.spacedBy(120.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Txt("简介", ts(34, 600))
                        Txt(app.description, ts(26, 400, Palette.body, lineHeight = lh(43)), Modifier.padding(top = 20.dp))
                        if (app.repoDescription.isNotBlank()) {
                            Txt(app.repoDescription, ts(22, 400, Palette.tertiary, lineHeight = lh(34)), Modifier.padding(top = 14.dp), maxLines = 3)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Txt("新功能", ts(34, 600))
                            Spacer(Modifier.weight(1f))
                            Txt("${app.release.tag.take(24)} · ${dateZh(app.release.publishedAt)}", ts(22, 400, Palette.tertiary))
                        }
                        val notes = app.release.notes.ifEmpty { listOf("这个版本没有附带更新说明。") }
                        notes.take(5).forEach { line ->
                            Row(Modifier.padding(top = 12.dp)) {
                                Txt("•", ts(26, 400, Palette.secondary), Modifier.width(26.dp))
                                Txt(line, ts(26, 400, Palette.body, lineHeight = lh(38)), maxLines = 2)
                            }
                        }
                        Box(Modifier.padding(top = 18.dp)) {
                            PillButton("完整更新说明", height = 52.dp) { textDialog = "${app.name} ${app.release.tag}" to notes.joinToString("\n") { "• $it" } }
                        }
                    }
                }
            }
            item("supports") { Supports(app) }
            item("info") { InfoGrid(app, asset) }
            if (similar.isNotEmpty()) {
                item("similar") {
                    Column(Modifier.padding(top = 50.dp)) {
                        Shelf("你可能也喜欢") { items(similar, key = { it.id }) { AppTile(it, "similar/${app.id}/${it.id}") } }
                    }
                }
            }
        }
    }

    textDialog?.let { (title, body) ->
        val ok = remember { FocusRequester() }
        DialogPanel({ textDialog = null }) {
            Column(Modifier.width(1100.dp)) {
                Txt(title, ts(38, 600))
                Txt(body, ts(26, 400, Palette.body, lineHeight = lh(42)), Modifier.padding(top = 22.dp, bottom = 36.dp), maxLines = 16)
                PillButton("好", Modifier.focusRequester(ok), minWidth = 220.dp, height = 72.dp) { textDialog = null }
            }
        }
        LaunchedEffect(Unit) { delay(60); runCatching { ok.requestFocus() } }
    }
}

private fun statusLine(app: AppEntry, state: InstallState?, asset: com.xingxuan.tv.data.ApkAsset?): String = when (state) {
    is InstallState.Downloading -> "正在下载 ${formatSize(state.bytes)} / ${formatSize(state.total)} · 再按一下取消"
    InstallState.Verifying -> "正在校验安装包…"
    InstallState.Installing -> "在系统安装界面按 ↓ 再按 → 选中「安装」，然后按 OK"
    is InstallState.Incompatible -> state.reason
    is InstallState.Failed -> state.message
    is InstallState.Installed -> if (state.update) "已安装 ${state.versionName.take(20)} · 新版本 ${app.release.tag.take(20)}" else "已安装 ${state.versionName.take(24)}"
    else -> asset?.let { "来自 GitHub Releases · ${it.name.take(48)}" } ?: ""
}

@Composable
private fun InfoStrip(app: AppEntry, asset: com.xingxuan.tv.data.ApkAsset?, modifier: Modifier) {
    val cells = listOf(
        Triple("GitHub Star", formatStars(app.stars), "★★★★★"),
        Triple("版本", app.release.tag.removePrefix("v").take(12), timeAgo(app.release.publishedAt)),
        Triple("大小", asset?.let { formatSize(it.size).substringBefore(" ") } ?: "—", if (asset != null) "MB" else "不支持此设备"),
        Triple("类别", app.categoryLabel, app.subtitle.take(8)),
        licenseCell(app.license),
        Triple("语言", app.language.ifBlank { "—" }, "主要语言"),
    )
    Column(modifier.fillMaxWidth().padding(horizontal = 120.dp)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.separator))
        Row(Modifier.fillMaxWidth().padding(top = 30.dp, bottom = 10.dp)) {
            cells.forEachIndexed { i, (label, value, note) ->
                if (i > 0) Box(Modifier.width(1.dp).height(110.dp).background(Palette.hairline))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Txt(label, ts(20, 400, Palette.tertiary))
                    Txt(value, ts(34, 600), Modifier.padding(top = 8.dp), maxLines = 1)
                    Txt(note, ts(20, 400, Palette.tertiary), Modifier.padding(top = 4.dp), maxLines = 1)
                }
            }
        }
    }
}

private fun licenseCell(spdx: String): Triple<String, String, String> = when {
    spdx.isBlank() -> Triple("许可证", "—", "未声明")
    spdx == "NOASSERTION" || spdx == "NONE" -> Triple("许可证", "其他", "见仓库说明")
    spdx.contains("-") -> Triple("许可证", spdx.substringBefore("-"), spdx.substringAfter("-"))
    else -> Triple("许可证", spdx, "开源许可")
}

private val supportText = mapOf(
    "gamepad" to ("游戏手柄" to "蓝牙或 USB 手柄"),
    "remote" to ("电视遥控器" to "方向键和 OK 键即可操作"),
    "keyboard" to ("键盘与鼠标" to "可以接入键盘鼠标使用"),
    "voice" to ("语音" to "支持遥控器语音搜索"),
)

@Composable
private fun Supports(app: AppEntry) {
    val items = app.supports.mapNotNull { supportText[it] }.toMutableList()
    if (app.tvReady == false) items += "无电视桌面图标" to "从星选 TV 里打开，或在设置-应用中找到它"
    if (items.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 120.dp).padding(top = 60.dp)) {
        Txt("支持", ts(34, 600))
        Row(Modifier.fillMaxWidth().padding(top = 30.dp), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
            items.take(4).forEach { (title, desc) ->
                SoftCard(Modifier.weight(1f).height(150.dp)) {
                    Column(Modifier.padding(horizontal = 32.dp, vertical = 30.dp)) {
                        Txt(title, ts(28, 600))
                        Txt(desc, ts(22, 400, Palette.secondary), Modifier.padding(top = 8.dp), maxLines = 2)
                    }
                }
            }
            repeat((3 - items.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun InfoGrid(app: AppEntry, asset: com.xingxuan.tv.data.ApkAsset?) {
    val rows = listOf(
        "仓库" to app.repo,
        "包名" to (app.packageName ?: "—"),
        "Forks / Issues" to "${formatStars(app.forks)} · ${app.openIssues} 个未关闭",
        "最近提交" to timeAgo(app.pushedAt),
        "安装包" to (asset?.let { "${it.name} · ${formatSize(it.size)}" } ?: "没有适合这台设备的安装包"),
        "完整性校验" to if (asset?.sha256?.isNotEmpty() == true) "GitHub 提供 SHA-256，下载后自动校验" else "项目未提供校验值",
        "发布渠道" to if (app.release.prerelease) "测试版（项目只发布了预发布版本）" else "正式版",
        "最低系统" to (app.minSdk?.let { "Android API $it" } ?: "—"),
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = 120.dp).padding(top = 70.dp)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.separator))
        Txt("信息", ts(34, 600), Modifier.padding(top = 30.dp))
        rows.chunked(4).forEach { chunk ->
            Row(Modifier.fillMaxWidth().padding(top = 26.dp), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                chunk.forEach { (k, v) ->
                    Column(Modifier.weight(1f)) {
                        Txt(k, ts(20, 400, Palette.tertiary))
                        Txt(v, ts(24, 400), Modifier.padding(top = 8.dp), maxLines = 2)
                    }
                }
            }
        }
    }
}
