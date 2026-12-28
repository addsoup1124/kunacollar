package com.local.bambi.lock

import com.local.bambi.R

import android.content.Context
import android.net.Uri
import com.local.bambi.BambiApp
import com.local.bambi.startup.PlaybackCoordinator
import com.local.bambi.data.UiPrefs
import com.local.bambi.net.ApiClient
import com.local.bambi.net.ApiPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 「锁打卡」：完成当天音频后，拍/选一张戴锁照片交给 AI 判定，通过才算打卡。
 *
 * 开关层级（这是用户定的规则，别改）：
 *   1. 设置里先打开「锁」模块 → 才有「锁」页签；
 *   2. 「锁」打开后，三个档位下都出现「锁打卡」开关（开关跟模块走，不跟档位走）；
 *   3. 开关打开后，当天音频听完不会直接打卡，先要验证通过。
 *
 * 判定优先走本机离线模型（[LocalLockVerifier]，随包 assets 提供，不上传照片）；
 * 只有本机模型缺失时才回退到 [ApiClient]（OpenAI 兼容接口，配置见 ApiPrefs）。
 */
object LockVerify {

    /** 一次判定的结论。 */
    data class Verdict(val ok: Boolean, val uncertain: Boolean, val reason: String)

    /** 一次「听完但还没验证」的待办。 */
    data class Pending(val planId: String, val round: Int, val day: Int, val at: Long)

    private const val SP = "lock-verify"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    // ---------------- 开关 ----------------

    /**
     * 这个开关是不是该出现：只看「锁」模块开没开。
     *
     * 三个档位都出现（2026-12-13 用户决定）：锁打卡是玩家**主动加的**验证，
     * 不需要的人不开就是了。档位只决定"交不交播放控制、接不接管手机"，
     * 和"打卡要不要拍照验证"是两件事，不该互相牵制。
     */
    fun switchVisible(): Boolean = UiPrefs.showLock

    /** 「锁打卡」开关状态。 */
    fun checkinEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("checkin", false)

