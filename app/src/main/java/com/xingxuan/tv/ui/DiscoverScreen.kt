@file:OptIn(ExperimentalFoundationApi::class)

package com.xingxuan.tv.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.layout.onPlaced
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import com.xingxuan.tv.data.AppEntry
import com.xingxuan.tv.data.Catalog
import com.xingxuan.tv.data.formatStars
import com.xingxuan.tv.install.InstallState
import kotlinx.coroutines.delay

@Composable
fun PageColumn(
    list: LazyListState, top: Int = 172,
    spec: androidx.compose.foundation.gestures.BringIntoViewSpec? = null,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    val pageSpec = spec ?: remember { PivotBringIntoView(0.3f) }
    val scope = rememberCoroutineScope()
    val scroller = remember(list) { PageScroller(list, scope) }
    scroller.spec = pageSpec
    val itemModifier = remember(scroller) { PageScrollElement(scroller) }
    val firstItemModifier = remember(scroller) { PageScrollElement(scroller, first = true) }
    CompositionLocalProvider(LocalBringIntoViewSpec provides pageSpec) {
        LazyColumn(
            Modifier.fillMaxSize().onPlaced { scroller.viewport = it }, state = list,
            contentPadding = PaddingValues(top = top.dp, bottom = 140.dp),
        ) { PageListScope(this, itemModifier, firstItemModifier).content() }
    }
}

@Composable
fun DiscoverScreen(catalog: Catalog, states: Map<String, InstallState>, list: LazyListState) {
    val nav = LocalNav.current
    val byStars = remember(catalog) { catalog.apps.sortedByDescending { it.stars } }
    val recent = remember(catalog) { catalog.apps.sortedByDescending { it.release.publishedAt }.take(10) }
    PageColumn(list) {
        item("featured") { FeaturedCarousel(catalog, list) }
        item("picks") {
            Shelf("编辑精选") {
                items(catalog.apps(catalog.picks), key = { it.id }) { AppTile(it, "picks/${it.id}") }
            }
        }
        item("collections") {
            Shelf("专题合集", gap = 48.dp) {
                items(catalog.collections, key = { it.id }) { c ->
                    val k = "collection/${c.id}"
                    Box(Modifier.returnFocus(k)) {
                        CollectionCard(c, catalog.apps(c.apps)) { nav.returnFocus = k; nav.open(Route.CollectionList(c.id)) }
                    }
                }
            }
        }
        item("top") {
            Shelf("Star 排行", "按 GitHub Star 数") {
                itemsIndexed(byStars.take(10), key = { _, a -> a.id }) { i, a ->
                    AppTile(a, "top/${a.id}", caption = "★ ${formatStars(a.stars)}", rank = i + 1)
                }
            }
        }
        item("games") {
            Shelf("游戏与模拟器", "记得先连上手柄") {
                items(catalog.apps.filter { it.category == "game" }, key = { it.id }) { AppTile(it, "games/${it.id}", caption = it.subtitle) }
            }
        }
        item("recent") {
            Shelf("最近更新", "来自各项目的 GitHub Releases") {
                items(recent, key = { it.id }) { a ->
                    AppTile(a, "recent/${a.id}", caption = "${timeAgo(a.release.publishedAt)} · ${a.release.tag.take(16)}", badge = (states[a.id] as? InstallState.Installed)?.update == true)
                }
            }
        }
        item("categories") { CategoryRow(catalog) }
        item("footer") {
            Txt(
                "收录 ${catalog.apps.size} 款 GitHub 上的电视应用 · 安装包直接取自各项目 Releases，提供了 SHA-256 的下载后自动校验",
                ts(22, 400, Palette.tertiary), Modifier.fillMaxWidth().padding(top = 70.dp).padding(horizontal = 120.dp),
            )
        }
    }
}

