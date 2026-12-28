package com.local.bambi.immersive

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.local.bambi.data.LocalDay

/**
 * 「扣住别的 App」的运行时状态。全控档专用。
 *
 * 规则（就是这几条，不额外加东西）：
 *
 *  1. 播放一开始就扣住玩家勾选的那几个 App，同时生成一个 6 位码。
 *  2. 当天音频**完整走完**，码才亮出来；输入码才把 App 拿回来。
 *  3. 中途停止 = 本轮作废，码不给。
 *  4. 到第二天自动解扣。**不跨天锁人** —— 锁的是"这一个晚上"。
 *
 * 码不是密码学凭据，也没有联网校验。它只是"走完才亮"这个仪式的一部分，
 * 存在本地 SharedPreferences 里。App 没有服务器，也没有地方可上传。
 *
 * 扣住的方式写在 [BambiAccessibilityService] 里：前台切到这些包，就直接回桌面。
 * 它不读界面的任何内容，也不能模拟点击 —— 只做"把这一屏关掉"这一个动作。
 */
object Held {

    private const val SP = "immersive"

    /** 现在有没有扣着东西。 */
    var held by mutableStateOf(false)
        private set

    /** 哪一天扣的（本地日序号），用来跨天自动解扣。 */
    private var day: Long = -1L

    fun load(ctx: Context) {
        val p = sp(ctx)
        held = p.getBoolean("held/active", false)
        day = p.getLong("held/day", -1L)
        // 跨天自动解：昨天扣的，今天不算数。**锁定期里例外** —— 期内一直扣着。
        if (held && day > 0 && day != LocalDay.today() && !LockTerm.active) release(ctx)
    }

    /**
     * 锁定期专用：整期一直扣着，不跨天解。
     * `day` 设为 -1 表示"没有到期日"。
     */
    fun holdForTerm(ctx: Context) {
        held = true
        day = -1L
        save(ctx)
        wakeEnforcers()
    }

    /** 播放开始：扣住。已经扣着（同一天）就不重复。约束档也生效。 */
    fun begin(ctx: Context) {
        if (!ImmersivePrefs.active(ImmersivePrefs.holdApps)) return
        if (held && day == LocalDay.today()) return
        held = true
        day = LocalDay.today()
        save(ctx)
        wakeEnforcers()
    }

    fun release(ctx: Context) {
        held = false
        day = -1L
        save(ctx)
        wakeEnforcers()
        runCatching { com.local.bambi.ui.BlockerOverlay.hide() }
    }

    /** 扣留开始/结束都要立刻唤醒两条执行通道，别等空闲轮询（15s/30s）。 */
    private fun wakeEnforcers() {
        runCatching { LimitWatchdog.kick() }
        runCatching { BambiAccessibilityService.kickPoller() }
    }

    /** 诊断用：哪一天扣的（-1 = 没扣或锁定期 holdForTerm）。 */
    fun heldDayForDiag(): Long = day

    /**
     * 期外跨天自动解扣（7.2.22）。
     *
     * 「到第二天自动解扣」以前只在 [load]（BambiApp.onCreate）里做；但无障碍服务
     * 常驻时 App 进程可以好几天不重启，而 [blocks] 又不看 [day] → 昨天暂停时扣上的
     * App 过了 0 点仍会被拦。这里在每次拦截判断前补一次过期检查。
     * 锁定期（holdForTerm，[day] = -1，LockTerm.active）整期保留，不在此列。
     */
    fun expireIfStale(ctx: Context) {
        if (!held) return
        if (LockTerm.active) return
        if (day > 0 && day != LocalDay.today()) release(ctx)
    }

