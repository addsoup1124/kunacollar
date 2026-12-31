package com.local.bambi.immersive

import com.local.bambi.R

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.local.bambi.data.LocalDay
import com.local.bambi.net.SecurityGuards
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.security.SecureRandom

/**
 * 锁定期：把「全控」从"这一晚"变成"这一段刑期"。
 *
 * 规则（就这几条）：
 *
 *  1. 开始的时候选天数（1 / 3 / 7 / 直到走完本轮），生成一个 6 位码。
 *  2. 期间扣住的 App **一直不解**，不是只在播放期。
 *  3. **只有当天音频真的走完才推进一天**（挂在打卡点上，和进度同一条判定）。
 *     漏一天不推进 —— 期停在原地，时间照走，补上才继续。
 *  4. 走满天数 → 期内码亮出来 → 输入码解除（App 放回、壁纸还原）。
 *  5. 紧急停止：两步确认，期作废、记一次"逃跑"，课程进度不动。
 *
 * 为什么不按"到期时间"算：按时间算的话你不听也能熬到期，
 * 那就变成挂机；按"听完的天数"算，期才是真的。
 *
 * ## 每日放行（v5.48）
 *
 * 期内如果一直锁到底，「完成校验」就失去意义了（码亮出来，App 还是锁着）。
 * 所以加了这一层：
 *
 *  - 当天音频完整走完 → 生成**当日码**；输对了，从**播完那一刻**起放行 24 小时。
 *  - 是滚动的 24 小时，不按自然日截断：晚上 8 点放行，就到次日晚 8 点失效。
 *  - 24 小时后自动重新锁上。第二天没听完就拿不到新码，继续锁着。
 *  - 这层放行**不结束期**：active 不变，只是 Held 暂时不拦。
 *  - 走满整期才真正 end()，那时给的是**期末码**（终局解锁）。
 */
object LockTerm {

    private const val SP = "lockterm"
    private val secureRandom = SecureRandom()

    /** 输入"今日放行码"的结果（要从界面区分：输错 vs 码已过期）。 */
    enum class DailyReleaseResult { OK, WRONG, EXPIRED, NOT_READY, INACTIVE }

    var active by mutableStateOf(false)
        private set

    /** 已走的天数（只有完整听完一天才 +1）。 */
    var countedDays by mutableStateOf(0)
        private set

    /** 目标天数。UI **不显示**它 —— 不知道还剩几天，才叫刑期。byPlan 时不用。 */
    var targetDays by mutableStateOf(0)
        private set

    /** 目标是不是"完成本轮计划"（而不是固定天数）。 */
    var byPlan by mutableStateOf(false)
        private set

    /** 期末才亮的 6 位码。 */
    var code by mutableStateOf("")
        private set

    var codeReady by mutableStateOf(false)

    /** 逃跑（紧急停止）次数，开始下一期时给出来看。 */
    var escaped by mutableStateOf(0)
        private set

    private var startedDay: Long = -1L

    /** 上一次推进是哪天；同一天不重复推进。 */
    private var lastCountedDay: Long = -1L

    /**
     * 锁定期结束状态（active=false）与期末制服事件之间的持久衔接标记：
     * 与 active=false 写在同一个 lockterm prefs 编辑事务里（save）；UniformQueue 确认期末事件已落盘后才清除。
     * 若进程正好在“结束状态已保存、事件尚未追加”之间被杀，下次启动 load() 看到该标记会补写期末事件。
     */
    private var endEventPending = false

    // ---- 每日放行（v5.48）----

    /** 当日码：今天这一天的码，输对了就放行 24 小时。 */
    var dailyCode by mutableStateOf("")
        private set

    /** 当日码是否已经亮出来（今天真的听完了一天才亮）。 */
    var dailyCodeReady by mutableStateOf(false)
        private set

    /** 当日码是哪一天发的，用来判断"今天还能不能领"。 */
    private var dailyCodeDay: Long = -1L

    /** 放行截止的墙钟时刻（毫秒）。0 表示没在放行。 */
    private var freeUntil: Long = 0L

