package com.local.bambi.perm

/**
 * 权限兜底策略（纯 JVM，可单测）。
 *
 * 原则：能尝试保留的保留，不能自动恢复的明确提示/引导，不静默失败、不循环骚扰。
 * 目前只有无障碍有已验证的自动恢复闭环（WRITE_SECURE_SETTINGS + AccessibilityWatchdog）；
 * 其它特殊权限/运行时权限先只做条件门控下的通知 + 一键跳系统页，不在未真机验证前接入 DPM 自动补授。
 */
object PermissionHealPolicy {

    enum class HealKind { AUTO_ACCESSIBILITY, MANUAL_SETTINGS, UNSUPPORTED }

    /** 通知冷却：同一组缺失权限 12 小时内不重复提醒；新出现的缺失可立即提醒一次。 */
    const val NOTIFY_COOLDOWN_MS = 12L * 60L * 60L * 1000L

    fun healKind(refusedKey: String?): HealKind = when (refusedKey) {
        "a11y" -> HealKind.AUTO_ACCESSIBILITY
        "camera" -> HealKind.UNSUPPORTED
        else -> HealKind.MANUAL_SETTINGS
    }

    /** 只有项圈佩戴/锁定期，或「限制应用」处于开启状态时才检查并提醒（避免无关时骚扰）。 */
    fun shouldCheck(ownerOrTerm: Boolean, holdAppsOn: Boolean): Boolean = ownerOrTerm || holdAppsOn

    /**
     * 某项缺失权限是否适合发提醒：
     *  - 只处理提醒/接管类（remind/control），锁打卡相机不在佩戴态强制提醒；
     *  - 用户已明确拒绝过的项（PermissionAudit.refusedKey 标记 → intent/action 被收起）不再提醒；
     *  - 无障碍关掉但当前不在佩戴/限制状态时由 AccessibilityWatchdog 自己按条件通知，不在此重复。
     */
    fun isNotifiable(group: String, refused: Boolean, hasSettingsIntent: Boolean, ownerOrTerm: Boolean, holdAppsOn: Boolean): Boolean {
        if (refused || !hasSettingsIntent) return false
        if (group != "remind" && group != "control") return false
        return if (ownerOrTerm) true else holdAppsOn
    }

    /**
     * 是否需要弹权限缺失通知。
     * @param missingKeys 当前缺失且可提醒的稳定键集合
     * @param lastKeys 上次提醒时的键集合
     */
    fun shouldNotify(nowMs: Long, lastNotifiedAt: Long, missingKeys: Set<String>, lastKeys: Set<String>): Boolean {
        if (missingKeys.isEmpty()) return false
        if (lastNotifiedAt <= 0L) return true
        // 只有「新出现」的缺失项才允许在冷却内再提醒；缺失变少（用户已恢复几项）不重复轰炸。
        if ((missingKeys - lastKeys).isNotEmpty()) return true
        return nowMs - lastNotifiedAt >= NOTIFY_COOLDOWN_MS
    }
}
