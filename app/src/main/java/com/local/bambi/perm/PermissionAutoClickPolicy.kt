package com.local.bambi.perm

import android.os.SystemClock
import java.util.Locale

/**
 * 无障碍辅助点击系统权限弹窗的纯策略（白名单 + 严格条件）。
 *
 * 只在同时满足以下条件时允许点击「允许」：
 *  1. 事件来自已知权限控制器包名；
 *  2. 本应用刚刚发起过运行时权限请求（30 秒窗口，见 [PermissionRequestTracker]）；
 *  3. 弹窗文本里出现本应用标识（默认应用名 bambi / 本包名）；
 *  4. 当前处于项圈佩戴/锁定期/自动激活流程；
 *  5. 按钮文本**精确**命中多语言允许词白名单（不包含任何拒绝词），1.5 秒内不重复点。
 *
 * 没有命中白名单（ROM 文案变化/未知语言）就什么都不做，保留 PermissionWatchdog 的通知 + 跳转兜底。
 */
object PermissionAutoClickPolicy {

    val PERMISSION_CONTROLLER_PACKAGES = setOf(
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
    )

    private val DENY_WORDS = listOf(
        "don't allow", "don’t allow", "do not allow", "deny", "not allow",
        "不允许", "不允許", "拒绝", "拒絕", "取消", "cancel",
        "許可しない", "許可しません", "拒否",
        "nicht zulassen", "nicht erlauben", "ablehnen", "verweigern",
        "não permitir", "não permita", "negar", "recusar", "não",
        "ne pas autoriser", "refuser",
    )

    private val ALLOW_LABELS = setOf(
        // English
        "allow", "allow all", "while using the app", "only this time", "allow only while using the app",
        "allow this time", "allow once", "allow while using app", "only this time only",
        // 简体中文
        "允许", "始终允许", "仅在使用该应用时允许", "使用时允许", "仅限这一次", "本次运行允许",
        "仅在使用中允许", "允许所有", "只允许这一次", "本次允许", "仅限此次", "始终允许",
        // 繁體中文
        "允許", "僅在使用該應用程式時允許", "僅限此次", "只允許這一次",
        // 日本語
        "許可", "常に許可", "アプリの使用中のみ許可", "今回のみ", "今回のみ許可", "アプリの使用中は許可", "すべて許可",
        // Deutsch
        "zulassen", "immer zulassen", "nur während der nutzung der app zulassen", "nur dieses mal zulassen",
        "nur bei verwendung der app zulassen", "alle zulassen", "einmal zulassen",
        // Português (Brasil)
        "permitir", "permitir sempre", "permitir enquanto o app estiver em uso",
        "permitir somente durante o uso do app", "permitir apenas durante o uso do app",
        "permitir apenas desta vez", "só desta vez", "permitir uma vez", "permitir tudo",
    )

    const val REQUEST_WINDOW_MS = 30_000L
    const val CLICK_COOLDOWN_MS = 1_500L

    fun normalize(text: String): String = text
        .trim()
        .lowercase(Locale.ROOT)
        .replace('’', '\'')
        .replace(Regex("\\s+"), " ")

    fun isPermissionController(pkg: String?): Boolean = pkg != null && pkg in PERMISSION_CONTROLLER_PACKAGES

    fun isDenyLabel(text: String): Boolean {
        val n = normalize(text)
        if (n.isEmpty()) return false
        return DENY_WORDS.any { n == it || n.contains(it) && it !in setOf("não") } || n == "não"
    }

    fun isAllowLabel(text: String): Boolean {
        val n = normalize(text)
        if (n.isEmpty() || isDenyLabel(n)) return false
        return n in ALLOW_LABELS
    }

    /** 弹窗文字里出现本应用标识（品牌名或包名）才认为可能属于本应用请求。 */
    fun mentionsOwnApp(texts: Collection<String>, markers: List<String>): Boolean {
        val haystack = texts.joinToString(" ") { normalize(it) }
        return markers.any { m -> m.isNotBlank() && haystack.contains(normalize(m)) }
    }

    fun isCollarActive(ownerOrTerm: Boolean, autopilotRunning: Boolean): Boolean = ownerOrTerm || autopilotRunning

    fun shouldAutoClick(
        pkg: String?,
        texts: Collection<String>,
        appMarkers: List<String>,
        ownerOrTerm: Boolean,
        autopilotRunning: Boolean,
        awaitingRequest: Boolean,
        nowMs: Long,
        lastClickAtMs: Long,
    ): Boolean {
        if (!isPermissionController(pkg)) return false
        if (!awaitingRequest) return false
        if (!isCollarActive(ownerOrTerm, autopilotRunning)) return false
        if (!mentionsOwnApp(texts, appMarkers)) return false
        if (texts.none { isAllowLabel(it) }) return false
        if (lastClickAtMs > 0L && nowMs - lastClickAtMs < CLICK_COOLDOWN_MS) return false
        return true
    }
}

/** 本应用刚刚发起过系统运行时权限请求的时间窗口。 */
object PermissionRequestTracker {
    @Volatile
    private var untilElapsedMs: Long = 0L

    fun mark(nowElapsedMs: Long = SystemClock.elapsedRealtime(), windowMs: Long = PermissionAutoClickPolicy.REQUEST_WINDOW_MS) {
        untilElapsedMs = nowElapsedMs + windowMs
    }

    fun isAwaiting(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean =
        untilElapsedMs > 0L && nowElapsedMs in 0..untilElapsedMs

    fun clear() {
        untilElapsedMs = 0L
    }
}