    /** 当日码是哪一刻发出来的。放行的 24 小时从这里开始算（不是从输码那刻）。 */
    private var codeIssuedAt: Long = 0L

    fun load(ctx: Context) {
        val p = sp(ctx)
        active = p.getBoolean("active", false)
        countedDays = p.getInt("counted", 0)
        targetDays = p.getInt("target", 0)
        byPlan = p.getBoolean("byPlan", false)
        code = p.getString("code", "") ?: ""
        codeReady = p.getBoolean("codeReady", false)
        escaped = p.getInt("escaped", 0)
        startedDay = p.getLong("startedDay", -1L)
        lastCountedDay = p.getLong("lastCountedDay", -1L)
        dailyCode = p.getString("dailyCode", "") ?: ""
        dailyCodeReady = p.getBoolean("dailyCodeReady", false)
        dailyCodeDay = p.getLong("dailyCodeDay", -1L)
        freeUntil = p.getLong("freeUntil", 0L)
        codeIssuedAt = p.getLong("codeIssuedAt", 0L)
        endEventPending = p.getBoolean("endEventPending", false)

        // 一次性迁移：老版本没有"开关"，时长是靠点胶囊直接开始的，
        // 可能被误触留下一个"已开 0 天"的空期。清掉它，用户没有任何损失。
        if (!p.getBoolean("migratedV3", false)) {
            p.edit().putBoolean("migratedV3", true).apply()
            if (active && countedDays == 0) {
                active = false
                codeReady = false
                code = ""
                targetDays = 0
                startedDay = -1L
                lastCountedDay = -1L
                save(ctx)
            }
        }

        // 锁定期结束的期末还原事件补写：结束状态已落盘但事件没来得及写入（进程被杀）→ 启动时补写，
        // 确认事件落盘后才清标记。事件队列是持久的，补写成功后即使再次被杀，启动也会继续重放。
        if (!active && endEventPending) {
            val ok = runCatching { UniformQueue.termEnded(ctx.applicationContext) }.getOrDefault(false)
            if (ok) {
                endEventPending = false
                sp(ctx).edit().putBoolean("endEventPending", false).commit()
            } else {
                runCatching { Uniform.log(ctx, "锁定期结束制服事件补写失败，保留标记待下次重试") }
            }
        }

        if (active) {
            // 老版本可能留下"期开着、课程却是自由模式"的僵尸期：
            // 自由模式下没有"今天该听哪天"，期既不能拦也不能记天，直接结束掉，
            // 别让它挂在那里占着一个"锁定期进行中"。
            if (!ImmersivePrefs.dominantAvailable(ctx)) {
                runCatching { end(ctx) }
                return
            }
            // 期内的前提是「限制应用 + 手机制服」都开着。
            // 老版本可能留下不一致的组合（期开着但开关是关的），进程重启时补齐一次，
            // 否则这一期就是空转：什么都不拦、制服也没穿。
            if (!ImmersivePrefs.holdApps) runCatching { ImmersivePrefs.setHoldApps(ctx, true) }
            // 只写开关；真正“穿”交给下面的 setMode / reconcile（它们在 IO 里只做一次）。
            if (!ImmersivePrefs.holdUniform) runCatching { ImmersivePrefs.setHoldUniformPref(ctx, true) }
            // 期内档位固定在「支配」。老版本/异常退出可能留下"期开着、档位却是沉浸"的组合，
            // 那时期就只拦 App、不判离开，等于半个空转 —— 启动时对齐一次。
            if (ImmersivePrefs.mode != ImmersivePrefs.Mode.FULL) {
                // setMode 内部会 reconcile：按开关穿制服、起静音。
                // 这里**不要**再手动穿一次，否则启动时壁纸要解码/写入两遍（6.58 修过的问题）。
                runCatching { ImmersivePrefs.setMode(ctx, ImmersivePrefs.Mode.FULL) }
            } else {
                // 正常重启（档位本来就是 FULL）：显式对账一次，和上面 setMode 那条路径只留一条
                runCatching { ImmersiveSession.reconcile(ctx) }
            }
            // 进程重启后继续扣着（期内不跨天解）
            runCatching { Held.holdForTerm(ctx) }
        }
        runCatching { LockTermAlarm.scheduleForState(ctx) }
    }

