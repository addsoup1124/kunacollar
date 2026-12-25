package com.local.bambi.admin

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.RestrictionsManager
import android.os.Bundle
import com.local.bambi.player.ListenLedger

/**
 * 项圈「关闭阶梯」状态机。
 *
 * 规则（2026-12-22 定稿）：
 *   第 1 次摘下：不需要时长（唯一一次豁免）
 *   第 2 次摘下：累计收听 ≥ 20 小时
 *   第 3 次摘下：累计收听 ≥ 80 小时
 *   第 3 次之后的下一次佩戴 = 永久佩戴：本次佩戴激活成功即进入 [Phase.Permanent]，
 *   不再有「第 4 次摘下」，也不再用次数或累计时长决定能否摘下。
 *
 * 状态模型：
 *   * [Phase.Counted] 只记已经成功完成的摘下次数（0..3）；
 *   * [Phase.Permanent] 是独立、单向终态。进入后 [decide] 只看 phase，不读次数和时长；
 *   * 旧版本里的 closes>=4 / permanent=true 只在读取时迁移成 [Phase.Permanent]，
 *     新逻辑不再把次数 4 当成永久态。
 *
 * 累计收听取自 [ListenLedger]（真实播放时间，跨课程、跨轮次）；
 * 关闭次数与永久标记存在本应用 SharedPreferences。
 *
 * 防「清除应用数据」洗白：设备所有者身份下，同一份状态还会通过
 * DevicePolicyManager.setApplicationRestrictions 写进系统（应用限制），
 * 它不随 pm clear 消失。读取时把本地（可信）和系统镜像（可信）取最严格的一份
 * （永久优先、次数取大）。下载目录的 CollarGuard 备份只作最后兜底：本地与系统
 * 都没有记录时才采用，且最高只恢复到 Counted(2)，不能单独触发 FinalWear/Permanent。
 * 这层只是加固，失败时退化为只用本地 SharedPreferences，不影响主流程。
 *
 * 第三次摘下有一个短暂的半状态：次数已经记到 3，但 owner 还没释放。此时不能因为
 * 「Counted(3) + 正在佩戴」就误判成最后一次佩戴、直接变永久。因此 [recordClose] 会先在
 * 本地写 close_pending 目标次数，再写次数并释放 owner；[finishClose]（或进程重启后的
 * [state]）按系统里 owner 是否真的还在来确认这次摘下或回滚次数。
 */
object Collar {

    private const val PREFS = "bambi_collar"
    private const val KEY_CLOSES = "closes"
    private const val KEY_PERMANENT = "permanent"
    /** 测试重置时如果还不是设备所有者（系统镜像写不了），记下这个标记；等下次成为 owner 用本地 0 覆盖镜像 */
    private const val KEY_RESET_PENDING = "reset_pending"
    /** >0 表示一次摘下正在提交：值是成功后应该达到的累计摘下次数；0/缺失 = 无进行中的摘下。 */
    private const val KEY_CLOSE_PENDING = "close_pending"

    private const val RESTRICTION_CLOSES = "bambi_collar_closes"
    private const val RESTRICTION_PERMANENT = "bambi_collar_permanent"

    /** 前三次是真正可执行的摘下；之后的下一轮佩戴直接进入永久态。 */
    const val FINAL_REMOVAL = 3
    /** 旧版用 closes=4（或更大）表示永久；只用于读取/迁移旧记录。 */
    private const val LEGACY_PERMANENT_CLOSE = 4
    private const val HOUR_MS = 60L * 60L * 1000L

    /** 仅在本进程的「记次数 → 释放 owner」事务期间为 true；崩溃重启后自然回到 false。 */
    @Volatile
    private var closing = false

    sealed interface Phase {
        /** 还没有永久，只记已成功完成的摘下次数 0..3。 */
        data class Counted(val removals: Int) : Phase
        /** 单向终态：最后一次佩戴已成功；之后不再看次数/时长。 */
        data object Permanent : Phase
    }

    /**
     * 兼容旧调用点的读取视图：永久态下 [closes] 固定为 [FINAL_REMOVAL]，
     * 新逻辑判断终态请直接用 [phase] / [permanent]，不要从 closes 推导永久。
     */
    data class State(val phase: Phase) {
        val closes: Int
            get() = when (val p = phase) {
                is Phase.Counted -> p.removals
                Phase.Permanent -> FINAL_REMOVAL
            }

        val permanent: Boolean
            get() = phase is Phase.Permanent

        /** 已经完成三次摘下，但还没进入永久态：下一次佩戴成功就是永久佩戴。 */
        val isFinalWear: Boolean
            get() = phase is Phase.Counted && phase.removals == FINAL_REMOVAL
    }

    /** [finishClose] 的结果：把事务收尾后的状态和系统里是否真的已经释放 owner 一起返回。 */
    data class CloseResult(val state: State, val released: Boolean)

