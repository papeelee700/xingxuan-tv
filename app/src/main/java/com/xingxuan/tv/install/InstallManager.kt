package com.xingxuan.tv.install

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.xingxuan.tv.data.Abi
import com.xingxuan.tv.data.ApkAsset
import com.xingxuan.tv.data.AppEntry
import com.xingxuan.tv.data.CatalogRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

sealed interface InstallState {
    data object NotInstalled : InstallState
    data class Installed(val versionName: String, val versionCode: Long, val update: Boolean) : InstallState
    data class Downloading(val progress: Float, val bytes: Long, val total: Long) : InstallState
    data object Verifying : InstallState
    data object Installing : InstallState
    data class Incompatible(val reason: String) : InstallState
    data class Failed(val message: String) : InstallState
}

/** One-off things the UI must do on our behalf (they need an Activity). */
sealed interface InstallEvent {
    data class NeedsUnknownSourcesPermission(val intent: Intent) : InstallEvent
    data class Message(val text: String) : InstallEvent
}

class InstallManager(
    private val context: Context,
    private val http: OkHttpClient,
    private val catalog: CatalogRepository,
    private val scope: CoroutineScope,
    /** 星选 TV's own pending update (see SelfUpdater): installed through this same pipeline, not listed in the catalog. */
    private val self: StateFlow<AppEntry?>,
    private val analytics: com.xingxuan.tv.data.Analytics,
) {
    private val pm: PackageManager = context.packageManager
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val apkDir = File(context.cacheDir, "apks").apply { mkdirs() }

    private val _states = MutableStateFlow<Map<String, InstallState>>(emptyMap())
    val states: StateFlow<Map<String, InstallState>> = _states.asStateFlow()

    private val _events = MutableSharedFlow<InstallEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<InstallEvent> = _events

    private val jobs = mutableMapOf<String, Job>()
    private val sessionToApp = mutableMapOf<Int, String>()

    /** Download route: "" = straight from GitHub, otherwise a URL prefix of a GitHub download mirror. */
    var mirror: String
        get() = prefs.getString("mirror", DEFAULT_MIRROR) ?: DEFAULT_MIRROR
        set(v) = prefs.edit { putString("mirror", v) }

    init {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = refreshAll()
        }, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch { catalog.catalog.collect { refreshAll() } }
        scope.launch { self.collect { refreshAll() } }
        // Session results come back through a receiver registered at runtime: some TV ROMs (Dangbei)
        // drop broadcasts aimed at manifest-declared receivers ("skip broadcast").
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val app = i.getStringExtra(EXTRA_APP_ID) ?: return
                @Suppress("DEPRECATION")
                onSessionResult(
                    app, i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
                    i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE), i.getParcelableExtra(Intent.EXTRA_INTENT),
                )
            }
        }, IntentFilter(ACTION_INSTALL_RESULT), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    // ---------------------------------------------------------------- package names & versions

    fun packageNameOf(app: AppEntry): String? = prefs.getString("pkg.${app.id}", null) ?: app.packageName

    private fun installedInfo(app: AppEntry): PackageInfo? {
        val pkg = packageNameOf(app) ?: return null
        return runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()
    }

    private fun PackageInfo.code(): Long = if (Build.VERSION.SDK_INT >= 28) longVersionCode else @Suppress("DEPRECATION") versionCode.toLong()

    /** Version code that belongs to the app's current release, when we know it (from the build script or a download). */
    private fun knownCodeFor(app: AppEntry): Long? {
        prefs.getLong("code.${app.id}.${app.release.tag}", -1L).takeIf { it > 0 }?.let { return it }
        return if (app.codeTag == null || app.codeTag == app.release.tag) app.versionCode else null
    }

    private fun baseState(app: AppEntry): InstallState {
        val info = installedInfo(app)
        if (info != null) {
            val installedCode = info.code()
            val known = knownCodeFor(app)
            val update = when {
                known != null -> installedCode < known
                // A release newer than the one we have a version code for: an update if they run that older build.
                app.versionCode != null -> installedCode <= app.versionCode
                else -> false
            }
            return InstallState.Installed(info.versionName ?: "", installedCode, update)
        }
        Abi.incompatibleReason(app)?.let { return InstallState.Incompatible(it) }
        return InstallState.NotInstalled
    }

    /** A catalog app, or our own update entry. */
    private fun appById(id: String): AppEntry? = catalog.catalog.value.app(id) ?: self.value?.takeIf { it.id == id }

    fun refreshAll() {
        val apps = catalog.catalog.value.apps + listOfNotNull(self.value)
        _states.update { old ->
            apps.associate { app ->
                val cur = old[app.id]
                val busy = cur is InstallState.Downloading || cur is InstallState.Verifying || cur is InstallState.Installing
                app.id to if (busy && jobs[app.id]?.isActive == true || cur is InstallState.Installing && busy) cur!! else baseState(app)
            }
        }
    }

    private fun set(id: String, s: InstallState) = _states.update { it + (id to s) }

    // ---------------------------------------------------------------- actions

    fun launchIntent(app: AppEntry): Intent? {
        val pkg = packageNameOf(app) ?: return null
        return (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun uninstallIntent(app: AppEntry): Intent? {
        val pkg = packageNameOf(app) ?: return null
        return Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * The per-app "install unknown apps" page. Some TV ROMs (e.g. Dangbei) drop it but keep Android TV's
     * "Security & restrictions › Unknown sources" list, so fall back to that, then to Settings.
     */
    fun unknownSourcesIntent(): Intent {
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        return (candidates.firstOrNull { it.resolveActivity(pm) != null } ?: candidates.last()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    val unknownSourcesIsDirect: Boolean
        get() = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).resolveActivity(pm) != null

    fun cancel(app: AppEntry) {
        jobs.remove(app.id)?.cancel()
        apkDir.listFiles()?.filter { it.name.startsWith("${app.id}-") && it.name.endsWith(".part") }?.forEach { it.delete() }
        set(app.id, baseState(app))
    }

    fun install(app: AppEntry) {
        if (jobs[app.id]?.isActive == true) return
        if (!pm.canRequestPackageInstalls()) {
            _events.tryEmit(InstallEvent.NeedsUnknownSourcesPermission(unknownSourcesIntent()))
            return
        }
        val asset = Abi.pick(app.release.assets)
        if (asset == null) {
            set(app.id, InstallState.Incompatible(Abi.incompatibleReason(app) ?: "这台设备不受支持"))
            return
        }
        analytics.event("install_start", mapOf("app_id" to app.id, "update" to (installedInfo(app) != null), "version" to app.release.tag))
        jobs[app.id] = scope.launch(Dispatchers.IO) {
            try {
                val apk = download(app, asset)
                set(app.id, InstallState.Verifying)
                learnFromApk(app, apk)
                if (app.packageName == context.packageName) {
                    installSelf(app, apk)
                } else {
                    set(app.id, InstallState.Installing)
                    commitSession(app, apk)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "install ${app.id} failed", e)
                analytics.event("install_fail", mapOf("app_id" to app.id, "reason" to (e.message ?: e.javaClass.simpleName)))
                set(app.id, InstallState.Failed(e.message ?: "安装失败"))
                _events.tryEmit(InstallEvent.Message("${app.name}：${e.message ?: "安装失败"}"))
            }
        }
    }

    private suspend fun download(app: AppEntry, asset: ApkAsset): File {
        val out = File(apkDir, "${app.id}-${asset.sha256.take(12).ifEmpty { app.release.tag.filter { it.isLetterOrDigit() } }}.apk")
        if (out.exists() && out.length() == asset.size && (asset.sha256.isEmpty() || sha256(out) == asset.sha256)) return out
        apkDir.listFiles()?.filter { it.name.startsWith("${app.id}-") }?.forEach { it.delete() }

        val part = File(out.path + ".part")
        val md = MessageDigest.getInstance("SHA-256")
        set(app.id, InstallState.Downloading(0f, 0, asset.size))
        // With a published SHA-256 a mirror can't swap the file, so use it straight away. Without one, try
        // GitHub first and only fall back to the mirror if GitHub can't be reached from this network.
        val routes = when {
            mirror.isEmpty() -> listOf(asset.url)
            asset.sha256.isNotEmpty() -> listOf(mirror + asset.url, asset.url)
            else -> listOf(asset.url, mirror + asset.url)
        }
        var lastError: Exception? = null
        for (url in routes) {
            try {
                md.reset()
                fetch(app, asset, url, part, md)
                lastError = null
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "download via $url failed: $e")
                lastError = e
            }
        }
        lastError?.let { throw IllegalStateException("无法连接下载服务器，请检查网络或在「已安装与更新」里换一条下载线路") }
        set(app.id, InstallState.Verifying)
        val digest = md.digest().joinToString("") { "%02x".format(it) }
        if (asset.sha256.isNotEmpty() && !digest.equals(asset.sha256, ignoreCase = true)) {
            part.delete()
            throw IllegalStateException("校验失败：文件与 GitHub 发布的不一致")
        }
        if (!part.renameTo(out)) throw IllegalStateException("无法保存安装包")
        return out
    }

    private suspend fun fetch(app: AppEntry, asset: ApkAsset, url: String, part: File, md: MessageDigest) {
        val client = http.newBuilder().connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS).build()
        val call = client.newCall(Request.Builder().url(url).build())
        // Cancelling the install job must also abort the socket read.
        val job = currentCoroutineContext()[Job]
        val handle = job?.invokeOnCompletion { if (it != null) call.cancel() }
        try { fetchInto(call, app, asset, part, md) } finally { handle?.dispose() }
    }

    private suspend fun fetchInto(call: okhttp3.Call, app: AppEntry, asset: ApkAsset, part: File, md: MessageDigest) {
        call.execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
            val total = r.body.contentLength().takeIf { it > 0 } ?: asset.size
            r.body.byteStream().use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastEmit = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        val now = System.nanoTime()
                        // ~4 updates a second is plenty for the ring and keeps the UI from re-composing constantly.
                        if (now - lastEmit > 250_000_000L) {
                            lastEmit = now
                            set(app.id, InstallState.Downloading((done.toFloat() / total).coerceIn(0f, 1f), done, total))
                        }
                    }
                    if (done != total) throw IllegalStateException("下载不完整")
                }
            }
        }
    }

    private fun learnFromApk(app: AppEntry, apk: File) {
        val info = pm.getPackageArchiveInfo(apk.path, 0) ?: throw IllegalStateException("安装包已损坏")
        prefs.edit {
            putString("pkg.${app.id}", info.packageName)
            putLong("code.${app.id}.${app.release.tag}", info.code())
        }
        val installed = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull() ?: return
        if (installed.code() > info.code()) {
            throw IllegalStateException("已安装的版本更新（${installed.versionName}），无需降级")
        }
        // Catch a key change here, with a clear message, instead of a bare failure from the system installer.
        val have = signatures(installed.packageName, null)
        val got = signatures(null, apk)
        if (have != null && got != null && have != got) {
            throw IllegalStateException("安装包的签名与已安装的版本不同，无法覆盖安装，请先卸载旧版本")
        }
    }

    /** Signing certificates (hex) of an installed package or of an APK file; null when they can't be read. */
    @Suppress("DEPRECATION")
    private fun signatures(pkg: String?, apk: File?): Set<String>? = runCatching {
        val info = if (pkg != null) pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
        else pm.getPackageArchiveInfo(apk!!.path, PackageManager.GET_SIGNATURES)
        info?.signatures?.takeIf { it.isNotEmpty() }?.map { it.toCharsString() }?.toSet()
    }.getOrNull()

    private fun commitSession(app: AppEntry, apk: File) {
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setSize(apk.length())
            prefs.getString("pkg.${app.id}", null)?.let { setAppPackageName(it) }
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        synchronized(sessionToApp) { sessionToApp[id] = app.id }
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out, 256 * 1024) }
                session.fsync(out)
            }
            val intent = Intent(ACTION_INSTALL_RESULT).setPackage(context.packageName).putExtra(EXTRA_APP_ID, app.id)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(context, id, intent, flags)
            session.commit(pi.intentSender)
        }
    }

    /**
     * Our own update goes through the system installer's screen rather than a session: installing over ourselves
     * ends this process, and only that screen's 「打开」 brings 星选 TV back (Dangbei drops MY_PACKAGE_REPLACED for
     * manifest receivers). Backing out of it leaves the update offered as before.
     */
    private fun installSelf(app: AppEntry, apk: File) {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        @Suppress("DEPRECATION")
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(Intent.EXTRA_INSTALLER_PACKAGE_NAME, context.packageName)
        jobs.remove(app.id)
        set(app.id, baseState(app))
        analytics.event("self_update_install", mapOf("version" to app.release.tag))
        context.startActivity(intent)
    }

    /** Called by [InstallResultReceiver]. */
    internal fun onSessionResult(appId: String, status: Int, message: String?, confirm: Intent?) {
        val app = appById(appId) ?: return
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { runCatching { context.startActivity(it) } }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                jobs.remove(appId)
                apkDir.listFiles()?.filter { it.name.startsWith("$appId-") }?.forEach { it.delete() }
                set(appId, baseState(app))
                _events.tryEmit(InstallEvent.Message("${app.name} 已安装"))
                analytics.event("install_success", mapOf("app_id" to appId, "version" to app.release.tag))
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                jobs.remove(appId)
                set(appId, baseState(app))
            }
            else -> {
                jobs.remove(appId)
                val text = when (status) {
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> "与已安装的版本签名不同，请先卸载旧版本"
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "这台设备无法安装此版本"
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "存储空间不足"
                    else -> message ?: "安装失败"
                }
                set(appId, InstallState.Failed(text))
                _events.tryEmit(InstallEvent.Message("${app.name}：$text"))
                analytics.event("install_fail", mapOf("app_id" to appId, "reason" to text))
            }
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "Install"
        const val PREFS = "install"
        const val EXTRA_APP_ID = "app_id"
        const val ACTION_INSTALL_RESULT = "com.xingxuan.tv.INSTALL_RESULT"
        /** github.com is unreachable from many networks in mainland China; this mirror tested fast there. */
        const val DEFAULT_MIRROR = "https://ghfast.top/"
        val MIRRORS = listOf(
            "https://ghfast.top/" to "加速镜像 ghfast.top（推荐）",
            "" to "直连 GitHub",
            "https://gh-proxy.com/" to "加速镜像 gh-proxy.com",
        )
    }
}
