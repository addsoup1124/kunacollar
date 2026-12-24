package com.local.bambi.admin

/**
 * AutoPilot 纯文本/窗口策略（JVM 可测）。
 * 无障碍节点遍历/手势仍留在 DeviceOwnerAutoPilot 的 Android 薄层。
 */
internal object AutoPilotPolicy {

    /**
     * 严格系统窗口白名单：AOSP / Google 权限控制器 + 已知厂商系统设置/安全中心/权限管理包。
     * 不再用 contains("settings"/"security"/"permission") 之类的模糊匹配 ——
     * 第三方包名只要包含这些词就会被误判为可信窗口。
     * 未知 ROM 不在此表时宁可不自动操作，由手动配对兜底。
     * 另在 DeviceOwnerAutoPilot 的 Android 层再核验该包确实是系统应用（FLAG_SYSTEM / UPDATED_SYSTEM_APP）。
     */
    private val TRUSTED_PACKAGES = setOf(
        // AOSP / Google
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        // 小米 / Redmi / POCO HyperOS
        "com.lbe.security.miui",
        "com.miui.securitycenter",
        "com.miui.securitycore",
        // OPPO / OnePlus / realme ColorOS / OxygenOS
        "com.oplus.securitypermission",
        "com.coloros.securitypermission",
        "com.oplus.safecenter",
        "com.coloros.safecenter",
        // vivo / iQOO OriginOS
        "com.vivo.permissionmanager",
        "com.iqoo.secure",
        // 三星 One UI
        "com.samsung.android.permissioncontroller",
        "com.samsung.android.settings",
        // 华为 / 荣耀 EMUI / HarmonyOS
        "com.huawei.systemmanager",
        "com.huawei.permissionmanagerui",
        // 魅族 Flyme
        "com.meizu.security",
        "com.meizu.safe",
        // 努比亚 / 红魔
        "com.nubia.securitycenter",
    )

    /** 只允许在明确白名单内的系统设置/安全中心/权限弹窗里做自动操作；其它 App 一律不动。 */
    fun isTrustedAutomationWindow(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        return pkg in TRUSTED_PACKAGES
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