    fun setCheckinEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("checkin", on).apply()
    }

    /**
     * 打卡前是否必须通过验证（「锁」模块开着、开关打开，并且至少有一种判定方式可用：
     * 随包的本机离线模型，或已配置的 API）。
     *
     * 两种方式都没有时才不拦打卡 —— 否则会变成"配不了接口就永远打不了卡"的死局。
     * 那种情况下「锁」页的卡片会用红字提示原因。
     */
    fun requiredForCheckin(ctx: Context): Boolean =
        switchVisible() && checkinEnabled(ctx) &&
            (LocalLockVerifier.isReady(ctx) || ApiPrefs.ready(ctx))

    // ---------------- 通过记录（按 计划+轮次+天） ----------------

    private fun passKey(planId: String, round: Int, day: Int) = "pass:$planId:$round:$day"

    fun passed(ctx: Context, planId: String, round: Int, day: Int): Boolean =
        sp(ctx).getBoolean(passKey(planId, round, day), false)

    fun markPassed(ctx: Context, planId: String, round: Int, day: Int) {
        sp(ctx).edit()
            .putBoolean(passKey(planId, round, day), true)
            .putLong("passAt:$planId:$round:$day", System.currentTimeMillis())
            .apply()
    }

    /** 一条"验证通过"记录（锁页的验证记录列表用）。 */
    data class Pass(val planId: String, val round: Int, val day: Int, val at: Long)

    /** 最近的验证通过记录，新的在前。 */
    fun recentPasses(ctx: Context, limit: Int = 12): List<Pass> {
        val all = sp(ctx).all
        return all.entries.mapNotNull { (k, v) ->
            if (!k.startsWith("passAt:")) return@mapNotNull null
            val parts = k.removePrefix("passAt:").split(":")
            if (parts.size != 3) return@mapNotNull null
            val at = (v as? Long) ?: return@mapNotNull null
            Pass(parts[0], parts[1].toIntOrNull() ?: 1, parts[2].toIntOrNull() ?: 0, at)
        }.sortedByDescending { it.at }.take(limit)
    }
    // ---------------- 待验证 ----------------

    fun pending(ctx: Context): Pending? {
        val raw = sp(ctx).getString("pending", null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            Pending(
                planId = o.getString("plan"),
                round = o.getInt("round"),
                day = o.getInt("day"),
                at = o.optLong("at"),
            )
        }.getOrNull()
    }

    fun setPending(ctx: Context, planId: String, round: Int, day: Int) {
        sp(ctx).edit().putString(
            "pending",
            JSONObject()
                .put("plan", planId).put("round", round).put("day", day)
                .put("at", System.currentTimeMillis())
                .toString()
        ).apply()
    }

    fun clearPending(ctx: Context) {
        sp(ctx).edit().remove("pending").apply()
    }

    // ---------------- 判定 ----------------

    private val USER_PROMPT: String
        get() = com.local.bambi.i18n.L.s(com.local.bambi.R.string.lock_user_prompt)

    /**
     * 做一次判定：**先走本机离线模型；本机通过就直接算过（不花 API 钱）。**
     * 本机没通过（拿不准 / 没识别到）或本机模型不可用时，再用已配置的 API 判一次；
     * API 给出的结论为准。API 调用失败时退回本机已有的结论（如有），没有本机结论才把异常抛出。
     * 报错以 failure 返回（不算"没戴"）。
     */
    suspend fun verify(ctx: Context, jpeg: ByteArray): Result<Verdict> = withContext(Dispatchers.IO) {
        runCatching {
            val local: Verdict? = if (LocalLockVerifier.isReady(ctx)) {
                val r = LocalLockVerifier.predict(ctx, jpeg)
                LockModelDiag.record(ctx, r.probability, r.quality)
                verdictFromLocalProbability(r.probability)
            } else null
            if (local?.ok == true) return@runCatching local

            if (ApiPrefs.ready(ctx)) {
                val apiResult = runCatching {
                    val content = ApiClient.chat(
                        ctx = ctx,
                        system = ApiPrefs.DEFAULT_SYSTEM_PROMPT,
                        userText = USER_PROMPT,
                        imageJpeg = jpeg,
                    )
                    parseVerdict(content)
                }
                apiResult.getOrNull()?.let { return@runCatching it }
                // API 调用失败：本机有结论就退回本机结论，没有才把异常抛给界面提示重试。
                if (local != null) return@runCatching local
                throw apiResult.exceptionOrNull() ?: RuntimeException("API 判定失败")
            }
            // 没配 API：有本机结论就用本机结论；两样都没有才是错误。
            local ?: throw IllegalStateException("没有可用的判定方式")
        }
    }

    /** 本机模型概率 → 三档结论（通过 / 拿不准重拍 / 没看到佩戴）。 */
    fun verdictFromLocalProbability(probability: Float): Verdict = when (LocalLockPolicy.decide(probability)) {
        LocalLockDecision.WORN -> Verdict(true, false, com.local.bambi.i18n.L.s(R.string.lv_local_worn))
        LocalLockDecision.UNCERTAIN ->
            Verdict(false, true, com.local.bambi.i18n.L.s(R.string.lv_local_unclear))
        LocalLockDecision.NOT_WORN ->
            Verdict(false, false, com.local.bambi.i18n.L.s(R.string.lv_local_not_worn))
    }

    fun parseVerdict(content: String): Verdict {
        val body = content.substringAfter('{', "").substringBeforeLast('}', "")
        val json = if (body.isNotEmpty()) runCatching { JSONObject("{$body}") }.getOrNull() else null
        if (json != null) {
            val wearing = json.opt("wearing")
            val reason = json.optString("reason").takeIf { it.isNotBlank() } ?: ""
            return when {
                wearing == true || wearing?.toString()?.equals("true", true) == true ->
                    Verdict(true, false, reason)
                wearing?.toString()?.equals("uncertain", true) == true ->
                    Verdict(false, true, reason.ifBlank { com.local.bambi.i18n.L.s(R.string.lv_unclear_wear) })
                else -> Verdict(false, false, reason.ifBlank { com.local.bambi.i18n.L.s(R.string.lv_not_worn) })
            }
        }
        // 没按 JSON 回：退化成关键字判断，至少别把"服务抽风"当成"没戴"
        val t = content.lowercase()
        return when {
            t.contains("wearing") && (t.contains("true") || t.contains(com.local.bambi.i18n.L.s(R.string.lv_yes))) &&
                !t.contains("false") -> Verdict(true, false, content.take(60))
            t.contains(com.local.bambi.i18n.L.s(R.string.lv_uncertain)) || t.contains(com.local.bambi.i18n.L.s(R.string.lv_cant_see)) ->
                Verdict(false, true, content.take(60))
            else -> Verdict(false, true, com.local.bambi.i18n.L.s(R.string.lv_bad_output, content.take(60)))
        }
    }

    // ---------------- 流程收尾 ----------------

    /** 从系统相册/相机拿到的 Uri 读成方向已校正的 JPEG（本机模型与 API 共用）。 */
    fun loadJpeg(ctx: Context, uri: Uri): ByteArray = ApiClient.loadJpeg(ctx, uri)

    /**
     * 验证通过后的收尾：
     *   * 有 pending 的某一天 → 补打卡（走 BambiApp 里统一的收尾逻辑）；
     *   * 没有 pending（用户提前验证）→ 只记录通过，打卡时直接用。
     *
     * @return true 表示确实补上了打卡
     */
    fun completePending(ctx: Context): Boolean {
        val app = ctx.applicationContext as? BambiApp ?: return false
        val p = pending(ctx) ?: return false
        val marked = runCatching {
            PlaybackCoordinator.completeDayAfterLockVerify(app, p.planId, p.round, p.day)
        }
            .getOrDefault(false)
        if (marked) clearPending(ctx)
        return marked
    }

    /**
     * 关掉「锁打卡」或整个「锁」模块时调用。
     *
     * 如果这时还有一天是"音频听完了、等着验证打卡"的状态，闸门一取消那天就永远补不上了 ——
     * 所以这里顺手把它补成已打卡（音频确实听完了），再把 pending 清掉。
     */
    fun onGateDisabled(ctx: Context) {
        val p = pending(ctx) ?: return
        clearPending(ctx)
        runCatching {
            (ctx.applicationContext as? BambiApp)?.let {
                PlaybackCoordinator.completeDayAfterLockVerify(it, p.planId, p.round, p.day)
            }
        }
    }

    /** 闸门是否真的在生效（开关开 + 锁模块开 + 档位对 + 接口配齐）。 */
    fun gateActive(ctx: Context): Boolean = requiredForCheckin(ctx)
    /** 当前该验证哪一天（锁页卡片用）。 */
    fun todayTarget(ctx: Context): Triple<String, Int, Int>? {
        val app = ctx.applicationContext as? BambiApp ?: return null
        val plan = app.duePlan()
        val round = runCatching { app.course(plan.id).round }.getOrDefault(1)
        val day = runCatching { app.dueDay() }.getOrDefault(1)
        return Triple(plan.id, round, day)
    }

    /** 今天（当前该听的那天）是否已验证过。 */
    fun todayPassed(ctx: Context): Boolean {
        val (planId, round, day) = todayTarget(ctx) ?: return false
        return passed(ctx, planId, round, day)
    }
}
