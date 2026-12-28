package com.local.bambi.lock

/**
 * 本机锁打卡模型的纯策略部分（不依赖 Android，可直接单测）。
 *
 * 模型输出 p = "正确戴着锁"的概率：
 *   p >= PASS_THRESHOLD     → 通过
 *   p >= RETRY_THRESHOLD    → 拿不准，让用户重拍（不放行）
 *   否则                     → 没通过
 *
 * 阈值来自 5 折按拍摄场次分组的 OOF 结果，宁可多拍一张也不误通过。
 */
enum class LocalLockDecision { WORN, UNCERTAIN, NOT_WORN }

object LocalLockPolicy {
    const val MODEL_ASSET = "lock_model.tflite"
    const val MODEL_VERSION = "lock-mnv3l-320-tta-int8dr-v1"
    const val INPUT_SIZE = 320

    /** 通过阈值：5 折按拍摄场次分组 OOF（Large @320 + 翻转 TTA）下，≥0.90 时 0/27 误通过、36/40 通过。 */
    const val PASS_THRESHOLD = 0.90f

    /** 低于它直接判"没看到戴锁"，中间区间让用户重拍。0.35 高于 OOF 反例最高分 0.329。 */
    const val RETRY_THRESHOLD = 0.35f

    fun decide(probability: Float): LocalLockDecision = when {
        probability >= PASS_THRESHOLD -> LocalLockDecision.WORN
        probability >= RETRY_THRESHOLD -> LocalLockDecision.UNCERTAIN
        else -> LocalLockDecision.NOT_WORN
    }
}
