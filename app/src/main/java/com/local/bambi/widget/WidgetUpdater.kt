package com.local.bambi.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.local.bambi.BambiApp
import com.local.bambi.R
import com.local.bambi.admin.Collar
import com.local.bambi.admin.DeviceOwner
import com.local.bambi.immersive.LockTerm
import com.local.bambi.immersive.Uniform
import com.local.bambi.i18n.L
import com.local.bambi.player.ListenLedger
import com.local.bambi.player.PlayerEngine
import com.local.bambi.ui.MainActivity
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * 桌面小组件的内容构建与刷新。
 *
 * 两种尺寸：
 *  - [BambiWidgetSmall] 2x2：旧的图标 + 状态名 + 一行进度。
 *  - [BambiWidget]      4x3：学生证（docs/学生证小组件 的 v4 稿）。
 *
 * 4x3 的规则：
 *  - LV / XP：totalXp = floor(全局累计收听小时) + 终身完整完成轮次 * 10；
 *    升到 LV.N 需要 5*N*(N-1) XP；底栏只显示当前等级内进度。
 *  - 项圈徽章：permanent → 粉色+∞；owner 且 uninstall blocked → 粉色；否则灰色。
 *  - 空态（未导入课程）：隐藏 LV / XP 条 / 项圈。
 */
object WidgetUpdater {

    private const val REQ_OPEN = 1001
    private const val REQ_ACTION = 1002
    private const val CARD_PREFS = "bambi_widget_card"
    private const val KEY_CARD_ID = "id"

    /** 刷新所有尺寸的小组件。App 里状态变了就调这个。 */
    fun refresh(ctx: Context) {
        refreshSmall(ctx)
        refreshMedium(ctx)
    }

    // ---------------- 2x2 旧版状态组件（保持不变） ----------------

    fun refreshSmall(ctx: Context) {
        pushSmall(ctx)
    }

    private fun pushSmall(ctx: Context) {
        runCatching {
            val app = ctx.applicationContext
            val mgr = AppWidgetManager.getInstance(app)
            val ids = mgr.getAppWidgetIds(ComponentName(app, BambiWidgetSmall::class.java))
            if (ids.isEmpty()) return
            val data = smallSnapshot(app)
            ids.forEach { mgr.updateAppWidget(it, renderSmall(app, data)) }
        }
    }

    private data class SmallSnapshot(
        val iconRes: Int,
        val title: String,
        val sub: String,
        val progressPercent: Int,
        val progressLabel: String,
        val playing: Boolean,
    )

    private fun smallSnapshot(ctx: Context): SmallSnapshot {
        val app = ctx.applicationContext as? BambiApp

        val playing = runCatching { PlayerEngine.isPlayingNow() }.getOrDefault(false)
        val applied = runCatching { Uniform.isApplied(ctx) }.getOrDefault(false)
        val lockActive = runCatching { LockTerm.active }.getOrDefault(false)
        val todayDone = runCatching { app?.course?.todayCheckedIn() ?: false }.getOrDefault(false)

        val iconRes: Int
        val title: String
        when {
            applied && playing -> {
                iconRes = R.drawable.ic_widget_using
                title = L.s(R.string.app_name_uniform_using)
            }
            applied && lockActive && todayDone -> {
                iconRes = R.drawable.ic_widget_done
                title = L.s(R.string.app_name_uniform_done)
            }
            applied -> {
                iconRes = R.drawable.ic_widget_idle
                title = L.s(R.string.app_name_uniform_idle)
            }
            else -> {
                iconRes = R.drawable.ic_widget_idle
                title = L.s(R.string.app_name)
            }
        }

        val planName = runCatching { app?.duePlan()?.name }.getOrNull()
        val day = runCatching { app?.dueDay() }.getOrNull() ?: 0
        val sub = planName?.takeIf { it.isNotBlank() }
            ?: (if (applied) L.s(R.string.wu_uniform_on) else L.s(R.string.wu_uniform_off))

        var maxVal = 0
        var curVal = 0
        var label = ""
        if (lockActive) {
            val target = runCatching { LockTerm.targetDays }.getOrDefault(0)
            val counted = runCatching { LockTerm.countedDays }.getOrDefault(0)
            if (target > 0) {
                maxVal = target
                curVal = counted.coerceIn(0, target)
                label = L.s(R.string.wu_lock_term, curVal, target)
            }
        }
        if (maxVal == 0) {
            val st = runCatching { PlayerEngine.state.value }.getOrNull()
            val size = st?.queue?.size ?: 0
            if (size > 0) {
                maxVal = size
                curVal = (st!!.index + if (st.playing) 1 else 0).coerceIn(0, size)
                label = if (day > 0) L.s(R.string.wu_day, day, curVal, size) else L.s(R.string.wu_today, curVal, size)
            }
        }
        val percent = if (maxVal > 0) (curVal * 100) / max(1, maxVal) else 0

        return SmallSnapshot(iconRes, title, sub, percent, label, playing)
    }