    /**
     * 开始一期。days >= 1；byPlan = true 时以"完成本轮计划"为结束条件。
     *
     * 锁定期入口只在「支配」档下出现（见 SettingsScreen 的接管页），所以这里不需要
     * 再切档 —— 但期内的两件事必须一起打开：「限制应用」和「手机制服」。
     * 期本来就是一整段刑期，只锁天数、不锁 App 也不穿制服，那一期就是空的。
     * 这两项期内不允许关（见 ImmersiveFullCard），期结束才放开。
     *
     * @return 空串表示正常开始；非空表示开始不了，内容是给界面看的原因
     */
    fun start(ctx: Context, days: Int, byPlan: Boolean = false): String {
        if (active) return ""
        // 兜底：程序里万一在别的档位调进来，期也没有意义。
        if (ImmersivePrefs.mode != ImmersivePrefs.Mode.FULL) return com.local.bambi.i18n.L.s(R.string.lt_dom_only)
        if (byPlan && remainingDaysInRound(ctx) <= 0) return com.local.bambi.i18n.L.s(R.string.lt_no_days)

        // 先开开关，再落期状态：后面 Uniform.apply 依赖开关已经打开。
        // 注意这里用 setHoldUniformPref：**只写开关**，别在这里顺便穿一次制服。
        // 原来用的是 setHoldUniform（自己会 apply 一次）+ 下面第 201 行又 apply 一次，
        // 壁纸解码/写入整套跑两遍还都在主线程，点一下按钮就是几秒卡顿。
        runCatching { ImmersivePrefs.setHoldApps(ctx, true) }
        if (ImmersivePrefs.heldPackages.isEmpty()) {
            runCatching { ImmersivePrefs.setHeldPackages(ctx, Held.suggested(ctx).toSet()) }
        }
        runCatching { ImmersivePrefs.setHoldUniformPref(ctx, true) }

        endEventPending = false
        applyState(
            LockTermMachine.begin(
                current = snapshot(),
                days = days,
                byPlan = byPlan,
                today = LocalDay.today(),
                endCode = SecurityGuards.nextSixDigitCode(secureRandom),
            )
        )
        save(ctx)

        runCatching { Held.holdForTerm(ctx) }
        runCatching { LockTermAlarm.cancel(ctx) }

        // 期状态（active / 天数 / 进度）上面已经同步落好了，界面可以立刻切到"进行中"；
        // 穿制服这一步很重（解码壁纸 + 写系统壁纸 + 铃声 + 桌面名），丢给统一串行队列：
        // 锁定期分支会清掉上一轮残留的待还原/已释放标记，并按开关维持或补穿制服。
        runCatching { UniformQueue.sync(ctx.applicationContext) }
        return ""
    }

    /** 当天音频完整走完时调用（BambiApp.onDayFinished 里）。 */
    fun onDayCompleted(ctx: Context) {
        val s = snapshot()
        if (!s.active || s.codeReady) return
        val today = LocalDay.today()
        if (s.lastCountedDay == today) return
        val remaining = if (s.byPlan) remainingDaysInRound(ctx) else 0
        val next = LockTermMachine.completeDay(
            s = s,
            today = today,
            now = System.currentTimeMillis(),
            requireCode = ImmersivePrefs.requireCode,
            remainingDaysInRound = remaining,
            newDailyCode = SecurityGuards.nextSixDigitCode(secureRandom),
        )
        applyState(next)
        save(ctx)
        runCatching { LockTermAlarm.scheduleForState(ctx) }
    }

