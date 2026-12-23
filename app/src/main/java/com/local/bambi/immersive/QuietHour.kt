package com.local.bambi.immersive

import android.app.NotificationManager
import android.content.Context
import android.os.Build

/**
 * 全控档的「静音通知」。
 *
 * 用系统勿扰（DND），不是把自家通知通道关掉那种自欺欺人的做法 ——
 * 要静就真的让别的 App 也安静。
 *
 * 需要玩家自己去系统设置里给"勿扰权限"（ACCESS_NOTIFICATION_POLICY，特殊权限，
 * 没有弹窗能直接要，只能跳设置页）。没给的时候这个开关**什么也不做**，
 * 不会假装生效。
 *
 * ## 策略（v7.2.x 修正）
 *
 * 1. **所有来电一律放行** — PRIORITY_CATEGORY_CALLS。
 * 2. **媒体一律放行** — PRIORITY_CATEGORY_MEDIA，否则自己的催眠音频也会被压掉。
 * 3. **系统闹钟一律放行** — PRIORITY_CATEGORY_ALARMS。只静音「通知」，不能把闹钟也静掉。
 *    代价：AudioAttributes.USAGE_ALARM 的其它声音（包括应用自己的提醒通知）也会被放行；
 *    提醒本来就是提醒，保留它比误杀起床闹钟更合适。
 *
 * ## 还原（含进程被杀）
 *
 * 除正常 stop，[forceReset] 会在 App 启动 / 开机时调用。
 * 起始时把「上一组勿扰状态」写入 SharedPreferences；如果 App 在播放中被系统杀掉，
 * 下次启动仍能恢复。只有当前 DND 仍是我们设置的 PRIORITY 且策略类别仍是我们设的
 * CALLS|MEDIA|ALARMS 时才动，用户自己改过勿扰就不碰。
 */
object QuietHour {

    /** 勿扰规则的固定名字，用来在系统里认出「是我们设的那条」。 */
    private const val RULE_TAG = "bambi"

    private const val PREFS = "quiet_hour"
    private const val K_ACTIVE = "active"
    private const val K_PREV_FILTER = "prev_filter"
    private const val K_PREV_CATEGORIES = "prev_categories"
    private const val K_PREV_CALL = "prev_call"
    private const val K_PREV_MSG = "prev_msg"
    private const val K_PREV_CONV = "prev_conv"
    private const val K_PREV_SUPPRESSED = "prev_suppressed"

    private val OUR_CATEGORIES =
        NotificationManager.Policy.PRIORITY_CATEGORY_CALLS or
            NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA or
            NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS

    private var prevFilter: Int = -1
    private var prevPolicy: NotificationManager.Policy? = null

    fun available(ctx: Context): Boolean =
        ctx.getSystemService(NotificationManager::class.java)
            ?.isNotificationPolicyAccessGranted == true

    /** 诊断用：是不是有「上次没回收干净」的标记。 */
    fun markerActive(ctx: Context): Boolean =
        prefs(ctx).getBoolean(K_ACTIVE, false)

    /**
     * 静音通知。
     *
     * 只放行：来电、媒体、闹钟。
     */
    fun start(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (!nm.isNotificationPolicyAccessGranted) return
        if (prevFilter != -1) return
        val ok = runCatching {
            val currentFilter = nm.currentInterruptionFilter
            val currentPolicy = nm.notificationPolicy
            prevFilter = currentFilter
            prevPolicy = currentPolicy
            saveState(ctx, currentFilter, currentPolicy)
            nm.setNotificationPolicy(
                NotificationManager.Policy(
                    OUR_CATEGORIES,
                    NotificationManager.Policy.PRIORITY_SENDERS_ANY,
                    0,
                )
            )
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        }.isSuccess
        if (!ok) {
            // 设到一半失败：尝试恢复并清标记，别留下半套勿扰。
            runCatching { stop(ctx) }
        }
    }

    fun stop(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val hadState = prevFilter != -1 || prevPolicy != null
        if (!hadState) {
            // 内存状态丢了但上次留下过持久化状态：只做安全恢复，见 forceReset。
            return
        }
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
        prefs(ctx).edit().remove(K_ACTIVE).apply()
    }

    /**
     * 开机 / 启动 App 时兜底：把可能残留的勿扰还原掉。
     *
     * 进程被杀后内存状态会归零，所以这里读 SharedPreferences 的上次状态；
     * 只有当前 DND 仍然是我们设置的 PRIORITY + 我们的策略类别时才还原，
     * 避免覆盖用户自己另外开的勿扰。
     */
    fun forceReset(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (!runCatching { nm.isNotificationPolicyAccessGranted }.getOrDefault(false)) return

        if (prevFilter != -1 || prevPolicy != null) {
            stop(ctx)
            return
        }
        val p = prefs(ctx)
        if (!p.getBoolean(K_ACTIVE, false)) return
        val curFilter = runCatching { nm.currentInterruptionFilter }.getOrDefault(NotificationManager.INTERRUPTION_FILTER_ALL)
        val curPolicy = runCatching { nm.notificationPolicy }.getOrNull()
        if (curFilter != NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
            curPolicy == null || curPolicy.priorityCategories != OUR_CATEGORIES
        ) {
            // 用户已经自己改过勿扰（或状态不是我们留下的），只清标记，不覆盖。
            p.edit().clear().apply()
            return
        }
        val prevF = p.getInt(K_PREV_FILTER, NotificationManager.INTERRUPTION_FILTER_ALL)
        val prevP = readPolicy(p)
        runCatching {
            prevP?.let { nm.setNotificationPolicy(it) }
            nm.setInterruptionFilter(if (prevF > 0) prevF else NotificationManager.INTERRUPTION_FILTER_ALL)
        }
        p.edit().clear().apply()
    }

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun saveState(ctx: Context, filter: Int, policy: NotificationManager.Policy) {
        prefs(ctx).edit()
            .putBoolean(K_ACTIVE, true)
            .putInt(K_PREV_FILTER, filter)
            .putInt(K_PREV_CATEGORIES, policy.priorityCategories)
            .putInt(K_PREV_CALL, policy.priorityCallSenders)
            .putInt(K_PREV_MSG, policy.priorityMessageSenders)
            .putInt(
                K_PREV_CONV,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) policy.priorityConversationSenders else 0,
            )
            .putInt(K_PREV_SUPPRESSED, policy.suppressedVisualEffects)
            .apply()
    }

    private fun readPolicy(p: android.content.SharedPreferences): NotificationManager.Policy? {
        if (!p.contains(K_PREV_CATEGORIES)) return null
        val categories = p.getInt(K_PREV_CATEGORIES, 0)
        val call = p.getInt(K_PREV_CALL, NotificationManager.Policy.PRIORITY_SENDERS_ANY)
        val msg = p.getInt(K_PREV_MSG, NotificationManager.Policy.PRIORITY_SENDERS_ANY)
        val conv = p.getInt(K_PREV_CONV, 0)
        val suppressed = p.getInt(K_PREV_SUPPRESSED, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            NotificationManager.Policy(categories, call, msg, conv, suppressed)
        } else {
            NotificationManager.Policy(categories, call, msg, suppressed)
        }
    }
}
