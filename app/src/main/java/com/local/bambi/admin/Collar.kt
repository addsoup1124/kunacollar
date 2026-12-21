package com.local.bambi.admin

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.RestrictionsManager
import android.os.Bundle
import com.local.bambi.player.ListenLedger

/**
 * 项圈「关闭阶梯」状态机。
 *
 * 规则（2026-12-20 用户定稿）：
 *   第 1 次摘下：不需要时长（唯一一次豁免）
 *   第 2 次摘下：累计收听 ≥ 20 小时
 *   第 3 次摘下：累计收听 ≥ 80 小时
 *   第 4 次摘下：不解除，直接改为「永久佩戴」，之后永远不能再摘
 *
 * 累计收听取自 [ListenLedger]（真实播放时间，跨课程、跨轮次）；
 * 关闭次数与永久标记存在本应用 SharedPreferences。
 *
 * 防「清除应用数据」洗白：设备所有者身份下，同一份状态还会通过
 * DevicePolicyManager.setApplicationRestrictions 写进系统（应用限制），
 * 它不随 pm clear 消失。读取时把本地和系统镜像取最严格的一份（次数取大、永久取或）。
 * 这层只是加固，失败时退化为只用本地 SharedPreferences，不影响主流程。
 */
object Collar {

    private const val PREFS = "bambi_collar"
    private const val KEY_CLOSES = "closes"
    private const val KEY_PERMANENT = "permanent"
    /** 测试重置时如果还不是设备所有者（系统镜像写不了），记下这个标记；等下次成为 owner 用本地 0 覆盖镜像 */
    private const val KEY_RESET_PENDING = "reset_pending"

    private const val RESTRICTION_CLOSES = "bambi_collar_closes"
    private const val RESTRICTION_PERMANENT = "bambi_collar_permanent"

    const val PERMANENT_CLOSE = 4
    private const val HOUR_MS = 60L * 60L * 1000L

    data class State(val closes: Int, val permanent: Boolean)

    sealed class Decision {
        /** 可以摘下；[requiredMs] 是本次需要的累计时长（第 1 次为 0）。 */
        data class Allowed(val closeNumber: Int, val requiredMs: Long, val totalMs: Long) : Decision()
        /** 累计收听还不够。 */
        data class NotEnough(val closeNumber: Int, val requiredMs: Long, val totalMs: Long) : Decision()
        /** 这次是第四次摘下：确认后转为永久佩戴（不解除）。 */
        data object BecomePermanent : Decision()
        /** 已经是永久佩戴。 */
        data object AlreadyPermanent : Decision()
    }

    /** 第 [closeNumber] 次摘下（从 1 开始）要求的累计收听毫秒数；第 5 次不走这里。 */
    fun requiredMsForClose(closeNumber: Int): Long = when (closeNumber) {
        1 -> 0L
        2 -> 20L * HOUR_MS
        3 -> 80L * HOUR_MS
        else -> Long.MAX_VALUE
    }

    /**
     * 读状态：本地 + 外部备份（MediaStore）+ 系统镜像（仅 owner）取最严格的一份。
     *
     * 三处都没有记录时按从未戴过项圈处理（closes=0）。不能因为安装时间早就推断
     * 第一次豁免已用过：老版本升级上来的用户本来就没有项圈记录。
     */
    fun state(ctx: Context): State {
        val app = ctx.applicationContext
        val owner = DeviceOwner.isOwner(app)
        val local = readLocalOrNull(app)
        val guardRaw = CollarGuard.read(app)
        val guard = guardRaw?.let { State(it.closes, it.permanent) }

        if (readResetPending(app)) {
            // 测试重置：本地/外部都已是 0；这次用本地值覆盖旧系统镜像（当时可能不是 owner）
            val base = local ?: guard ?: State(0, false)
            CollarGuard.write(app, base.closes, base.permanent)
            if (owner) {
                if (writeSystem(app, base)) setResetPending(app, false)
            }
            return base
        }

        val sys = if (owner) readSystem(app) else null
        val known = listOfNotNull(local, guard, sys)
        val merged = if (known.isEmpty()) {
            // 本地/外部/系统三处都没有记录时，只能按「从未戴过项圈」处理。
            // 不能因为应用安装时间较早（老用户升级、或安装后超过 1 小时才首次打开）
            // 就推断第一次豁免已用掉：7.1.80 曾这样做，导致从未摘过的用户首次摘下
            // 被显示成第二次，需要累计收听 20 小时。
            // 真正戴过项圈的用户，外部 guard 或系统镜像会保留次数。
            State(0, false)
        } else {
            normalize(known.maxOf { it.closes }, known.any { it.permanent })
        }

        if (local != merged) writeLocal(app, merged)
        if (guard != merged) CollarGuard.write(app, merged.closes, merged.permanent)
        if (owner && sys != merged) writeSystem(app, merged)
        return merged
    }

