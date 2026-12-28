package com.local.bambi.immersive

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 无障碍之外的**第二套限制执行器**。
 *
 * 分工：
 *   - 无障碍服务在跑 → 由它处理（事件推送，最准）；这里整段跳过，避免两边同时动手。
 *   - 无障碍被关掉 → 如果拿到了「使用情况访问」，就由这里轮询前台包名，继续拦截。
 *   - 两样都没有 → 什么都没法做，只能靠通知提醒（已有）。
 *
 * 为什么用轮询而不用事件：用量访问没有实时回调，只能隔一会儿查一次。
 * 800ms 一次，代价是一次 queryEvents，开销可以接受。
 */
object LimitWatchdog {

    private var job: Job? = null
    @Volatile
    private var appCtx: Context? = null
    private var lastKickAt = 0L
    private var lastPkg: String? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val resumeAudio = Runnable {
        runCatching { com.local.bambi.player.PlayerEngine.resumeAfterBlock() }
    }

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        if (job?.isActive == true) return
        job = launchLoop(app)
    }

    /**
     * 状态刚变成“需要拦人”时（开始播放扣留 / 进入锁定期 / 每日放行到期）立刻唤醒轮询，
     * 不用等空闲休眠的 15 秒；否则关掉无障碍走用量访问兜底时会最多晚 15 秒才拦截。
     */
    fun kick() {
        val app = appCtx ?: return
        job?.cancel()
        job = launchLoop(app)
    }

    private fun launchLoop(app: Context): Job =
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            while (true) {
                // 电耗优化：空闲/无障碍正常时不每 800ms 空转。
                //   - 没有任何扣留也没有锁定期：15s 才看一眼是否开始；
                //   - 有扣留但无障碍服务正常：由无障碍事件处理，5s 才检查一次是否掉线；
                //   - 无障碍不可用（这条通道真正顶班）：才按 1s 检查前台。
                val active = Held.held || LockTerm.active
                if (!active) {
                    // 扣留结束/没扣留时把可能残留的悬浮拦截层收掉（空闲期每 15s 也顺手清一次）。
                    // 悬浮层操作必须在主线程：这里只投递，不直接 removeView。
                    mainHandler.post { runCatching { com.local.bambi.ui.BlockerOverlay.hide() } }
                    lastPkg = null
                    delay(15_000L)
                    continue
                }
                if (BambiAccessibilityService.usable() || !UsageAccess.granted(app)) {
                    delay(5_000L)
                    continue
                }
                runCatching { tick(app) }
                delay(1_000L)
            }
        }

    private suspend fun tick(ctx: Context) {
        // 没扣着东西、也不在锁定期：什么都不做，顺手把悬浮层收掉
        if (!Held.held && !LockTerm.active) {
            com.local.bambi.ui.BlockerOverlay.hide()
            lastPkg = null
            return
        }
        // 无障碍活着就交给它
        if (BambiAccessibilityService.usable()) return
        // 没有用量访问权限：这条通道也用不了
        if (!UsageAccess.granted(ctx)) return

        val pkg = UsageAccess.lastForeground(ctx) ?: return
        lastPkg = pkg

        if (pkg == ctx.packageName || !Held.blocks(ctx, pkg)) {
            com.local.bambi.ui.BlockerOverlay.syncWithForeground(pkg)
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastKickAt < 1_500L) return
        lastKickAt = now

        // 约束档：拦截之后把被抢走的音频焦点要回来（和 BambiAccessibilityService 同一套）
        mainHandler.removeCallbacks(resumeAudio)
        mainHandler.postDelayed(resumeAudio, 800L)

        val label = runCatching {
            ctx.packageManager.getApplicationLabel(
                ctx.packageManager.getApplicationInfo(pkg, 0)
            ).toString()
        }.getOrNull()

        // 先走拦截页；1 秒内没盖住就换悬浮层
        val started = runCatching {
            ctx.startActivity(com.local.bambi.ui.BlockedAppActivity.intent(ctx, pkg))
        }.isSuccess
        if (started) {
            delay(1_000)
            if (com.local.bambi.ui.BlockedAppActivity.visible) return
        }
        val overlaid = com.local.bambi.ui.BlockerOverlay.show(ctx, pkg, label)
        runCatching {
            Uniform.log(
                ctx,
                "用量访问兜底：pkg=$pkg 拦截页=$started 悬浮层=$overlaid",
            )
        }
        if (!overlaid) {
            // 缺权限就引导提权；**不要**紧接着回桌面，否则提权页会被盖掉
            if (!com.local.bambi.ui.BlockerOverlay.canShow(ctx)) {
                val sp = ctx.getSharedPreferences("limit_overlay", android.content.Context.MODE_PRIVATE)
                val nowMs = System.currentTimeMillis()
                if (nowMs - sp.getLong("lastAt", 0L) > 6 * 3600_000L) {
                    sp.edit().putLong("lastAt", nowMs).apply()
                    runCatching {
                        ctx.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:" + ctx.packageName)
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                    Uniform.log(ctx, "拦截失败且缺悬浮窗权限，已打开提权页：$pkg")
                } else {
                    Uniform.log(ctx, "拦截失败且缺悬浮窗权限（6 小时内已提示过）：$pkg")
                }
            } else {
                Uniform.log(ctx, "拦截失败（悬浮层有权限仍未显示）：$pkg")
                runCatching {
                    ctx.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_MAIN)
                            .addCategory(android.content.Intent.CATEGORY_HOME)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
    }
}