@Composable
private fun FeaturedCarousel(catalog: Catalog, page: LazyListState) {
    val nav = LocalNav.current
    val entry = LocalEntryFocus.current
    val features = remember(catalog) { catalog.featured.mapNotNull { f -> catalog.app(f.app)?.let { f to it } } }
    if (features.isEmpty()) return
    val n = features.size
    // Endless carousel: a long virtual strip that starts in the middle, so there is always a neighbour on both sides.
    val virtual = n * 1000
    val startAt = n * 500
    val row = rememberLazyListState(initialFirstVisibleItemIndex = startAt)
    var index by remember { mutableIntStateOf(startAt) }
    var focused by remember { mutableStateOf(false) }

    // Auto-advance like the App Store while the carousel isn't being browsed — and only while the page
    // sits at the top, so a carousel scroll never competes with the user scrolling the shelves below.
    val atTop by remember { derivedStateOf { page.firstVisibleItemIndex == 0 && page.firstVisibleItemScrollOffset < 40 } }
    // …and only while the page is on screen (tab pages are kept alive in the background).
    val pageActive = LocalPageActive.current
    LaunchedEffect(focused, atTop, pageActive) {
        while (!focused && atTop && pageActive) {
            delay(7000)
            index += 1
            row.animateScrollToItem(index)
        }
    }
    Column(Modifier.fillMaxWidth().graphicsLayer().onFocusChanged { focused = it.hasFocus }) {
        CompositionLocalProvider(LocalBringIntoViewSpec provides CenterBringIntoView) {
            LazyRow(
                Modifier.fillMaxWidth().height(432.dp), state = row,
                contentPadding = PaddingValues(horizontal = 435.dp, vertical = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(36.dp),
            ) {
                items(virtual, key = { it }) { i ->
                    val (f, app) = features[i % n]
                    val m = if (i == index) Modifier.focusRequester(entry) else Modifier
                    Box(m.returnFocus("featured/$i")) {
                        FeaturedBanner(app, f, onFocus = { if (it) { index = i; nav.prefetch(app) } }) { nav.openApp(app, "featured/$i") }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.Center) {
            (0 until n).forEach { i ->
                val on = i == index % n
                val w by animateDpAsState(if (on) 30.dp else 10.dp, tween(300, easing = TvEase), label = "dot")
                val c by animateColorAsState(if (on) Palette.text else Palette.dot, label = "dotc")
                Box(Modifier.padding(horizontal = 6.dp).width(w).height(10.dp).clip(CircleShape).background(c))
            }
        }
    }
}

@Composable
private fun CategoryRow(catalog: Catalog) {
    val nav = LocalNav.current
    val cats = listOf("video", "game", "tool", "screensaver")
    Column(Modifier.fillMaxWidth().graphicsLayer().padding(top = 20.dp)) {
        SectionTitle("类别")
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 120.dp).padding(top = 30.dp),
            horizontalArrangement = Arrangement.spacedBy(36.dp),
        ) {
            cats.forEach { c ->
                val n = catalog.apps.count { it.category == c }
                val k = "category/$c"
                CategoryCard(c, n, Modifier.weight(1f).returnFocus(k)) { nav.returnFocus = k; nav.open(Route.CategoryList(c)) }
            }
        }
    }
}

/** Per-category look: two-tone gradient (light → deep) and the oversized word set into the card. */
private class CategoryLook(val word: String, val light: Color, val deep: Color)

private val categoryLooks = mapOf(
    "video" to CategoryLook("MOVIE", Color(0xFFFF8A65), Color(0xFFD81B60)),
    "game" to CategoryLook("PLAY", Color(0xFF3DDBA6), Color(0xFF0B7F74)),
    "tool" to CategoryLook("TOOLS", Color(0xFF5CB8FF), Color(0xFF1D55D0)),
    "screensaver" to CategoryLook("DREAM", Color(0xFFFFB648), Color(0xFFE2522A)),
)

private val CategoryTitle = ts(34, 600, Color.White, tracking = -0.01f)
private val CategoryCount = ts(21, 500, Color.White.copy(alpha = 0.8f))

/**
 * The giant word: a hairline outline that fades from soft white at cap height to nothing at the baseline,
 * so it reads as light set into the card rather than ink printed on it. Same size on every card (4–5 letters).
 */
// System Roboto Black: a static font, so the outline has no overlapping-contour seams (variable Geist does).
private val CategoryWord = ts(90, 900, tracking = -0.02f).copy(
    fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
    brush = Brush.verticalGradient(0.2f to Color.White.copy(alpha = 0.7f), 0.95f to Color.White.copy(alpha = 0f)),
    drawStyle = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.2f),
)

/**
 * Category tile: an opaque colour card with the category's name, its count, and an oversized English word
 * bleeding off the bottom-right edge (clipped by the card), like a magazine cover line.
 */
@Composable
private fun CategoryCard(category: String, count: Int, modifier: Modifier, onClick: () -> Unit) {
    val look = categoryLooks[category] ?: CategoryLook("APPS", Color(0xFF9AA4B8), Color(0xFF4C566A))
    LiftCard(modifier.height(196.dp), RoundedCornerShape(24.dp), focusedScale = 1.07f, focusElevation = 30.dp, onClick = onClick) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.linearGradient(listOf(look.light, look.deep), start = androidx.compose.ui.geometry.Offset.Zero, end = androidx.compose.ui.geometry.Offset.Infinite),
            ),
        )
        androidx.compose.foundation.text.BasicText(
            look.word,
            Modifier.align(Alignment.BottomStart)
                .wrapContentSize(Alignment.BottomStart, unbounded = true)
                .offset(x = 20.dp, y = 24.dp),
            style = CategoryWord,
            maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Visible,
        )
        Column(Modifier.padding(start = 28.dp, top = 24.dp)) {
            Txt(categoryTitle(category), CategoryTitle, maxLines = 1)
            Txt("$count 款", CategoryCount, Modifier.padding(top = 6.dp), maxLines = 1)
        }
    }
}