    /** 戴上项圈后把本地状态推一份进系统镜像（能顺手修复旧版本留下的差异）。 */
    fun sync(ctx: Context) {
        runCatching { state(ctx) }
    }

    fun decide(ctx: Context): Decision {
        val app = ctx.applicationContext
        val s = state(app)
        if (s.permanent || s.closes >= PERMANENT_CLOSE) return Decision.AlreadyPermanent
        val n = s.closes + 1
        if (n >= PERMANENT_CLOSE) return Decision.BecomePermanent
        val required = requiredMsForClose(n)
        val total = ListenLedger.totalMs()
        return if (total >= required) {
            Decision.Allowed(n, required, total)
        } else {
            Decision.NotEnough(n, required, total)
        }
    }

    /**
     * 记录一次成功摘下（必须在 DeviceOwner.release 之前调用：解除后就不再是设备所有者，
     * 系统镜像就写不进去了）。失败回滚见 [rollbackClose]。
     */
    fun recordClose(ctx: Context): State {
        val app = ctx.applicationContext
        val cur = state(app)
        val next = cur.copy(closes = (cur.closes + 1).coerceAtMost(PERMANENT_CLOSE))
        writeAll(app, next)
        return next
    }

    /** release 失败时撤销刚才的记账（避免白扣一次摘下次数）。 */
    fun rollbackClose(ctx: Context): State {
        val app = ctx.applicationContext
        val cur = state(app)
        val next = cur.copy(closes = (cur.closes - 1).coerceAtLeast(0))
        writeAll(app, next)
        return next
    }

    /** 第四次摘下：不解除，把项圈改为永久佩戴。 */
    fun becomePermanent(ctx: Context): State {
        val app = ctx.applicationContext
        val next = State(closes = PERMANENT_CLOSE, permanent = true)
        writeAll(app, next)
        return next
    }

    /** 测试解码头：把关闭次数 / 永久标记清回初始。只有测试包的测试面板 / unlock 文件后门会走到。 */
    fun resetForTest(ctx: Context): State {
        val app = ctx.applicationContext
        val next = State(0, false)
        writeLocal(app, next)
        CollarGuard.write(app, 0, false)
        if (DeviceOwner.isOwner(app)) {
            setResetPending(app, !writeSystem(app, next))
        } else {
            // 现在写不了系统镜像：先记 pending，下次成为 owner 时 state() 会用本地 0 覆盖镜像
            setResetPending(app, true)
        }
        return next
    }

    // ---------------- 存储 ----------------

    /** null = 本地没有项圈记录（全新安装或数据被清过）。 */
    private fun readLocalOrNull(ctx: Context): State? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.contains(KEY_CLOSES) && !p.contains(KEY_PERMANENT)) return null
        return normalize(
            p.getInt(KEY_CLOSES, 0),
            p.getBoolean(KEY_PERMANENT, false),
        )
    }

    private fun writeLocal(ctx: Context, s: State) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_CLOSES, s.closes)
            .putBoolean(KEY_PERMANENT, s.permanent)
            .apply()
    }

    private fun readResetPending(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_RESET_PENDING, false)

    private fun setResetPending(ctx: Context, pending: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_RESET_PENDING, pending)
            .apply()
    }

    private fun normalize(closes: Int, permanent: Boolean): State {
        val c = closes.coerceIn(0, PERMANENT_CLOSE)
        return State(c, permanent || c >= PERMANENT_CLOSE)
    }

    private fun readSystem(ctx: Context): State? = runCatching {
        val rm = ctx.getSystemService(RestrictionsManager::class.java)
        val b = rm?.applicationRestrictions
        if (b == null ||
            (!b.containsKey(RESTRICTION_CLOSES) && !b.containsKey(RESTRICTION_PERMANENT))
        ) {
            null
        } else {
            normalize(
                b.getInt(RESTRICTION_CLOSES, 0),
                b.getBoolean(RESTRICTION_PERMANENT, false),
            )
        }
    }.getOrNull()

    private fun writeSystem(ctx: Context, s: State): Boolean = runCatching {
        if (!DeviceOwner.isOwner(ctx)) {
            false
        } else {
            val dpm = ctx.getSystemService(DevicePolicyManager::class.java)
            if (dpm == null) {
                false
            } else {
                val bundle = Bundle().apply {
                    putInt(RESTRICTION_CLOSES, s.closes)
                    putBoolean(RESTRICTION_PERMANENT, s.permanent)
                }
                dpm.setApplicationRestrictions(DeviceOwner.admin(ctx), ctx.packageName, bundle)
                true
            }
        }
    }.getOrElse {
        android.util.Log.w("Collar", "writeSystem failed: ${it.javaClass.simpleName}: ${it.message}")
        false
    }

    private fun writeAll(ctx: Context, s: State) {
        writeLocal(ctx, s)
        CollarGuard.write(ctx, s.closes, s.permanent)
        writeSystem(ctx, s)
    }
}