    sealed class Decision {
        /** 可以摘下；[requiredMs] 是本次需要的累计时长（第 1 次为 0）。 */
        data class Allowed(val closeNumber: Int, val requiredMs: Long, val totalMs: Long) : Decision()
        /** 累计收听还不够。 */
        data class NotEnough(val closeNumber: Int, val requiredMs: Long, val totalMs: Long) : Decision()
        /** 已经完成三次摘下，但还没进入永久态：下一次佩戴成功就是永久佩戴，目前不能再摘下。 */
        data object FinalWear : Decision()
        /** 已经是永久佩戴。 */
        data object AlreadyPermanent : Decision()
    }

    /** 第 [closeNumber] 次摘下（只支持 1..3）要求的累计收听毫秒数；之后的佩戴直接永久。 */
    fun requiredMsForClose(closeNumber: Int): Long = when (closeNumber) {
        1 -> 0L
        2 -> 20L * HOUR_MS
        3 -> 80L * HOUR_MS
        else -> Long.MAX_VALUE
    }

    /**
     * 读状态：本地 + 系统镜像（仅 owner）是可信来源；MediaStore 外部备份只在两者都缺失时兜底，
     * 且永远不能凭它进入 FinalWear / Permanent（详情见 [mergeSources]）。
     *
     * 三处都没有记录时按从未戴过项圈处理（closes=0）。不能因为安装时间早就推断
     * 第一次豁免已用过：老版本升级上来的用户本来就没有项圈记录。
     */
    fun state(ctx: Context): State {
        val app = ctx.applicationContext
        val owner = DeviceOwner.isOwner(app)
        val local = readLocalOrNull(app)
        val guardRaw = CollarGuard.read(app)
        val guard = guardRaw?.let { decode(it.closes, it.permanent) }

        if (readResetPending(app)) {
            // 测试重置：本地/外部都已是 0；这次用本地值覆盖旧系统镜像（当时可能不是 owner）
            val base = mergeSources(local, guard, null)
            CollarGuard.write(app, base.closes, base.permanent)
            if (owner) {
                if (writeSystem(app, base)) setResetPending(app, false)
            }
            return base
        }

        val sys = if (owner) readSystem(app) else null
        var merged = mergeSources(local, guard, sys)

        if (!closing) {
            // 先处理「第三次摘下已记账、但 owner 还在/已经不在」的半状态，
            // 再判断是否处于最后一次佩戴成功后的终态。
            merged = reconcilePendingClose(app, merged)
            if (merged.isFinalWear && DeviceOwner.isWearing(app)) {
                merged = State(Phase.Permanent)
            }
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
        if (s.permanent) return Decision.AlreadyPermanent
        val removals = (s.phase as Phase.Counted).removals
        val n = removals + 1
        // Counted(3) 且未佩戴时还没有可执行的摘下；下一次佩戴成功会直接进入 Permanent。
        if (n > FINAL_REMOVAL) return Decision.FinalWear
        val required = requiredMsForClose(n)
        val total = ListenLedger.totalMs()
        return if (total >= required) {
            Decision.Allowed(n, required, total)
        } else {
            Decision.NotEnough(n, required, total)
        }
    }

    /**
     * 开始记一次成功摘下：必须仍在 owner 身份下调用（释放后系统镜像就写不进去了）。
     *
     * 先持久化 close_pending，再把次数写到目标值；返回 true 才表示可以继续调用
     * [DeviceOwner.release]。释放后用 [finishClose] 按系统实际 owner 状态收尾；
     * 如果释放失败/进程中途被杀，未收尾的 close_pending 会在下次 [state] 时回滚。
     */
    fun recordClose(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val cur = state(app)
        val phase = cur.phase as? Phase.Counted ?: return false
        if (phase.removals >= FINAL_REMOVAL) return false
        val target = phase.removals + 1
        closing = true
        try {
            val marked = prefs(app).edit().putInt(KEY_CLOSE_PENDING, target).commit()
            if (!marked) error("close_pending write failed")
            writeAll(app, State(Phase.Counted(target)))
            return true
        } catch (t: Throwable) {
            prefs(app).edit().remove(KEY_CLOSE_PENDING).commit()
            closing = false
            throw t
        }
    }

    /**
     * 摘下事务收尾：清掉进程内的 closing 标记，让 [state] 根据系统里 owner 是否
     * 真的已经消失，把 close_pending 确认成成功（次数保留）或回滚（次数减回）。
     *
     * 不管 [DeviceOwner.release] 的返回值是什么都以系统实际状态为准；[CloseResult.released]
     * 也是按这个口径给出的，界面用它决定提示成功还是失败。
     */
    fun finishClose(ctx: Context): CloseResult {
        val app = ctx.applicationContext
        val released = !DeviceOwner.isOwner(app)
        closing = false
        return CloseResult(state(app), released)
    }

    /** 测试解码头：把关闭次数 / 永久标记清回初始。只有测试包的测试面板 / unlock 文件后门会走到。 */
    fun resetForTest(ctx: Context): State {
        val app = ctx.applicationContext
        closing = false
        prefs(app).edit().remove(KEY_CLOSE_PENDING).commit()
        val next = State(Phase.Counted(0))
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

    /** 诊断用：当前有没有未完成的摘下事务。 */
    fun pendingCloseForDiag(ctx: Context): String {
        val target = prefs(ctx.applicationContext).getInt(KEY_CLOSE_PENDING, 0)
        return when {
            target <= 0 -> "none"
            closing -> "close->$target(closing)"
            else -> "close->$target"
        }
    }

    // ---------------- 持久化合并 ----------------

    /**
     * 把旧/新镜像解码成状态：
     *   * permanent=true 或 closes>=4 → Permanent（旧数据迁移）；
     *   * 其余 0..3 → Counted(closes)。
     */
    private fun decode(closes: Int, permanent: Boolean): State {
        if (permanent || closes >= LEGACY_PERMANENT_CLOSE) return State(Phase.Permanent)
        return State(Phase.Counted(closes.coerceIn(0, FINAL_REMOVAL)))
    }

    /** 两个镜像中取更严格的一个：永久优先；都不是永久时取次数大的。 */
    private fun stronger(a: State, b: State): State {
        if (a.permanent) return a
        if (b.permanent) return b
        return if (a.closes >= b.closes) a else b
    }

    /**
     * 合并可信来源（本地 [local] / 系统限制 [sys]）与公共下载目录备份 [guard]。
     *
     * Guard 文件在公共 Download，任何能写它的人都能伪造（校验码盐是公开的）。
     *  1. 只要有任何可信来源（本地或系统镜像），就完全忽略 Guard，只取可信来源中更严格的一份；
     *  2. 可信来源全缺时，Guard 只能兜底恢复到 [Phase.Counted]，且次数上限是 [FINAL_REMOVAL] - 1（2）；
     *     它永远不能在读路径单独产生 FinalWear(3) 或 Permanent，也不会经「Counted(3)+正在佩戴」间接升级。
     *
     * Android 14+ 的 pm clear 可能把 MediaStore 条目的 OWNER_PACKAGE_NAME 清成 NULL，Guard 不是可靠的
     * 防清除机制；可信状态仍是本地 + DevicePolicyManager 应用限制。
     */
    internal fun mergeSources(local: State?, guard: State?, sys: State?): State {
        val trusted = listOfNotNull(local, sys).reduceOrNull { a, b -> stronger(a, b) }
        if (trusted != null) return trusted
        if (guard == null) return State(Phase.Counted(0))
        return State(Phase.Counted(guard.closes.coerceIn(0, FINAL_REMOVAL - 1)))
    }

    /**
     * 收尾未完成的摘下事务（只在没有正在进行的 close 事务时调用）：
     *   * owner 还在：释放没成功，把次数回滚到 target-1；
     *   * owner 已消失：释放成功，把次数确认到至少 target；
     *   * 永久态不受影响，只清掉遗留标记。
     */
    private fun reconcilePendingClose(app: Context, merged: State): State {
        val target = prefs(app).getInt(KEY_CLOSE_PENDING, 0)
        if (target <= 0) return merged
        if (target !in 1..FINAL_REMOVAL) {
            prefs(app).edit().remove(KEY_CLOSE_PENDING).commit()
            return merged
        }
        if (merged.permanent) {
            prefs(app).edit().remove(KEY_CLOSE_PENDING).commit()
            return merged
        }
        val adjusted = adjustedPendingRemovals(merged.closes, target, DeviceOwner.isOwner(app))
        prefs(app).edit().remove(KEY_CLOSE_PENDING).commit()
        return State(Phase.Counted(adjusted))
    }

    /** 纯函数：未收尾的摘下事务应按系统 owner 是否还在，回滚或确认到哪个次数。 */
    private fun adjustedPendingRemovals(current: Int, target: Int, ownerStillPresent: Boolean): Int {
        if (target !in 1..FINAL_REMOVAL) return current.coerceIn(0, FINAL_REMOVAL)
        return if (ownerStillPresent) {
            minOf(current, target - 1).coerceIn(0, FINAL_REMOVAL)
        } else {
            maxOf(current, target).coerceIn(0, FINAL_REMOVAL)
        }
    }

    // ---------------- 存储 ----------------

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** null = 本地没有项圈记录（全新安装或数据被清过）。 */
    private fun readLocalOrNull(ctx: Context): State? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.contains(KEY_CLOSES) && !p.contains(KEY_PERMANENT)) return null
        return decode(p.getInt(KEY_CLOSES, 0), p.getBoolean(KEY_PERMANENT, false))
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

    private fun readSystem(ctx: Context): State? = runCatching {
        val rm = ctx.getSystemService(RestrictionsManager::class.java)
        val b = rm?.applicationRestrictions
        if (b == null ||
            (!b.containsKey(RESTRICTION_CLOSES) && !b.containsKey(RESTRICTION_PERMANENT))
        ) {
            null
        } else {
            decode(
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