/** 4-up grid of app tiles inside a page column. */
fun androidx.compose.foundation.lazy.LazyListScope.tileGrid(
    keyPrefix: String, apps: List<AppEntry>, width: Int = 384, cols: Int = 4, startPad: Int = 120,
    caption: (AppEntry) -> String = { it.subtitle }, rank: Boolean = false, badge: (AppEntry) -> Boolean = { false },
    entry: Boolean = true,
) {
    apps.chunked(cols).forEachIndexed { r, rowApps ->
        item("$keyPrefix/row$r") {
            Row(
                Modifier.fillMaxWidth().graphicsLayer().padding(start = startPad.dp, top = 30.dp, bottom = 26.dp),
                horizontalArrangement = Arrangement.spacedBy(48.dp),
            ) {
                val entryReq = LocalEntryFocus.current
                rowApps.forEachIndexed { c, a ->
                    AppTile(
                        a, "$keyPrefix/${a.id}", width = width.dp, caption = caption(a), rank = if (rank) r * cols + c + 1 else null, badge = badge(a),
                        modifier = if (entry && r == 0 && c == 0) Modifier.focusRequester(entryReq) else Modifier,
                    )
                }
            }
        }
    }
}

@Composable
fun CategoryTabScreen(catalog: Catalog, states: Map<String, InstallState>, list: LazyListState, sections: List<Pair<String, String>>) {
    PageColumn(list) {
        sections.forEach { (cat, title) ->
            val apps = catalog.apps.filter { it.category == cat }.sortedByDescending { it.stars }
            if (apps.isEmpty()) return@forEach
            item("h/$cat") {
                Column(Modifier.padding(top = 26.dp)) { SectionTitle(title, "${apps.size} 款") }
            }
            tileGrid(cat, apps, badge = { (states[it.id] as? InstallState.Installed)?.update == true })
        }
    }
}

