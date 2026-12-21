package com.local.bambi.immersive

import android.content.Context
import android.media.AudioManager
import android.os.Build

/**
 * 来电 / 通话状态判定。
 *
 * 用途：**离开判定的豁免** —— 支配档里“人离开 bambi 就作废”，但来电是系统强制的，
 * 玩家没有选择余地，所以通话期间不算离开。
 *
 * 只认**蜂窝通话**：
 *   * `MODE_IN_CALL`：正在通话
 *   * `MODE_RINGTONE`：来电响铃中
 *
 * **不认** `MODE_IN_COMMUNICATION`：微信/QQ 语音属于 VoIP，用户口径是“微信也算离开”。
 *
 * `AudioManager.mode` 不需要任何权限，也不需要无障碍/用量访问，所以这条路永远可用。
 */
object PhoneCall {

    fun inCall(ctx: Context): Boolean {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return false
        return am.mode == AudioManager.MODE_IN_CALL ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && am.mode == AudioManager.MODE_RINGTONE)
    }
}