    private fun renderSmall(ctx: Context, s: SmallSnapshot): RemoteViews {
        val rv = RemoteViews(ctx.packageName, R.layout.widget_bambi_small)
        rv.setImageViewResource(R.id.w_icon, s.iconRes)
        rv.setTextViewText(R.id.w_title, s.title)
        rv.setTextViewText(
            R.id.w_progress_text,
            if (s.progressLabel.isNotEmpty()) s.progressLabel else s.sub
        )
        rv.setOnClickPendingIntent(R.id.w_root, openTodayPendingIntent(ctx))
        return rv
    }

    // ---------------- 4x3 学生证组件 ----------------

    private enum class CampusState { EMPTY, IDLE, PLAYING, DONE }

    private enum class CollarState { NONE, WORN, PERM }

    private data class CampusData(
        val state: CampusState,
        val name: String,
        val role: String,
        val statusText: String,
        val metaText: String,
        val level: Int,
        val xpInLevel: Int,
        val xpNeeded: Int,
        val xpPercent: Int,
        val microText: String,
        val collar: CollarState,
        val hasQueue: Boolean,
    )

    fun refreshMedium(ctx: Context) {
        runCatching {
            val app = ctx.applicationContext
            val mgr = AppWidgetManager.getInstance(app)
            val ids = mgr.getAppWidgetIds(ComponentName(app, BambiWidget::class.java))
            if (ids.isEmpty()) return
            val data = campusSnapshot(app)
            val rv = renderCampus(app, data)
            ids.forEach { mgr.updateAppWidget(it, rv) }
        }
    }

    /** 升到 LV.N 所需累计 XP：5*N*(N-1)。 */
    private fun xpThreshold(level: Int): Long = 5L * level * (level - 1)

    private fun campusSnapshot(ctx: Context): CampusData {
        val app = ctx.applicationContext as? BambiApp
        val plan = runCatching { app?.duePlan() }.getOrNull()
        val hasPlan = plan != null && plan.id.isNotBlank() && plan.availableDays.isNotEmpty()

        val playing = runCatching { PlayerEngine.isPlayingNow() }.getOrDefault(false)
        val dueCourse = if (hasPlan && plan != null) {
            runCatching { app?.course(plan.id) }.getOrNull()
        } else null
        val todayDone = dueCourse?.let {
            runCatching { it.todayCheckedIn() }.getOrDefault(false)
        } ?: false
        val state = when {
            playing -> CampusState.PLAYING
            !hasPlan -> CampusState.EMPTY
            todayDone -> CampusState.DONE
            else -> CampusState.IDLE
        }

        val dueDay = if (hasPlan) (runCatching { app?.dueDay() }.getOrNull() ?: 0) else 0
        val st = runCatching { PlayerEngine.state.value }.getOrNull()
        val sameDayQueue = state != CampusState.EMPTY && st != null &&
            st.queue.isNotEmpty() && st.dayIndex == dueDay && dueDay > 0
        val planDayTracks = if (hasPlan && dueDay > 0) {
            plan?.days?.firstOrNull { it.dayIndex == dueDay }?.trackCount ?: 0
        } else 0
        val todayTotal = when {
            !hasPlan -> 0
            sameDayQueue -> st!!.queue.size
            else -> planDayTracks
        }
        val todayCur = when {
            !hasPlan -> 0
            state == CampusState.DONE -> todayTotal
            sameDayQueue -> (st!!.index + if (st.playing) 1 else 0).coerceIn(0, todayTotal)
            else -> 0
        }
        val streak = dueCourse?.let { runCatching { it.streak() }.getOrDefault(0) } ?: 0

        // ---- XP ----
        val totalHours = (ListenLedger.totalMs() / 3_600_000L).coerceAtLeast(0L).toInt()
        val completedRounds = ListenLedger.completedRounds().coerceAtLeast(0)
        val totalXp = totalHours + completedRounds * 10
        var level = 1
        while (totalXp >= xpThreshold(level + 1)) level++
        val floorXp = xpThreshold(level)
        val nextXp = xpThreshold(level + 1)
        val xpNeeded = (nextXp - floorXp).coerceAtLeast(1L)
        val xpInLevel = (totalXp - floorXp).coerceIn(0L, xpNeeded)
        val xpPercent = ((xpInLevel * 100L) / xpNeeded).toInt().coerceIn(0, 100)

        // ---- 项圈 ----
        val collar = if (!hasPlan) CollarState.NONE else runCatching {
            val cs = Collar.state(ctx)
            if (cs.permanent) {
                CollarState.PERM
            } else if (DeviceOwner.isOwner(ctx) && DeviceOwner.isUninstallBlocked(ctx)) {
                CollarState.WORN
            } else {
                CollarState.NONE
            }
        }.getOrDefault(CollarState.NONE)

        // ---- 文案 ----
        val planName = plan?.name.orEmpty()
        val statusWord = when (state) {
            CampusState.EMPTY -> L.s(R.string.wu_status_empty)
            CampusState.PLAYING -> L.s(R.string.state_playing)
            CampusState.DONE -> L.s(R.string.wu_status_done)
            CampusState.IDLE -> L.s(R.string.wu_status_idle)
        }
        val statusText = when (state) {
            CampusState.EMPTY -> statusWord
            CampusState.DONE -> "✓ $statusWord · $planName"
            else -> "$statusWord · $planName"
        }

        val microParts = mutableListOf<String>()
        if (hasPlan) {
            if (todayTotal > 0) microParts.add(L.s(R.string.wu_today, todayCur, todayTotal))
            if (streak > 0) microParts.add(L.s(R.string.wu_streak_days, streak))
        }
        microParts.add("BAMBI PASS")

        val cardId = cardId(ctx)
        val since = runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            // 用四位数年份，避免 "12/26" 被误读成 12 月 26 日（其实是 2026 年 12 月）
            SimpleDateFormat("yyyy-MM", Locale.US).format(Date(pi.firstInstallTime))
        }.getOrDefault("--/--")

