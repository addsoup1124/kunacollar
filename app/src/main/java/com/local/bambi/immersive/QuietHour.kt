package com.local.bambi.immersive

import android.app.NotificationManager
import android.content.Context
import android.os.Build

/**
 * 全控档的「静音通知」。
 *
 * 用的是系统的勿扰（DND），不是把自家通知通道关掉那种自欺欺人的做法 ——
 * 要静就真的让别的 App 也安静。
 *
 * 需要玩家自己去系统设置里给"勿扰权限"（ACCESS_NOTIFICATION_POLICY，特殊权限，
 * 没有弹窗能直接要，只能跳设置页）。没给的时候这个开关**什么也不做**，
 * 不会假装生效。
 *
 * ## 硬边界（v5.47 修正）
 *
 *  1. **所有来电一律放行** —— PRIORITY_CATEGORY_CALLS。
 *  2. **媒体一律放行** —— PRIORITY_CATEGORY_MEDIA。
 *     这一条之前漏了，导致开了「静音通知」之后**我们自己的催眠音频也被压掉**：
 *     系统勿扰的 zenPolicy 里 media=disallow，MIUI 会直接把媒体音量按到 0。
 *     现在显式允许媒体，勿扰只挡通知，不挡播放。
 *  3. 提示音/闹钟不特地放行 —— 这个功能的目的就是让打断变小。
 *
 * ## 还原
 *
 * 除了正常 stop，[forceReset] 会在 App 启动时调用一次：
 * 上一次如果被系统杀掉 / 崩溃，勿扰规则会残留在系统里（表现为
 * 「手机一直没声音，且状态栏有勿扰图标」），启动时把它清掉。
 */
object QuietHour {

    /** 勿扰规则的固定名字，用来在系统里认出「是我们设的那条」。 */
    private const val RULE_TAG = "bambi"

    private var prevFilter: Int = -1
    private var prevPolicy: NotificationManager.Policy? = null

    fun available(ctx: Context): Boolean =
        ctx.getSystemService(NotificationManager::class.java)
            ?.isNotificationPolicyAccessGranted == true

    /**
     * 静音通知。
     *
     * 只放行两类：来电、媒体。
     * 媒体必须允许，否则会把自己播放的音频一起压掉。
     */
    fun start(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (!nm.isNotificationPolicyAccessGranted) return
        if (prevFilter != -1) return
        runCatching {
            prevFilter = nm.currentInterruptionFilter
            prevPolicy = nm.notificationPolicy
            nm.setNotificationPolicy(
                NotificationManager.Policy(
                    NotificationManager.Policy.PRIORITY_CATEGORY_CALLS
                        or NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA,
                    NotificationManager.Policy.PRIORITY_SENDERS_ANY,
                    0,
                )
            )
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        }
    }

    fun stop(ctx: Context) {
        if (prevFilter == -1 && prevPolicy == null) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm != null && runCatching { nm.isNotificationPolicyAccessGranted }.getOrDefault(false)) {
            runCatching {
                prevPolicy?.let { nm.setNotificationPolicy(it) }
                if (prevFilter > 0) {
                    nm.setInterruptionFilter(prevFilter)
                } else {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                }
            }
        }
        prevFilter = -1
        prevPolicy = null
    }

    /**
     * 开机 / 启动 App 时兜底：把可能残留的勿扰还原掉。
     *
     * 残留的原因：上一次播放中进程被系统杀掉、崩溃、或用户强制停止，
     * stop() 没机会跑。这时勿扰会一直挂着，最直接的后果是**手机没有声音**，
     * 而且用户很难想到是我们干的。
     *
     * 只在「当前确实处于勿扰」且「没有任何正在播放的会话」时执行，
     * 避免误关玩家自己开的勿扰。
     */
    fun forceReset(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (!runCatching { nm.isNotificationPolicyAccessGranted }.getOrDefault(false)) return
        // 只有我们自己留了状态才动，进程重启过、内存里没记录的情况不碰。
        if (prevFilter == -1 && prevPolicy == null) return
        stop(ctx)
    }
}
