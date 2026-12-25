package com.local.bambi.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.local.bambi.R
import com.local.bambi.ui.ReminderActivity

object ReminderNotifier {

    const val CHANNEL_REMINDER = "reminder"
    const val NOTIF_ID = 2001

    /**
     * 「修改系统设置」没给，导致制服的铃声还原不了。
     *
     * 这个权限系统不允许 App 自己给自己开，只能跳到授权页让用户点一下；
     * 点完回到 App，会自动重试还原（见 MainActivity.onStart / BambiApp 启动）。
     */
    fun showWriteSettingsNeeded(ctx: Context) {
        ensureChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val open = Intent(
            android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,
            android.net.Uri.parse("package:${ctx.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            ctx, 3005, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_LIMIT)
            .setSmallIcon(R.drawable.ic_stat_bambi)
            .setContentTitle(com.local.bambi.i18n.L.s(R.string.rn_sound_title))
            .setContentText(com.local.bambi.i18n.L.s(R.string.rn_sound_action))
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                com.local.bambi.i18n.L.s(R.string.rn_sound_body) +
                    com.local.bambi.i18n.L.s(R.string.rn_sound_body2) +
                    com.local.bambi.i18n.L.s(R.string.rn_sound_note)
            ))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(NOTIF_ID_WRITE_SETTINGS, n) }
    }
    /** 「限制应用」的提示走单独一条通道：安静、不震动、不响铃声。 */
    const val CHANNEL_LIMIT = "limit"
    const val NOTIF_ID_LIMIT = 2002
    const val NOTIF_ID_A11Y = 2003
    const val NOTIF_ID_WRITE_SETTINGS = 2004
    const val NOTIF_ID_PERMISSIONS = 2005

    /** 权限兜底提醒：只在需要保持的状态（佩戴/限制开启）由 PermissionWatchdog 调用；点击直达首个缺失项设置页。 */
    fun showPermissionsNeeded(ctx: Context, names: List<String>, targetIntent: android.content.Intent?) {
        if (names.isEmpty()) return
        ensureChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val fallback = android.content.Intent(ctx, com.local.bambi.ui.MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(
            ctx, 3005, targetIntent ?: fallback,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val list = names.joinToString(" / ")
        val body = com.local.bambi.i18n.L.s(R.string.rn_perm_body, list)
        val n = NotificationCompat.Builder(ctx, CHANNEL_LIMIT)
            .setSmallIcon(R.drawable.ic_stat_bambi)
            .setContentTitle(com.local.bambi.i18n.L.s(R.string.rn_perm_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(NOTIF_ID_PERMISSIONS, n) }
    }

    /**
     * 无障碍服务被关掉了，但「限制应用」还开着 —— 这时限制完全不生效。
     *
     * 服务为什么会掉：被系统安全扫描/省电策略关掉、或者在设置里被关。
     * 系统不允许 App 自己把无障碍服务重新打开（安全限制），所以只能提醒 + 点进 App。
     */
    fun showA11yOff(ctx: Context) {
        // 15 分钟一轮的看门狗也会调这里，别刷屏：6 小时内只提醒一次
        val sp = ctx.getSharedPreferences("notify", Context.MODE_PRIVATE)
        val nowMs = System.currentTimeMillis()
        if (nowMs - sp.getLong("a11yNotifiedAt", 0L) < 6 * 3600_000L) return
        sp.edit().putLong("a11yNotifiedAt", nowMs).apply()
        ensureChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val pi = PendingIntent.getActivity(
            ctx, 3003,
            com.local.bambi.immersive.BambiAccessibilityService.settingsIntent(ctx),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_LIMIT)
            .setSmallIcon(R.drawable.ic_stat_bambi)
            .setContentTitle(com.local.bambi.i18n.L.s(R.string.rn_a11y_title))
            .setContentText(com.local.bambi.i18n.L.s(R.string.rn_a11y_body))
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                com.local.bambi.i18n.L.s(R.string.rn_a11y_body2) +
                    com.local.bambi.i18n.L.s(R.string.rn_a11y_body3) +
                    com.local.bambi.i18n.L.s(R.string.rn_a11y_action)
            ))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(NOTIF_ID_A11Y, n) }
    }

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return

        nm.createNotificationChannel(
            NotificationChannel(
                "playback", com.local.bambi.i18n.L.s(R.string.rn_play_channel), NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = com.local.bambi.i18n.L.s(R.string.rn_play_channel_desc)
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
        )

        val ch = NotificationChannel(
            CHANNEL_REMINDER, com.local.bambi.i18n.L.s(R.string.rn_remind_channel), NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = com.local.bambi.i18n.L.s(R.string.rn_remind_channel_desc)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 250, 400, 250, 600)
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            // 需要用户授予「勿扰访问」才生效，设置页的体检面板会检查
            setBypassDnd(true)
        }
        nm.createNotificationChannel(ch)

        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_LIMIT, com.local.bambi.i18n.L.s(R.string.rn_block_channel), NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = com.local.bambi.i18n.L.s(R.string.rn_block_channel_desc)
                setShowBadge(true)
                enableVibration(false)
                setSound(null, null)
            }
        )
    }

    /**
     * 拦截页没能显示、已经把人退回桌面时，发一条普通通知。
     *
     * 为什么要有这条：退回桌面这个动作本身没法解释自己 ——
     * 玩家只会看到"点了 App 一下就回桌面"，分不清是谁干的、是不是出 bug 了。
     * 用一条通知把原因写清楚，并且点一下就能进到 bambi 里改权限。
     */
    fun showLimitFallback(ctx: Context, appName: String) {
        ensureChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val pi = PendingIntent.getActivity(
            ctx, 3002,
            Intent(ctx, com.local.bambi.ui.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_LIMIT)
            .setSmallIcon(R.drawable.ic_stat_bambi)
            .setContentTitle(com.local.bambi.i18n.L.s(R.string.rn_blocked_title, appName))
            .setContentText(com.local.bambi.i18n.L.s(R.string.rn_block_fallback))
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                com.local.bambi.i18n.L.s(R.string.rn_blocked_body, appName) +
                    com.local.bambi.i18n.L.s(R.string.rn_block_hint)
            ))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(NOTIF_ID_LIMIT, n) }
    }

    /**
     * 弹提醒。
     *
     * [planId] 必须带上：两套课程并存时，通知和落地页都得知道说的是哪一套，
     * 否则用户在通知到达之后切了课程，点进来就会打开错的那套。
     */
    fun show(ctx: Context, planId: String, planName: String, dayIndex: Int) {
        ensureChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return

        val full = PendingIntent.getActivity(
            ctx, 3001,
            Intent(ctx, ReminderActivity::class.java)
                .putExtra(ReminderActivity.EXTRA_DAY, dayIndex)
                .putExtra(ReminderActivity.EXTRA_PLAN, planId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val n = NotificationCompat.Builder(ctx, CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_stat_bambi)
            .setContentTitle(com.local.bambi.i18n.L.s(R.string.rn_remind_channel))
            .setContentText(com.local.bambi.i18n.L.s(R.string.rn_remind_text, planName, dayIndex))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(full)
            .setFullScreenIntent(full, true)
            .build()

        nm.notify(NOTIF_ID, n)
    }

    /**
     * 本轮已经全部走完时用的提醒。
     *
     * 以前这种情况还按「DAY 最后一天」推，等于每天催人去听已经听完的内容，
     * 文案也不对。这里改成一句"本轮已完成"，点进来是 App 首页（可以开新一轮或去自由模式）。
     */
    fun showRoundDone(ctx: Context, planName: String) {
        ensureChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val pi = PendingIntent.getActivity(
            ctx, 3011,
            Intent(ctx, com.local.bambi.ui.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_stat_bambi)
            .setContentTitle(com.local.bambi.i18n.L.s(R.string.rn_round_done))
            .setContentText(
                if (planName.isBlank()) com.local.bambi.i18n.L.s(R.string.rn_round_done_body)
                else com.local.bambi.i18n.L.s(R.string.rn_all_done_text, planName)
            )
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(NOTIF_ID, n) }
    }

    /** 铃声还原成功后，把"去授权"那条通知收掉。 */
    fun cancelWriteSettingsNeeded(ctx: Context) {
        runCatching {
            ctx.getSystemService(NotificationManager::class.java)
                ?.cancel(NOTIF_ID_WRITE_SETTINGS)
        }
    }

    fun cancel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
    }
}