@Composable
fun ChartsScreen(catalog: Catalog, states: Map<String, InstallState>, list: LazyListState) {
    var mode by remember { mutableIntStateOf(0) }
    val apps = remember(catalog, mode) {
        when (mode) {
            0 -> catalog.apps.sortedByDescending { it.stars }
            else -> catalog.apps.sortedByDescending { it.release.publishedAt }
        }
    }
    PageColumn(list, top = 168) {
        item("seg") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                val entry = LocalEntryFocus.current
                listOf("Star 总榜", "最近更新").forEachIndexed { i, label ->
                    PillButton(label, (if (i == 0) Modifier.focusRequester(entry) else Modifier).padding(horizontal = 4.dp), height = 56.dp, selected = i == mode, onFocus = { if (it) mode = i }) { mode = i }
                }
            }
        }
        tileGrid(
            "chart$mode", apps, width = 360, startPad = 168, rank = true, entry = false,
            caption = { if (mode == 0) "${it.categoryLabel} · ★ ${formatStars(it.stars)}" else "${timeAgo(it.release.publishedAt)} · ${it.release.tag.take(14)}" },
            badge = { (states[it.id] as? InstallState.Installed)?.update == true },
        )
    }
}

@Composable
fun AppGridScreen(title: String, subtitle: String?, apps: List<AppEntry>, states: Map<String, InstallState>) {
    val list = rememberLazyListState()
    PageColumn(list, top = 96) {
        item("title") {
            Column(Modifier.padding(horizontal = 120.dp)) {
                Txt(title, ts(56, 600, tracking = -0.01f))
                if (subtitle != null) Txt(subtitle, ts(26, 400, Palette.secondary), Modifier.padding(top = 10.dp))
                Spacer(Modifier.height(10.dp))
            }
        }
        tileGrid("grid", apps, badge = { (states[it.id] as? InstallState.Installed)?.update == true })
    }
}

