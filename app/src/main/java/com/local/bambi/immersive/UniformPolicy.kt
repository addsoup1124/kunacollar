package com.local.bambi.immersive

/** 手机制服本轮应执行的动作（纯函数决策，JVM 可测）。 */
internal enum class UniformAction {
    IDLE,
    /** 普通穿戴（受待还原/已释放标记约束）。 */
    APPLY,
    /**
     * 强制完整重穿：用户主动重开开关，或锁定期内遇到待还原/已释放等不完整状态时使用。
     * 跳过 pending/dayReleased 守卫、强制写入桌面+锁屏两面制服壁纸与身份层，成功后由调用方清旧待办。
     */
    REWEAR,
    REFRESH,
    RESTORE,
}

/**
 * 制服目标态决策：把「锁定期 / 开关 / 已穿着 / 待还原 / 今日已释放 / 跨天陈旧」
 * 的组合从各入口的 if/else 里抽出来，统一由 [UniformQueue] 使用并做单测覆盖。
 */
internal object UniformPolicy {

    /**
     * @param lockedTerm 锁定期进行中（期内强制穿着，待还原/已释放标记一律忽略）
     * @param holdUniform 当前档位 + 手机制服开关是否要求穿着
     * @param applied 是否记录为已穿着
     * @param restorePending 是否有未完成的待还原
     * @param dayReleased 当前队列日是否已听完并释放（已穿着时据此脱下；未穿着且开关开时据此不再自动穿）
     * @param stale 已穿着但壁纸不是今天的
     */
    fun target(
        lockedTerm: Boolean,
        holdUniform: Boolean,
        applied: Boolean,
        restorePending: Boolean,
        dayReleased: Boolean,
        stale: Boolean,
    ): UniformAction {
        if (lockedTerm) {
            // 锁定期内整期维持完整穿着；还原在锁定期内会被 Uniform.restore 拒绝，所以这里不做 RESTORE。
            // applied 只是应用自报状态：若还存在待还原/已释放（例如还原失败留下 applied=true + pending=true，
            // 或期内启动时磁盘残留旧标记），不能信任 applied 去 IDLE —— 必须强制完整重穿一次两面壁纸。
            return when {
                !holdUniform -> UniformAction.IDLE
                !applied -> UniformAction.REWEAR
                restorePending || dayReleased -> UniformAction.REWEAR
                stale -> UniformAction.REFRESH
                else -> UniformAction.IDLE
            }
        }
        if (restorePending) return UniformAction.RESTORE
        return when {
            !applied -> if (holdUniform && !dayReleased) UniformAction.APPLY else UniformAction.IDLE
            !holdUniform -> UniformAction.RESTORE
            dayReleased -> UniformAction.RESTORE
            stale -> UniformAction.REFRESH
            else -> UniformAction.IDLE
        }
    }

    /**
     * 还原成功后是否应立刻补穿当前队列日的制服：
     * 上次还原失败跨到新的一天/新一轮（旧释放键不再命中当前日键）时成立；
     * 同日听完的仍命中已释放，不会重穿；锁定期/开关关闭/仍有待还原时也不补穿。
     */
    fun shouldReapplyAfterRestore(
        lockedTerm: Boolean,
        holdUniform: Boolean,
        applied: Boolean,
        restorePending: Boolean,
        dayReleased: Boolean,
    ): Boolean = !lockedTerm && !restorePending && !applied && holdUniform && !dayReleased
}
