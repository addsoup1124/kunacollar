package com.local.bambi.admin

import java.util.Locale

/**
 * AutoPilot 纯文本/窗口策略（JVM 可测）。
 * 无障碍节点遍历/手势仍留在 DeviceOwnerAutoPilot 的 Android 薄层。
 */
internal object AutoPilotPolicy {

    /** 只允许在系统设置/安全中心/权限弹窗这类窗口里做自动操作；其它 App 不动。 */
    fun isTrustedAutomationWindow(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        if (pkg == "android" || pkg == "com.android.systemui") return true
        val p = pkg.lowercase(Locale.US)
        return p.contains("settings") || p.contains("security") || p.contains("permission")
    }

    /** 一个节点文本是否应被当成「允许」按钮（排除不允许/取消等包含 allow 的短词）。 */
    fun isAllowLabel(text: String, allowLabels: List<String>, denyHints: List<String>): Boolean {
        val t = text.trim()
        if (t.isBlank()) return false
        if (denyHints.any { t.contains(it, ignoreCase = true) }) return false
        return allowLabels.any { t.equals(it, ignoreCase = true) }
    }

    private val EXACT_SIX = Regex("^\\d{6}$")
    private val LOOSE_SIX = Regex("(?<!\\d)(\\d{3})[\\s-]?(\\d{3})(?!\\d)")

    /** 从一段节点文本里提取 6 位配对码；匹配不到返回 null。 */
    fun pairingCodeFromText(raw: String): String? {
        val s = raw.trim()
        if (EXACT_SIX.matches(s)) return s
        val m = LOOSE_SIX.find(s) ?: return null
        return m.groupValues[1] + m.groupValues[2]
    }
}
