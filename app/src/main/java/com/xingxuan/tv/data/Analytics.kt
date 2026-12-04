package com.xingxuan.tv.data

import android.content.Context
import android.os.Bundle
import androidx.core.content.edit
import com.umeng.analytics.MobclickAgent
import com.umeng.commonsdk.UMConfigure
import com.umeng.umcrash.UMCrash
import com.xingxuan.tv.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Usage statistics through 友盟+ U-App (reachable in mainland China; Google Analytics is not, from these boxes).
 *
 * On by default (no first-launch prompt, by the owner's choice); users can turn it off in 已安装与更新, which
 * stops collection at once and keeps the SDK uninitialised on later launches. Builds without analytics.properties
 * have no AppKey and collect nothing.
 *
 * What we send ourselves: page views (manual page mode) and events — app ids of pages opened, installs, updates.
 * The SDK adds its own session and device data (device identifiers, model, system version, network), as described
 * in the privacy note.
 *
 * Crash reports go through U-APM (same AppKey, started by the same UMConfigure.init, so the same switch turns both
 * off): Java and native crashes and ANRs only. Its performance monitors (jank, launch time, memory, network, pages,
 * power, leak dumps in a separate process) stay off: they cost a weak TV box more than they would tell us.
 */
class Analytics(private val context: Context) {
    private val prefs = context.getSharedPreferences("analytics", Context.MODE_PRIVATE)
    val available = BuildConfig.UMENG_APPKEY.isNotEmpty()

    private val _consent = MutableStateFlow(prefs.getBoolean(KEY_CONSENT, true))
    /** Whether statistics are on: true unless the user turned them off. */
    val consent: StateFlow<Boolean> = _consent.asStateFlow()

    @Volatile private var started = false
    private var page: String? = null

    /** Application.onCreate: the SDK's pre-init, then the real start unless statistics were turned off. */
    fun preInit() {
        if (!available) return
        // SDK logs: debug builds, or `adb shell setprop log.tag.XingXuanUM DEBUG` (then restart the app).
        UMConfigure.setLogEnabled(BuildConfig.DEBUG || android.util.Log.isLoggable("XingXuanUM", android.util.Log.DEBUG))
        UMConfigure.preInit(context, BuildConfig.UMENG_APPKEY, BuildConfig.UMENG_CHANNEL)
        if (_consent.value) start()
    }

    fun setConsent(granted: Boolean) {
        prefs.edit { putBoolean(KEY_CONSENT, granted) }
        _consent.value = granted
        if (!available) return
        UMConfigure.submitPolicyGrantResult(context, granted)
        if (granted) start() else if (started) { MobclickAgent.disable(); started = false }
    }

    private fun start() {
        if (started) return
        UMConfigure.submitPolicyGrantResult(context, true)
        // Must come before UMConfigure.init, which starts U-APM.
        UMCrash.initConfig(Bundle().apply {
            for (k in listOf(UMCrash.KEY_ENABLE_CRASH_JAVA, UMCrash.KEY_ENABLE_CRASH_NATIVE, UMCrash.KEY_ENABLE_CRASH_UNEXP, UMCrash.KEY_ENABLE_ANR))
                putBoolean(k, true)
            for (k in listOf(UMCrash.KEY_ENABLE_PA, UMCrash.KEY_ENABLE_LAUNCH, UMCrash.KEY_ENABLE_MEM, UMCrash.KEY_ENABLE_NET,
                UMCrash.KEY_ENABLE_H5PAGE, UMCrash.KEY_ENABLE_PAGE, UMCrash.KEY_ENABLE_POWER, UMCrash.KEY_ENABLE_FLUTTER,
                UMCrash.KEY_ENABLE_MEMLEAK, UMCrash.KEY_ENABLE_CODE_LOG))
                putBoolean(k, false)
        })
        UMConfigure.init(context, BuildConfig.UMENG_APPKEY, BuildConfig.UMENG_CHANNEL, UMConfigure.DEVICE_TYPE_BOX, "")
        // Compose screens aren't Activities: pages are reported by hand ([screen]); sessions still come from the Activity.
        MobclickAgent.setPageCollectionMode(MobclickAgent.PageMode.MANUAL)
        started = true
        page?.let { MobclickAgent.onPageStart(it) }
        // Test hook: `adb shell setprop debug.xingxuan.crash_test 1`, then launch: crashes 8 s in (the report is
        // sent on the next launch). Clear it with `setprop debug.xingxuan.crash_test ""`.
        if (DebugProps.get("debug.xingxuan.crash_test") == "1") {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ throw RuntimeException("U-APM 测试崩溃") }, 8_000)
        }
    }

    /** A custom event; its id must also be registered in the U-App console (事件管理) to show up in reports. */
    fun event(name: String, params: Map<String, Any?> = emptyMap()) {
        if (!started) return
        val clean = params.filterValues { it != null }.mapValues { (_, v) ->
            when (v) {
                is Boolean -> if (v) 1 else 0
                is Number -> v
                else -> v.toString().take(100)
            }
        }
        MobclickAgent.onEventObject(context, name, clean.toMutableMap<String, Any>())
    }

    /** The page now on screen; [extra] is sent as a `page_view` event so per-app pages can be told apart. */
    fun screen(name: String, extra: Map<String, Any?> = emptyMap()) {
        val prev = page
        page = name
        if (!started) return
        if (prev != null) MobclickAgent.onPageEnd(prev)
        MobclickAgent.onPageStart(name)
        if (extra.isNotEmpty()) event("page_view", mapOf("page" to name) + extra)
    }

    /** Activity onPause / onResume: close and reopen the current page so its duration excludes time away. */
    fun pause() { if (started) page?.let { MobclickAgent.onPageEnd(it) } }
    fun resume() { if (started) page?.let { MobclickAgent.onPageStart(it) } }

    companion object {
        private const val KEY_CONSENT = "consent"
    }
}
