package com.xingxuan.tv.data

import kotlinx.serialization.Serializable

@Serializable
data class Catalog(
    /** Format of this file; a remote catalog newer than [CatalogRepository.SCHEMA] is ignored. */
    val schemaVersion: Int = 1,
    /** Lowest versionCode of 星选 TV that can show this catalog (set by tools/publish_catalog.sh). */
    val minAppVersion: Int = 0,
    val generatedAt: String = "",
    val apps: List<AppEntry> = emptyList(),
    val featured: List<Featured> = emptyList(),
    val picks: List<String> = emptyList(),
    val collections: List<Collection> = emptyList(),
) {
    private val byId: Map<String, AppEntry> by lazy { apps.associateBy { it.id } }
    fun app(id: String): AppEntry? = byId[id]
    fun apps(ids: List<String>): List<AppEntry> = ids.mapNotNull { byId[it] }
}

@Serializable
data class AppEntry(
    val id: String,
    val repo: String,
    val name: String,
    val category: String,
    val subtitle: String,
    val description: String,
    val supports: List<String> = emptyList(),
    val owner: String = "",
    val stars: Int = 0,
    val forks: Int = 0,
    val openIssues: Int = 0,
    val license: String = "",
    val language: String = "",
    val pushedAt: String = "",
    val repoDescription: String = "",
    val homepage: String = "",
    val defaultBranch: String = "main",
    val releaseCount: Int = 0,
    val prerelease: Boolean = false,
    val include: String = "\\.apk$",
    val packageName: String? = null,
    val versionCode: Long? = null,
    /** The release tag [versionCode] was read from (the bundled release). */
    val codeTag: String? = null,
    val versionName: String? = null,
    val minSdk: Int? = null,
    val tvReady: Boolean? = null,
    val release: Release,
    val tile: String,
    val tileSource: String = "",
    val color: String = "#5A6478",
    val colorDark: String = "#2A2F38",
    val screenshots: List<String> = emptyList(),
    /** Detail-page artwork chosen by the build script: a URL, or a path inside the bundled assets. */
    val hero: String? = null,
    /** Blurred colour field made from the tile; bundled for every app, drawn under [hero]. */
    val ambient: String? = null,
) {
    val categoryLabel: String
        get() = when (category) {
            "video" -> "影音"
            "game" -> "游戏"
            "tool" -> "工具"
            "launcher" -> "桌面"
            "screensaver" -> "屏保"
            else -> "应用"
        }
    /** Bundled tiles are asset paths; tiles of apps added through the remote catalog are CDN URLs. */
    val tileUri: String get() = if ("://" in tile) tile else "file:///android_asset/$tile"
    val repoUrl: String get() = "https://github.com/$repo"
}

@Serializable
data class Release(
    val tag: String,
    val name: String = "",
    val publishedAt: String = "",
    val prerelease: Boolean = false,
    val url: String = "",
    val notes: List<String> = emptyList(),
    val assets: List<ApkAsset> = emptyList(),
)

@Serializable
data class ApkAsset(
    val name: String,
    val size: Long,
    val url: String,
    val sha256: String = "",
    val abis: List<String> = emptyList(),
)

@Serializable
data class Featured(
    val app: String,
    val eyebrow: String,
    val headline: String,
    val hero: String? = null,
)

@Serializable
data class Collection(
    val id: String,
    val title: String,
    val subtitle: String,
    val colors: List<String>,
    val apps: List<String>,
)

fun formatStars(n: Int): String = when {
    n >= 1000 -> {
        val k = n / 100 / 10.0
        if (k >= 100) "${k.toInt()}k" else "${"%.1f".format(k)}k"
    }
    else -> n.toString()
}

fun formatSize(bytes: Long): String {
    val mb = bytes / 1048576.0
    return if (mb >= 100) "${mb.toInt()} MB" else "${"%.1f".format(mb)} MB"
}
