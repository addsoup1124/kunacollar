package com.local.bambi.immersive

/** 铃声恢复的读回核验结果（纯逻辑，JVM 可测）。 */
internal enum class SoundRestoreState {
    /** 读回值严格等于保存的原铃声目标。 */
    RESTORED,
    /** 原 URI 不可用，选择了系统备用铃声且读回值严格等于它。 */
    FALLBACK_RESTORED,
    /** 读取失败 / 写入未生效 / 读回不一致 / 仍指我们的片段：保留记录与媒体，下次再试。 */
    RESTORE_PENDING,
}

/**
 * 不允许把「不是我们的铃声」当成恢复完成：必须读回成功且等于预期目标（或已知备用目标）。
 */
internal object SoundRestorePolicy {

    fun sameUri(readBack: String?, target: String?): Boolean {
        if (readBack.isNullOrEmpty() || target.isNullOrEmpty()) return false
        return readBack.trim() == target.trim()
    }

    fun classify(
        readBack: String?,
        target: String,
        fallbackTarget: String?,
        isOurSound: Boolean,
    ): SoundRestoreState = when {
        isOurSound -> SoundRestoreState.RESTORE_PENDING
        sameUri(readBack, target) -> SoundRestoreState.RESTORED
        fallbackTarget != null && sameUri(readBack, fallbackTarget) -> SoundRestoreState.FALLBACK_RESTORED
        else -> SoundRestoreState.RESTORE_PENDING
    }
}
