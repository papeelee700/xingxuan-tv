package com.xingxuan.tv.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.xingxuan.tv.BuildConfig
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Catalog = the curated list (apps, texts, featured, picks, collections), built by tools/build_catalog.py.
 *
 * - Base: the remote catalog published by tools/publish_catalog.sh to the `catalog/` folder of [REPO], fetched on
 *   every launch ([fetchRemote]) through jsDelivr (reachable in mainland China), then a raw.githubusercontent
 *   mirror. The last good copy is kept on disk; without one, the catalog bundled in the APK's assets is used.
 *   Its images are bundled assets when the APK has them, else CDN URLs next to that catalog.json.
 * - Live numbers: stars and each app's newest release are refreshed daily inside the published catalog by a GitHub
 *   Actions job (tools/refresh_catalog.py), so a TV normally never calls the GitHub API. Only when the catalog we have
 *   is older than [STALE_MS] (the job stopped, or the CDN can't be reached and we're on the bundled copy) does
 *   [refresh] ask the API itself, merged over the base until a newer catalog arrives.
 */
class CatalogRepository(
    private val context: Context,
    private val http: OkHttpClient,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val liveFile = File(context.filesDir, "catalog-live.json")
    private val remoteFile = File(context.filesDir, "catalog-remote.json")
    /** Where [remoteFile] came from: a cached catalog only counts while that is still one of [remoteUrls]. */
    private val remoteSourceFile = File(context.filesDir, "catalog-remote.src")
    /** fetchRemote and refresh both replace the catalog; one at a time, so neither overwrites the other's result. */
    private val mutex = Mutex()
    // Declared before _catalog: loadInitial() reads it.
    private val prefs = context.getSharedPreferences("catalog", Context.MODE_PRIVATE)

    private val _catalog = MutableStateFlow(loadInitial())
    val catalog: StateFlow<Catalog> = _catalog.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private fun loadInitial(): Catalog {
        val cached = runCatching { remoteSourceFile.readText() in remoteUrls() }.getOrDefault(false)
        val base = (if (cached) runCatching { json.decodeFromString<Catalog>(remoteFile.readText()) }.getOrNull() else null)
            ?.takeIf { usable(it) }?.let(::withCodeTags)
            ?: withCodeTags(context.assets.open("catalog.json").use { json.decodeFromString<Catalog>(it.readBytes().decodeToString()) })
        val live = runCatching { json.decodeFromString<Catalog>(liveFile.readText()) }.getOrNull() ?: return base
        return withLive(base, live)
    }

    private fun withCodeTags(c: Catalog) = c.copy(apps = c.apps.map { it.copy(codeTag = it.codeTag ?: it.release.tag) })

    /**
     * Keep [base]'s list/order/curation; only take newer numbers + releases from [live] — and only while [live] was
     * fetched after [base] was generated (a catalog refreshed since then has the newer numbers).
     */
    private fun withLive(base: Catalog, live: Catalog): Catalog {
        if (prefs.getLong("liveAt", 0L) <= isoMillis(base.generatedAt)) return base
        return base.copy(apps = base.apps.map { b -> live.app(b.id)?.let { mergeLive(b, it) } ?: b })
    }

    private fun isoMillis(iso: String): Long = runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(iso)!!.time
    }.getOrDefault(0L)

    private fun usable(c: Catalog) = c.schemaVersion <= SCHEMA && c.minAppVersion <= BuildConfig.VERSION_CODE && c.apps.isNotEmpty()

    // ---------------------------------------------------------------- remote catalog

    /** Paths the APK bundles (tiles/…, ambient/…, hero/…); anything else in a remote catalog is loaded from the CDN. */
    private val bundledImages: Set<String> by lazy {
        listOf("tiles", "ambient", "hero").flatMap { d -> context.assets.list(d).orEmpty().map { "$d/$it" } }.toSet()
    }

    /**
     * Fetch the published catalog (every launch; the HTTP cache makes an unchanged one a 304). A source that can't be
     * reached, or serves a file without our signature ([SignedJson]), falls through to the next; one that answers with something unusable (bad JSON, newer format, needs a
     * newer app) is ignored, keeping what we have. Never throws.
     */
    suspend fun fetchRemote() = withContext(Dispatchers.IO) {
        for (url in remoteUrls()) {
            val body = try {
                // max-age=0: always ask the server, with the cached ETag (an unchanged catalog is a 304). CDNs send a
                // max-age of hours, and a catalog just published and purged on jsDelivr must show up on the next launch.
                // (OkHttp's no-cache would skip the cache altogether and download the whole file every time.)
                val fresh = CacheControl.Builder().maxAge(0, java.util.concurrent.TimeUnit.SECONDS).build()
                val bytes = http.newCall(Request.Builder().url(url).cacheControl(fresh).build()).execute().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
                    r.body.bytes()
                }
                // A mirror that rewrote the catalog could point downloads at any APK: only our signature counts.
                // A bad one is that source's problem, so try the next.
                SignedJson.open(bytes)
            } catch (e: Exception) {
                Log.w(TAG, "remote catalog $url: $e"); continue
            }
            val remote = runCatching { resolve(json.decodeFromString<Catalog>(body), url.substringBeforeLast('/') + "/") }
                .onFailure { Log.w(TAG, "remote catalog $url unusable: $it") }.getOrNull() ?: return@withContext
            mutex.withLock {
                runCatching {
                    val tmp = File(remoteFile.path + ".tmp")
                    tmp.writeText(json.encodeToString(Catalog.serializer(), remote))
                    if (tmp.renameTo(remoteFile)) remoteSourceFile.writeText(url) else tmp.delete()
                }
                // Live numbers only from an actual GitHub refresh, not from the base being replaced.
                val live = runCatching { json.decodeFromString<Catalog>(liveFile.readText()) }.getOrNull()
                _catalog.value = if (live == null) remote else withLive(remote, live)
            }
            Log.i(TAG, "remote catalog from $url: ${remote.apps.size} apps")
            return@withContext
        }
    }

    /** Validate a downloaded catalog and point its non-bundled images at [baseUrl]. Throws when it can't be used. */
    private fun resolve(raw: Catalog, baseUrl: String): Catalog {
        require(raw.schemaVersion <= SCHEMA) { "schemaVersion ${raw.schemaVersion} > $SCHEMA" }
        require(raw.minAppVersion <= BuildConfig.VERSION_CODE) { "needs app version ${raw.minAppVersion}" }
        require(raw.apps.isNotEmpty()) { "no apps" }
        require(raw.apps.map { it.id }.toSet().size == raw.apps.size) { "duplicate app ids" }
        fun img(path: String?): String? = when {
            path == null || "://" in path || path in bundledImages -> path
            else -> baseUrl + path
        }
        val apps = raw.apps.map { it.copy(tile = img(it.tile)!!, ambient = img(it.ambient), hero = img(it.hero), codeTag = it.codeTag ?: it.release.tag) }
        val ids = apps.map { it.id }.toSet()
        return raw.copy(
            apps = apps,
            featured = raw.featured.filter { it.app in ids }.map { it.copy(hero = img(it.hero)) },
            picks = raw.picks.filter { it in ids },
            collections = raw.collections.map { c -> c.copy(apps = c.apps.filter { it in ids }) }.filter { it.apps.isNotEmpty() },
        )
    }

    private fun remoteUrls(): List<String> {
        // Test hook: `adb shell setprop debug.xingxuan.catalog_url http://127.0.0.1:<port>/catalog/catalog.json`
        // (with `adb reverse`) reads a local mock instead. Only loopback addresses are honoured.
        DebugProps.loopback("debug.xingxuan.catalog_url")?.let { return listOf(it) }
        return listOf(
            "https://cdn.jsdelivr.net/gh/$REPO@main/catalog/catalog.json",
            "https://ghfast.top/https://raw.githubusercontent.com/$REPO/main/catalog/catalog.json",
        )
    }

    private fun mergeLive(base: AppEntry, live: AppEntry): AppEntry =
        base.copy(
            stars = live.stars, forks = live.forks, openIssues = live.openIssues, pushedAt = live.pushedAt,
            release = if (live.release.publishedAt > base.release.publishedAt) live.release else base.release,
        )

    @Volatile private var rateLimited = false

    /**
     * The fallback for a stale catalog (see the class comment); a no-op while the catalog is fresh, unless [force].
     * GitHub allows 60 unauthenticated API calls per hour per IP and a full refresh costs two per app, so refresh at
     * most every 12 hours, and stop as soon as GitHub says we're over the limit. An attempt that ran into the limit
     * is retried an hour later at the soonest (the GenTV home asks for content on every focus, and each may call this).
     */
    suspend fun refresh(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (_refreshing.value) return@withContext
        val now = System.currentTimeMillis()
        if (!force && now - isoMillis(_catalog.value.generatedAt) < STALE_MS) return@withContext
        val last = prefs.getLong("lastRefresh", 0L)
        if (!force && now - last < 12 * 3600_000L) return@withContext
        if (!force && now - prefs.getLong("lastAttempt", 0L) < 3600_000L) return@withContext
        prefs.edit().putLong("lastAttempt", now).apply()
        rateLimited = false
        _refreshing.value = true
        try { mutex.withLock {
            val current = _catalog.value
            val gate = Semaphore(4)
            val updated = coroutineScope {
                current.apps.map { app -> async { gate.withPermit { runCatching { refreshApp(app) }.getOrElse { app } } } }.awaitAll()
            }
            val next = current.copy(apps = updated)
            _catalog.value = next
            runCatching { liveFile.writeText(json.encodeToString(Catalog.serializer(), next)) }
                .onSuccess { prefs.edit().putLong("liveAt", System.currentTimeMillis()).apply() }
            if (!rateLimited) prefs.edit().putLong("lastRefresh", System.currentTimeMillis()).apply()
        } } finally {
            _refreshing.value = false
        }
    }

    private fun get(url: String): String? {
        if (rateLimited) return null
        val req = Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) {
                if (r.code == 403 || r.code == 429) rateLimited = true
                Log.w(TAG, "GET $url -> ${r.code}")
                return null
            }
            return r.body.string()
        }
    }

    private fun refreshApp(app: AppEntry): AppEntry {
        var out = app
        get("https://api.github.com/repos/${app.repo}")?.let { body ->
            val o = json.parseToJsonElement(body).jsonObject
            out = out.copy(
                stars = o["stargazers_count"]?.jsonPrimitive?.int ?: out.stars,
                forks = o["forks_count"]?.jsonPrimitive?.int ?: out.forks,
                openIssues = o["open_issues_count"]?.jsonPrimitive?.int ?: out.openIssues,
                pushedAt = o["pushed_at"]?.jsonPrimitive?.contentOrNull ?: out.pushedAt,
            )
        }
        get("https://api.github.com/repos/${app.repo}/releases?per_page=10")?.let { body ->
            pickRelease(app, json.parseToJsonElement(body).jsonArray)?.let { rel ->
                if (rel.publishedAt >= out.release.publishedAt) out = out.copy(release = carryAbis(app.release, rel))
            }
        }
        return out
    }

    /** Same release-picking rule as tools/build_catalog.py. */
    private fun pickRelease(app: AppEntry, arr: JsonArray): Release? {
        val include = Regex(app.include)
        val skip = Regex("debug|x86", RegexOption.IGNORE_CASE)
        for (el in arr) {
            val o = el.jsonObject
            if (o.bool("draft")) continue
            val pre = o.bool("prerelease")
            if (pre && !app.prerelease) continue
            val assets = o["assets"]!!.jsonArray.map { it.jsonObject }.filter {
                val n = it.str("name")
                n.endsWith(".apk") && include.containsMatchIn(n) && !skip.containsMatchIn(n)
            }.map {
                val n = it.str("name")
                ApkAsset(
                    name = n, size = it["size"]!!.jsonPrimitive.long, url = it.str("browser_download_url"),
                    sha256 = it["digest"]?.jsonPrimitive?.contentOrNull?.removePrefix("sha256:") ?: "",
                    abis = Abi.fromFileName(n),
                )
            }
            if (assets.isEmpty()) continue
            return Release(
                tag = o.str("tag_name"), name = o["name"]?.jsonPrimitive?.contentOrNull ?: o.str("tag_name"),
                publishedAt = o.str("published_at"), prerelease = pre, url = o.str("html_url"),
                notes = ReleaseNotes.clean(o["body"]?.jsonPrimitive?.contentOrNull), assets = assets,
            )
        }
        return null
    }

    /** ABI lists for universal APKs were learned by the build script; keep them across refreshes. */
    private fun carryAbis(old: Release, new: Release): Release {
        val universalAbis = old.assets.firstOrNull { Abi.fromFileName(it.name).isEmpty() && it.abis.isNotEmpty() }?.abis
        return new.copy(assets = new.assets.map { a ->
            if (a.abis.isEmpty() && universalAbis != null) a.copy(abis = universalAbis) else a
        })
    }

    private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.bool(k: String) = this[k]?.jsonPrimitive?.boolean ?: false

    companion object {
        private const val TAG = "Catalog"
        /** Newest catalog format this build understands. */
        const val SCHEMA = 1
        /** A catalog whose numbers are older than this is refreshed from the GitHub API (the daily job runs at 04:17). */
        private const val STALE_MS = 3 * 24 * 3600_000L
        private const val REPO = SelfUpdater.REPO
    }
}

object ReleaseNotes {
    private val image = Regex("!\\[[^\\]]*]\\([^)]*\\)")
    private val link = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val html = Regex("<[^>]+>")
    private val url = Regex("https?://\\S+")

    fun clean(body: String?, limit: Int = 10): List<String> {
        val out = mutableListOf<String>()
        for (raw in (body ?: "").replace("\r", "").split('\n')) {
            var s = raw.trim()
            if (s.isEmpty() || s.startsWith("<!--") || s.startsWith("|") || s.startsWith("```") || s.startsWith("---")) continue
            s = s.replace(image, "").replace(link, "$1").replace(html, "")
                .replace(Regex("^#+\\s*"), "").replace(Regex("^[-*+]\\s+"), "")
                .replace("**", "").replace("__", "").replace("`", "").replace(url, "").trim()
            val low = s.lowercase()
            if (s.length < 3 || low.startsWith("full changelog") || low.startsWith("what's changed") || low.startsWith("new contributors")) continue
            out += s.take(160)
            if (out.size >= limit) break
        }
        return out
    }
}