@Composable
fun InstalledScreen(catalog: Catalog, states: Map<String, InstallState>, self: AppEntry?) {
    val nav = LocalNav.current
    val list = rememberLazyListState()
    val installed = catalog.apps.filter { states[it.id] is InstallState.Installed }
    val updates = installed.filter { (states[it.id] as InstallState.Installed).update }
    var mirror by remember { mutableStateOf(nav.installs.mirror) }
    val analytics = (androidx.compose.ui.platform.LocalContext.current.applicationContext as com.xingxuan.tv.XingXuanApp).analytics
    val consent by analytics.consent.collectAsState()
    PageColumn(list, top = 96) {
        item("title") {
            Column(Modifier.padding(horizontal = 120.dp)) {
                Txt("已安装与更新", ts(56, 600, tracking = -0.01f))
                Txt(
                    if (installed.isEmpty()) "还没有通过星选 TV 安装的应用" else "${installed.size} 款已安装 · ${if (updates.isEmpty()) "全部是最新版本" else "${updates.size} 款可更新"}",
                    ts(26, 400, Palette.secondary), Modifier.padding(top = 10.dp, bottom = 20.dp),
                )
                if (self != null) SelfUpdateCard(self, states[self.id])
                if (updates.isNotEmpty()) {
                    PillButton("全部更新", minWidth = 260.dp) { updates.forEach { nav.installs.install(it) } }
                }
            }
        }
        tileGrid(
            "installed", installed, entry = self == null, // with an update of 星选 TV itself, its button is entered first
            caption = { a -> (states[a.id] as InstallState.Installed).let { if (it.update) "可更新到 ${a.release.tag.take(14)}" else "v${it.versionName.take(18)}" } },
            badge = { (states[it.id] as? InstallState.Installed)?.update == true },
        )
        item("mirror") {
            Column(Modifier.padding(horizontal = 120.dp).padding(top = 50.dp)) {
                Txt("下载线路", ts(34, 600))
                Txt(
                    "国内网络常常连不上 github.com，默认走加速镜像。GitHub 提供了 SHA-256 的安装包下载后逐字节校验，镜像无法替换文件；没有校验值的老安装包会先尝试直连，连不上才走镜像。",
                    ts(24, 400, Palette.secondary, lineHeight = androidx.compose.ui.unit.TextUnit(36f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    Modifier.padding(top = 10.dp, bottom = 28.dp).width(1300.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    com.xingxuan.tv.install.InstallManager.MIRRORS.forEach { (prefix, label) ->
                        PillButton(label, height = 64.dp, selected = mirror == prefix) {
                            nav.installs.mirror = prefix; mirror = prefix; nav.toast("下载线路：$label")
                        }
                    }
                }
                if (analytics.available) {
                    Txt("匿名统计", ts(34, 600), Modifier.padding(top = 50.dp))
                    Txt(
                        "通过友盟+ 匿名统计页面访问和应用安装，并上报崩溃日志，用于改进精选内容和修复问题；友盟+ 会收集设备标识、型号、系统版本和网络类型，不含个人信息。",
                        ts(24, 400, Palette.secondary, lineHeight = androidx.compose.ui.unit.TextUnit(36f, androidx.compose.ui.unit.TextUnitType.Sp)),
                        Modifier.padding(top = 10.dp, bottom = 28.dp).width(1300.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        PillButton("开启", height = 64.dp, selected = consent) { analytics.setConsent(true); nav.toast("已开启匿名统计") }
                        PillButton("关闭", height = 64.dp, selected = !consent) { analytics.setConsent(false); nav.toast("已关闭匿名统计") }
                    }
                }
                Txt("长按应用磁贴上的 OK 键可以快速打开、更新或卸载。", ts(22, 400, Palette.tertiary), Modifier.padding(top = 40.dp))
                Txt(
                    "星选 TV v${com.xingxuan.tv.BuildConfig.VERSION_NAME}${if (self == null) " · 已是最新版本" else ""}",
                    ts(22, 400, Palette.tertiary), Modifier.padding(top = 12.dp),
                )

            }
        }
    }
}

/** 星选 TV's own update, above the installed apps: what's new and the same Get / progress button as a detail page. */
@Composable
private fun SelfUpdateCard(self: AppEntry, state: InstallState?) {
    val nav = LocalNav.current
    val status = when (state) {
        is InstallState.Downloading -> "正在下载 ${com.xingxuan.tv.data.formatSize(state.bytes)} / ${com.xingxuan.tv.data.formatSize(state.total)} · 再按一下取消"
        InstallState.Verifying -> "正在校验安装包…"
        InstallState.Installing -> "正在打开系统安装界面…"
        is InstallState.Failed -> state.message
        is InstallState.Incompatible -> state.reason
        else -> self.release.notes.take(3).joinToString("　").ifEmpty { "当前 v${com.xingxuan.tv.BuildConfig.VERSION_NAME}" }
    }
    Row(
        Modifier.padding(bottom = 28.dp).width(1300.dp).clip(RoundedCornerShape(24.dp)).background(Palette.cardSolid)
            .padding(horizontal = 40.dp, vertical = 30.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(36.dp),
    ) {
        androidx.compose.foundation.Image(
            androidx.compose.ui.res.painterResource(com.xingxuan.tv.R.mipmap.ic_launcher), null,
            Modifier.size(96.dp),
        )
        Column(Modifier.weight(1f)) {
            Txt("星选 TV ${self.release.tag.take(16)} 可更新", ts(32, 600))
            Txt(status, ts(24, 400, Palette.secondary), Modifier.padding(top = 8.dp), maxLines = 1)
            Txt("当前 v${com.xingxuan.tv.BuildConfig.VERSION_NAME} · 由系统安装界面完成更新，装好后选「打开」回到星选 TV",
                ts(22, 400, Palette.tertiary), Modifier.padding(top = 6.dp), maxLines = 1)
        }
        GetButton(state, Modifier.focusRequester(LocalEntryFocus.current)) { nav.showUpdate() }
    }
}

@Suppress("unused")
private val keepSize = Modifier.size(0.dp)

@Suppress("unused")
private fun keepAlign() = Alignment.Center