        val name = runCatching { ctx.getString(R.string.app_name) }.getOrDefault("bambi")
        // 称号按等级取；LV.7 起沿用表最后一项（不取模、不循环）
        val roles = runCatching { L.arr(R.array.widget_role_titles) }.getOrDefault(emptyArray())
        val role = if (roles.isEmpty()) "" else roles[(level - 1).coerceIn(0, roles.lastIndex)]
        val hasQueue = st?.queue?.isNotEmpty() == true

        return CampusData(
            state = state,
            name = name,
            role = role,
            statusText = statusText,
            metaText = "ID $cardId  /  SINCE $since",
            level = level,
            xpInLevel = xpInLevel.toInt(),
            xpNeeded = xpNeeded.toInt(),
            xpPercent = xpPercent,
            microText = microParts.joinToString(" · "),
            collar = collar,
            hasQueue = hasQueue,
        )
    }

    private fun cardId(ctx: Context): String {
        val sp = ctx.getSharedPreferences(CARD_PREFS, Context.MODE_PRIVATE)
        val existing = sp.getString(KEY_CARD_ID, null)
        if (existing != null && existing.length == 6) return existing
        val id = String.format(Locale.US, "%06d", SecureRandom().nextInt(1_000_000))
        sp.edit().putString(KEY_CARD_ID, id).apply()
        return id
    }

    private fun renderCampus(ctx: Context, d: CampusData): RemoteViews {
        val rv = RemoteViews(ctx.packageName, R.layout.widget_bambi)

        rv.setTextViewText(R.id.w_name, d.name)
        rv.setTextViewText(R.id.w_xp_role, d.role)
        rv.setTextViewText(R.id.w_status, d.statusText)
        rv.setTextViewText(R.id.w_meta, d.metaText)
        rv.setTextViewText(R.id.w_micro, d.microText)

        val isDone = d.state == CampusState.DONE
        val isEmpty = d.state == CampusState.EMPTY

        // 状态点 / 状态文字
        val dotColor = when (d.state) {
            CampusState.PLAYING -> R.color.widget_accent
            CampusState.DONE -> R.color.widget_campus_done
            else -> R.color.widget_campus_dot_idle
        }
        rv.setInt(R.id.w_dot, "setColorFilter", ContextCompat.getColor(ctx, dotColor))
        val statusColor = when (d.state) {
            CampusState.PLAYING -> R.color.widget_campus_status_playing
            CampusState.DONE -> R.color.widget_campus_status_done
            else -> R.color.widget_campus_status_idle
        }
        rv.setTextColor(R.id.w_status, ContextCompat.getColor(ctx, statusColor))

        // 项圈三态徽章 / 空态隐藏
        val collarIcon = when (d.collar) {
            CollarState.NONE -> R.drawable.ic_widget_campus_collar_none
            CollarState.WORN -> R.drawable.ic_widget_campus_collar_worn
            CollarState.PERM -> R.drawable.ic_widget_campus_collar_perm
        }
        rv.setImageViewResource(R.id.w_collar, collarIcon)
        rv.setInt(
            R.id.w_collar_badge,
            "setBackgroundResource",
            if (d.collar == CollarState.NONE) R.drawable.widget_campus_collar_bg_none else R.drawable.widget_campus_collar_bg
        )
        rv.setViewVisibility(R.id.w_collar_badge, if (isEmpty) View.GONE else View.VISIBLE)

        // 经验条 / 空态隐藏
        if (isEmpty) {
            rv.setViewVisibility(R.id.w_xp_block, View.GONE)
        } else {
            rv.setViewVisibility(R.id.w_xp_block, View.VISIBLE)
            rv.setTextViewText(R.id.w_xp_lv, "LV.${d.level}")
            rv.setTextViewText(R.id.w_xp_val, "${d.xpInLevel} / ${d.xpNeeded} XP")
            val valColor = if (isDone) R.color.widget_campus_done else R.color.widget_campus_accent_ink
            rv.setTextColor(R.id.w_xp_val, ContextCompat.getColor(ctx, valColor))
            rv.setProgressBar(R.id.w_xp_bar, 100, d.xpPercent, false)
            rv.setProgressBar(R.id.w_xp_bar_done, 100, d.xpPercent, false)
            rv.setViewVisibility(R.id.w_xp_bar, if (isDone) View.GONE else View.VISIBLE)
            rv.setViewVisibility(R.id.w_xp_bar_done, if (isDone) View.VISIBLE else View.GONE)
        }

        // 主控键：播放/暂停只在“播放中”或“未开始但已有队列”时用；完成 / 空 / 无队列 → 打开 App 开始今日
        val actionIcon = when (d.state) {
            CampusState.PLAYING -> R.drawable.ic_pause
            CampusState.DONE -> R.drawable.ic_widget_campus_replay
            CampusState.EMPTY -> R.drawable.ic_widget_campus_plus
            CampusState.IDLE -> R.drawable.ic_play
        }
        val actionBg = when (d.state) {
            CampusState.PLAYING -> R.drawable.widget_campus_ctrl_playing
            CampusState.DONE -> R.drawable.widget_campus_ctrl_done
            CampusState.EMPTY -> R.drawable.widget_campus_ctrl_empty
            CampusState.IDLE -> R.drawable.widget_campus_ctrl_idle
        }
        val actionTint = when (d.state) {
            CampusState.PLAYING -> android.R.color.white
            CampusState.DONE -> R.color.widget_campus_done
            CampusState.EMPTY -> R.color.widget_campus_ctrl_empty_icon
            CampusState.IDLE -> R.color.widget_accent
        }
        rv.setImageViewResource(R.id.w_action, actionIcon)
        rv.setInt(R.id.w_action, "setBackgroundResource", actionBg)
        rv.setInt(R.id.w_action, "setColorFilter", ContextCompat.getColor(ctx, actionTint))
        rv.setContentDescription(R.id.w_action, L.s(R.string.widget_action))

        val openPi = openTodayPendingIntent(ctx)
        val togglePi = PendingIntent.getBroadcast(
            ctx,
            REQ_ACTION,
            Intent(ctx, BambiWidget::class.java).setAction(BambiWidget.ACTION_TOGGLE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val controlPi = if (d.state == CampusState.PLAYING || (d.state == CampusState.IDLE && d.hasQueue)) {
            togglePi
        } else {
            openPi
        }
        rv.setOnClickPendingIntent(R.id.w_action_hit, controlPi)
        rv.setOnClickPendingIntent(R.id.w_action, controlPi)
        rv.setOnClickPendingIntent(R.id.w_root, openPi)

        return rv
    }

    private fun openTodayPendingIntent(ctx: Context): PendingIntent {
        return PendingIntent.getActivity(
            ctx,
            REQ_OPEN,
            Intent(ctx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(MainActivity.EXTRA_START_TODAY, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