    /**
     * 输入当日码 → 放行 24 小时。**不结束期**。
     *
     * 24 小时的起点是「播完那一刻」（codeIssuedAt），不是输码这一刻。
     * 否则拖到最后才输，窗口就被人为拉长了。
     *
     * 7.2.21：超过 24 小时的窗口后，正确的码也不能再放行（freeUntil 早已过去）。
     * 以前这里仍返回 true 并清掉码，界面显示"成功"但人还被锁着——现在返回 [DailyReleaseResult.EXPIRED]，
     * 码保持亮着，界面明确提示已过期、要重新完整听完当天。
     */
    fun tryDailyRelease(ctx: Context, input: String): DailyReleaseResult {
        val (result, next) = LockTermMachine.tryDailyRelease(snapshot(), input, System.currentTimeMillis())
        if (result == DailyReleaseResult.OK) {
            applyState(next)
            save(ctx)
            runCatching { LockTermAlarm.scheduleForState(ctx) }
        }
        return result
    }

    /** 每日放行窗口的截止时刻（纯函数）：从「播完/发码那一刻」起 24 小时。 */
    internal fun dailyWindowUntil(codeIssuedAt: Long): Long = codeIssuedAt + LockTermMachine.FREE_WINDOW_MS

    /** 在 now 这一刻，基于 codeIssuedAt 的每日放行窗口是否仍可用（纯函数）。 */
    internal fun dailyWindowUsable(now: Long, codeIssuedAt: Long): Boolean =
        now < dailyWindowUntil(codeIssuedAt)

    /** 现在是否处在「每日放行」窗口里。 */
    fun inFreeWindow(): Boolean =
        LockTermMachine.inFreeWindow(snapshot(), System.currentTimeMillis())

    /** 放行还剩多久（毫秒）。没在放行返回 0。 */
    fun freeRemainingMs(): Long =
        LockTermMachine.freeRemainingMs(snapshot(), System.currentTimeMillis())

    /** 期还没走完的时候，说明还差着。 */
    fun stalled(): Boolean =
        LockTermMachine.stalled(snapshot(), LocalDay.today())

    /** 输入码结束这一期。@return 码正确且结束状态已同步落盘。 */
    fun tryRelease(ctx: Context, input: String): Boolean {
        if (!active) return true
        val ok = LockTermMachine.tryRelease(snapshot(), input).first
        if (!ok) return false
        return end(ctx)
    }

    /**
     * 紧急停止：期作废，记一次逃跑。
     * @return 结束状态是否已同步落盘并生效；false 表示 commit 失败、内存已回滚，调用方必须中止后续归档/课程重置。
     */
    fun emergencyStop(ctx: Context): Boolean {
        if (!active) return true
        val rollback = snapshot()
        return end(ctx, LockTermMachine.emergencyStop(rollback), rollback)
    }

    private fun end(ctx: Context): Boolean {
        val rollback = snapshot()
        return end(ctx, LockTermMachine.ended(rollback), rollback)
    }

    /**
     * 结束并同步落盘：active=false 与 endEventPending=true 必须在同一次 commit 里真正写入磁盘，
     * 成功后才释放扣留、追加期末制服事件。commit 失败则回滚内存快照（与磁盘保持一致），返回 false、不追加事件。
     */
    private fun end(ctx: Context, nextState: LockTermState, rollback: LockTermState): Boolean {
        applyState(nextState)
        // 结束状态与“期末制服事件待写”标记在同一次 save（同一 prefs editor）里落盘，避免中间被杀丢失还原意图。
        endEventPending = true
        if (!save(ctx, synchronous = true)) {
            endEventPending = false
            applyState(rollback)
            runCatching { Uniform.log(ctx, "锁定期结束状态落盘失败：已回滚，未追加期末事件") }
            return false
        }
        runCatching { LockTermAlarm.cancel(ctx) }
        runCatching { Held.release(ctx) }
        // 期末还原走持久事件：调用线程把一个「锁定期结束」事件同步写入磁盘事件队列，再由单线程 FIFO worker
        // 按提交顺序消费（登记待还原 + 已释放日键 → 还原）。进程被杀事件仍在，下次启动会重放；
        // 若之后用户重开开关/开始新一天等操作排在它后面，会按顺序在它之后执行并覆盖。
        val eventOk = runCatching { UniformQueue.termEnded(ctx.applicationContext) }.getOrDefault(false)
        if (eventOk) {
            endEventPending = false
            runCatching { sp(ctx).edit().putBoolean("endEventPending", false).commit() }
        } else {
            runCatching { Uniform.log(ctx, "锁定期结束制服事件追加失败：保留 endEventPending，下次启动补写") }
        }
        runCatching { LauncherState.forceSync(ctx) }
        return true
    }

