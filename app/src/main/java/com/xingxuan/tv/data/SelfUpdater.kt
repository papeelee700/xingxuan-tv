package com.xingxuan.tv.data

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.xingxuan.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 星选 TV's own updates: the newest release of [REPO], published by tools/release.sh.
 *
 * Where it looks, in order:
 *  1. `update/latest.json` in the repo (written and signed by release.sh, see [SignedJson]), through jsDelivr and then
 *     a ghfast mirror of raw.githubusercontent. CDNs have no rate limit and are reachable in mainland China, so this
 *     runs on every launch; an unchanged file costs a 304.
 *  2. Only when neither answers: the GitHub API, at most every 6 hours after it answered (60 calls/hour per IP,
 *     shared by every device behind the same home router).
 *
 * When the release's tag (vX.Y.Z) is newer than this build's versionName, [entry] holds an [AppEntry] for ourselves,
 * so InstallManager downloads, verifies and installs it exactly like a catalog app. The entry is kept out of the
 * catalog (we don't list ourselves in the store); it is persisted so a known update survives a restart offline.
 */
class SelfUpdater(context: Context, private val http: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val prefs = context.getSharedPreferences("self_update", Context.MODE_PRIVATE)

    private val _entry = MutableStateFlow(loadSaved())
    /** Non-null while a newer 星选 TV release is available. */
    val entry: StateFlow<AppEntry?> = _entry.asStateFlow()

    // A result is only good for the source it came from (GitHub, or a test mock).
    private fun loadSaved(): AppEntry? =
        runCatching { prefs.getString("entry", null)?.let { json.decodeFromString(AppEntry.serializer(), it) } }.getOrNull()
            ?.takeIf { prefs.getString("source", GITHUB) == source() && isNewer(it.release.tag, BuildConfig.VERSION_NAME) }

    /** True once per release: whether to tell the user about [e] (the update popup on launch). */
    fun announceOnce(e: AppEntry): Boolean {
        if (prefs.getString("announced", null) == e.release.tag) return false
        prefs.edit { putString("announced", e.release.tag) }
        return true
    }

    /** latest.json on every call; the API fallback at most every 6 hours, unless [force]. Never throws. */
    suspend fun check(force: Boolean = false) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val source = source()
        val mockApi = DebugProps.loopback("debug.xingxuan.self_api")
        val result: Result<Release?> = when {
            mockApi != null -> runCatching { fetchApi(mockApi) }
            else -> fetchLatestJson() ?: run {
                // A change of source (a test mock switched off) checks right away.
                val fresh = prefs.getString("source", GITHUB) == source
                if (!force && fresh && now - prefs.getLong("lastApiCheck", 0L) < 6 * 3600_000L) return@withContext
                // Only an answer starts the 6-hour wait: offline at launch means try again next launch.
                runCatching { fetchApi(GITHUB_API) }.onSuccess { prefs.edit { putLong("lastApiCheck", now) } }
            }
        }
        result
            .onSuccess { rel ->
                val next = rel?.takeIf { isNewer(it.tag, BuildConfig.VERSION_NAME) }?.let(::entryFor)
                _entry.value = next
                prefs.edit {
                    putString("source", source)
                    if (next == null) remove("entry") else putString("entry", json.encodeToString(AppEntry.serializer(), next))
                }
            }
            .onFailure { Log.w(TAG, "check failed: $it") }
    }

    /** What tools/release.sh writes to update/latest.json. [body] is the release notes as written (Markdown). */
    @Serializable
    private class LatestJson(
        val tag: String,
        val name: String = "",
        val publishedAt: String = "",
        val url: String = "",
        val body: String = "",
        val assets: List<Asset> = emptyList(),
    ) {
        @Serializable
        class Asset(val name: String, val size: Long, val url: String, val sha256: String = "")
    }

    /**
     * The release described by update/latest.json from the first CDN that serves a usable copy, or null when none does
     * (offline, blocked, or nothing published yet — then the API decides).
     */
    private fun fetchLatestJson(): Result<Release?>? {
        val urls = DebugProps.loopback("debug.xingxuan.self_json")?.let { listOf(it) } ?: listOf(
            "https://cdn.jsdelivr.net/gh/$REPO@main/$LATEST_PATH",
            "https://ghfast.top/https://raw.githubusercontent.com/$REPO/main/$LATEST_PATH",
        )
        // max-age=0: always ask, with the cached ETag. CDNs hand out a max-age of hours, and a release just published
        // (and purged on jsDelivr by release.sh) should show up on the next launch.
        val fresh = CacheControl.Builder().maxAge(0, TimeUnit.SECONDS).build()
        for (url in urls) {
            try {
                val body = http.newCall(Request.Builder().url(url).cacheControl(fresh).build()).execute().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
                    SignedJson.open(r.body.bytes()) // signed by release.sh; mirrors can't change it
                }
                val l = json.decodeFromString(LatestJson.serializer(), body)
                // Only our own release downloads: anything else in that file is a mistake, not an update.
                val prefix = "https://github.com/$REPO/releases/download/"
                require(l.assets.all { it.url.startsWith(prefix) }) { "asset outside $prefix" }
                val rel = toRelease(l.tag, l.name, l.publishedAt, l.url, l.body, l.assets.map { ApkAsset(it.name, it.size, it.url, it.sha256) })
                    ?: throw IllegalStateException("no APK in it")
                return Result.success(rel)
            } catch (e: Exception) {
                Log.w(TAG, "$url: $e")
            }
        }
        return null
    }

    /** The latest non-draft, non-prerelease release with an installable APK, or null if there is none. */
    private fun fetchApi(base: String): Release? {
        val req = Request.Builder().url("$base/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        http.newCall(req).execute().use { r ->
            if (r.code == 404) return null // no release published yet
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
            val o = json.parseToJsonElement(r.body.string()).jsonObject
            val assets = o["assets"]!!.jsonArray.map { it.jsonObject }.map { a ->
                ApkAsset(
                    name = a["name"]!!.jsonPrimitive.content, size = a["size"]!!.jsonPrimitive.long,
                    url = a["browser_download_url"]!!.jsonPrimitive.content,
                    sha256 = a["digest"]?.jsonPrimitive?.contentOrNull?.removePrefix("sha256:") ?: "",
                )
            }
            val tag = o["tag_name"]!!.jsonPrimitive.content
            return toRelease(
                tag, o["name"]?.jsonPrimitive?.contentOrNull ?: tag, o["published_at"]?.jsonPrimitive?.contentOrNull ?: "",
                o["html_url"]?.jsonPrimitive?.contentOrNull ?: "", o["body"]?.jsonPrimitive?.contentOrNull ?: "", assets,
            )
        }
    }

    /** Keeps the installable APKs (no debug builds); null when there are none. */
    private fun toRelease(tag: String, name: String, publishedAt: String, url: String, body: String, assets: List<ApkAsset>): Release? {
        val apks = assets.filter { it.name.endsWith(".apk") && !it.name.contains("debug", ignoreCase = true) }
            .map { it.copy(abis = Abi.fromFileName(it.name)) }
        if (apks.isEmpty()) return null
        return Release(
            tag = tag, name = name.ifEmpty { tag }, publishedAt = publishedAt, url = url,
            // Headings ("## 更新内容") say nothing on the update card; keep the items under them.
            notes = ReleaseNotes.clean(body.lines().filterNot { it.trimStart().startsWith("#") }.joinToString("\n")),
            assets = apks,
        )
    }

    private fun entryFor(rel: Release) = AppEntry(
        id = SELF_ID, repo = REPO, name = "星选 TV", category = "tool",
        subtitle = "", description = "", packageName = BuildConfig.APPLICATION_ID,
        // "The release is newer than this build, whose code we know": InstallManager then flags an update for
        // as long as the installed code is <= ours, and learns the release's real code once it is downloaded.
        versionCode = BuildConfig.VERSION_CODE.toLong(), codeTag = "v${BuildConfig.VERSION_NAME}",
        release = rel, tile = "",
    )

    /**
     * Test hooks (with `adb reverse`): `adb shell setprop debug.xingxuan.self_json http://127.0.0.1:<port>/latest.json`
     * reads a local latest.json; `debug.xingxuan.self_api http://127.0.0.1:<port>` a local mock of the GitHub API.
     */
    private fun source(): String =
        DebugProps.loopback("debug.xingxuan.self_api") ?: DebugProps.loopback("debug.xingxuan.self_json") ?: GITHUB

    companion object {
        private const val TAG = "SelfUpdate"
        const val REPO = "papeelee700/xingxuan-tv"
        const val SELF_ID = "_self"
        /** Where tools/release.sh puts the newest release's description in the repo. */
        const val LATEST_PATH = "update/latest.json"
        private const val GITHUB = "github"
        private const val GITHUB_API = "https://api.github.com"

        /** Compares dotted version numbers, ignoring a leading "v" and any "-suffix" ("v0.10.1" > "0.9"). */
        fun isNewer(tag: String, current: String): Boolean {
            fun parts(s: String) = s.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+')
                .split('.').map { it.toIntOrNull() ?: 0 }
            val a = parts(tag); val b = parts(current)
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }
}

/** `adb shell setprop` test hooks. Only loopback URLs are honoured, so nothing on a real box can be redirected. */
object DebugProps {
    fun get(name: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String
    }.getOrNull().orEmpty()

    fun loopback(name: String): String? {
        val v = get(name).trimEnd('/')
        return v.takeIf { it.startsWith("http://127.0.0.1:") || it.startsWith("http://localhost:") }
    }
}