    /**
     * 无障碍服务用：这个包现在该不该被弹回去。
     *
     * 电话、拨号、系统界面永远放行 —— 这是硬边界，不随开关变。
     *
     * 锁定期内还多一道判断：如果正处在「每日放行窗口」里（当天听完并输了码，
     * 距那次播完不到 24 小时），这一段时间不拦。
     */
    fun blocks(ctx: Context, pkg: String): Boolean {
        expireIfStale(ctx)
        if (!held) return false
        if (!ImmersivePrefs.active(ImmersivePrefs.holdApps)) return false
        if (pkg in EXEMPT || pkg in NEVER) return false
        // 锁定期内的每日放行窗口：放行期间不拦
        if (LockTerm.active && !LockTerm.codeReady && LockTerm.inFreeWindow()) return false
        return pkg in ImmersivePrefs.heldPackages
    }

    /**
     * 通讯和系统 App 的白名单：永远不锁，也不出现在选择列表里。
     * 用户明确要过：微信、QQ、系统短信、电话这些不能锁。
     */
    val NEVER = setOf(
        // 通讯
        "com.tencent.mm",              // 微信
        "com.tencent.mobileqq",        // QQ
        "com.tencent.tim",             // TIM
        "com.alibaba.android.rimet",   // 钉钉
        "com.ss.android.lark",         // 飞书
        "com.tencent.wework",          // 企业微信
        // 电话 / 短信 / 通讯录
        "com.android.dialer",
        "com.android.phone",
        "com.miui.phone",
        "com.android.incallui",
        "com.miui.incallui",
        "com.android.server.telecom",
        "com.android.mms",
        "com.miui.mms",
        "com.android.contacts",
        "com.miui.contacts",
        // 系统界面 / 桌面 / 设置 / 输入法（锁了会把人关在门外）
        "com.android.systemui",
        "com.miui.home",
        "com.android.settings",
        "com.miui.securitycenter",
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.miui.securityadd",
        "com.google.android.inputmethod.latin",
        "com.sohu.inputmethod.sogou",
        "com.baidu.input",
        "com.iflytek.inputmethod",
    )

    private val ENTERTAINMENT_KEYWORDS = listOf(
        "douyin", "aweme", "kuaishou", "bilibili", "weibo", "xiaohongshu", "xhs",
        "iqiyi", "qiyi", "youku", "tencentvideo", "mgtv", "douban", "zhihu",
        "game", "tmgp", "mihoyo", "hypergryph", "hoyoverse",
        "cloudmusic", "kugou", "qqmusic", "kuwo",
    )

    /**
     * 默认勾选哪些：娱乐类（游戏 / 视频 / 音乐 / 短视频微博小红书知乎），
     * 通讯和系统 App 由 [NEVER] 排除。
     */
    fun suggested(ctx: Context): List<String> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .mapNotNull { ri ->
                val ai = ri.activityInfo?.applicationInfo ?: return@mapNotNull null
                val pkg = ai.packageName
                if (pkg == ctx.packageName) return@mapNotNull null
                if (pkg in NEVER) return@mapNotNull null
                if (isEntertainment(pkg, ai)) pkg else null
            }
            .distinct()
            .sorted()
    }

    private fun isEntertainment(pkg: String, ai: ApplicationInfo): Boolean {
        if (ai.category == ApplicationInfo.CATEGORY_GAME ||
            ai.category == ApplicationInfo.CATEGORY_VIDEO ||
            ai.category == ApplicationInfo.CATEGORY_AUDIO
        ) return true
        return ENTERTAINMENT_KEYWORDS.any { pkg.contains(it, ignoreCase = true) }
    }

    private val EXEMPT = setOf(
        "com.android.dialer",
        "com.android.incallui",
        "com.android.server.telecom",
        "com.miui.incallui",
        "com.android.systemui",
        "com.miui.securitycenter",
    )

    private fun sp(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    private fun save(ctx: Context) {
        sp(ctx).edit()
            .putBoolean("held/active", held)
            .putLong("held/day", day)
            // 老版本存过 held/code、held/codeReady 两个键，现在期外不再发码，顺手清掉
            .remove("held/code")
            .remove("held/codeReady")
            .apply()
    }
}