    /** 给 UI 的一行：只报已走几天，不报目标。只在 active 时调用。 */
    fun progressText(): String =
        if (stalled()) com.local.bambi.i18n.L.s(R.string.lt_counted_pending, countedDays)
        else com.local.bambi.i18n.L.s(R.string.lt_counted, countedDays)

    /** 当前计划还有几天没完成（0 = 本轮已走完）。byPlan 结束时用。 */
    fun remainingDaysInRound(ctx: Context): Int {
        val app = ctx.applicationContext as? com.local.bambi.BambiApp ?: return -1
        val plan = app.duePlan()
        return plan.availableDays.count { !app.course(plan.id).isDayCompleted(it.dayIndex) }
    }

    // ---- 诊断 / 排障读取用（不要把状态改成公开可写） ----
    fun lastCountedDayForDiag(): Long = lastCountedDay
    fun dailyCodeDayForDiag(): Long = dailyCodeDay
    fun codeIssuedAtForDiag(): Long = codeIssuedAt
    fun freeUntilForDiag(): Long = freeUntil

    /** 纯状态快照（读）与写回（applyState）；状态机规则在 LockTermMachine。 */
    private fun snapshot(): LockTermState = LockTermState(
        active = active,
        countedDays = countedDays,
        targetDays = targetDays,
        byPlan = byPlan,
        code = code,
        codeReady = codeReady,
        escaped = escaped,
        startedDay = startedDay,
        lastCountedDay = lastCountedDay,
        dailyCode = dailyCode,
        dailyCodeReady = dailyCodeReady,
        dailyCodeDay = dailyCodeDay,
        freeUntil = freeUntil,
        codeIssuedAt = codeIssuedAt,
    )

    private fun applyState(s: LockTermState) {
        active = s.active
        countedDays = s.countedDays
        targetDays = s.targetDays
        byPlan = s.byPlan
        code = s.code
        codeReady = s.codeReady
        escaped = s.escaped
        startedDay = s.startedDay
        lastCountedDay = s.lastCountedDay
        dailyCode = s.dailyCode
        dailyCodeReady = s.dailyCodeReady
        dailyCodeDay = s.dailyCodeDay
        freeUntil = s.freeUntil
        codeIssuedAt = s.codeIssuedAt
    }

    private fun sp(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    /**
     * @param synchronous true 时用 commit() 同步落盘并返回是否成功（锁定期结束这类崩溃窗口关键路径用）；
     *                    false 保持原来的 apply() 异步写。
     */
    private fun save(ctx: Context, synchronous: Boolean = false): Boolean {
        val e = sp(ctx).edit()
            .putBoolean("active", active)
            .putInt("counted", countedDays)
            .putInt("target", targetDays)
            .putBoolean("byPlan", byPlan)
            .putString("code", code)
            .putBoolean("codeReady", codeReady)
            .putInt("escaped", escaped)
            .putLong("startedDay", startedDay)
            .putLong("lastCountedDay", lastCountedDay)
            .putString("dailyCode", dailyCode)
            .putBoolean("dailyCodeReady", dailyCodeReady)
            .putLong("dailyCodeDay", dailyCodeDay)
            .putLong("freeUntil", freeUntil)
            .putLong("codeIssuedAt", codeIssuedAt)
            .putBoolean("endEventPending", endEventPending)
        return if (synchronous) e.commit() else {
            e.apply()
            true
        }
    }
}
