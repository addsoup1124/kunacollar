package com.local.bambi.startup

import com.local.bambi.BambiApp
import com.local.bambi.CrashLogger
import com.local.bambi.admin.Collar
import com.local.bambi.admin.DeviceOwner
import com.local.bambi.alarm.AlarmScheduler
import com.local.bambi.data.CourseMode
import com.local.bambi.data.DataHealth
import com.local.bambi.data.StartupHealth
import com.local.bambi.data.UiPrefs
import com.local.bambi.i18n.LocalePrefs
import com.local.bambi.immersive.Coyote
import com.local.bambi.immersive.Held
import com.local.bambi.immersive.ImmersivePrefs
import com.local.bambi.immersive.ImmersiveSession
import com.local.bambi.immersive.LauncherState
import com.local.bambi.immersive.LimitWatchdog
import com.local.bambi.immersive.LockTerm
import com.local.bambi.immersive.QuietHour
import com.local.bambi.immersive.RotationWatch
import com.local.bambi.immersive.Timeline
import com.local.bambi.immersive.Uniform
import com.local.bambi.lock.LockVerify
import com.local.bambi.map.LocationSource
import com.local.bambi.map.MapStore
import com.local.bambi.net.ApiPrefs
import com.local.bambi.net.AudioStore
import com.local.bambi.notify.NotifyStores
import com.local.bambi.notify.ReminderNotifier
import com.local.bambi.player.ListenLedger
import com.local.bambi.player.PlayerEngine
import com.local.bambi.player.ProgressStore
import com.local.bambi.ui.collarStartupHook

/**
 * BambiApp.onCreate 的启动顺序（从 7.2.30 的 onCreate 原样抽出，不改先后关系）。
 *
 *   initialize()     —— 进程起来后、安装播放回调之前的加载 / 迁移 / 自愈；
 *   afterCallbacks() —— 播放回调装好后的锁模块评估与闹钟重排。
 *
 * 运行期回调（listenKeyProvider、onDayFinished、播放状态收集、无障碍看门狗）
 * 仍留在 BambiApp：它们依赖 appScope 和实例状态。
 *
 * 每一步失败都由 [StartupHealth] 接住并记录，不会阻止启动（和原来 runCatching 行为一致）。
 */
object AppStartup {

    /** 启动前段。只能从主线程（Application.onCreate）调一次。 */
    fun initialize(app: BambiApp) {
        StartupHealth.begin()
        DataHealth.reset()

        // 发布包：collarStartupHook 是空实现；测试包才检查 files/unlock。
        StartupHealth.step("collarStartupHook") { collarStartupHook(app) }
        StartupHealth.step("LocalePrefs.syncProcessLocale") { LocalePrefs.syncProcessLocale(app) }

        // 第一件事：装上崩溃捕获，后面任何一步炸了都能留下堆栈
        CrashLogger.install(app)

        // 课程表：内置 + 导入。后面的初始化会读 activePlanId → plans，必须最先有值。
        app.reloadPlans()

        // 偏好要在任何播放之前读好：通知口气、沉浸模式都在别处被查询
        StartupHealth.step("UiPrefs.load") { UiPrefs.load(app) }
        StartupHealth.step("ImmersivePrefs.load") { ImmersivePrefs.load(app) }

        // 常驻壁纸迁移：旧版单张 preset.jpg → 桌面/锁屏两张（幂等）。
        // 放在 LockTerm.load 之前：期内启动可能马上要穿/还原制服，别让旧格式拖到那时才迁。
        StartupHealth.step("Uniform.migratePresets") { Uniform.migratePresets(app) }
        // 锁定期状态先读盘：下面 onAppForeground 的「待还原」分支要按 LockTerm.active 判断，
        // 冷启动时它默认是 false，反序会把锁定期内应维持的制服误还原。
        StartupHealth.step("LockTerm.load") { LockTerm.load(app) }
        // 重放上次进程被杀前尚未消费的制服持久事件（听完收尾 / 锁定期结束），
        // 入队顺序在 onAppForeground 之前：事件先把待还原/已释放意图落盘并还原，前台对账随后按最新状态处理。
        StartupHealth.step("UniformQueue.replayPendingEvents") {
            com.local.bambi.immersive.UniformQueue.replayPendingEvents(app)
        }
        // 手机制服按天换壁纸：还穿着且跨天了就后台换成今天的，并补排明天零点的闹钟。
        StartupHealth.step("Uniform.onAppForeground") { Uniform.onAppForeground(app) }
        // 状态自愈：自由模式下不能停在支配档，否则启动会崩且已存盘
        StartupHealth.step("ImmersivePrefs.sanitizeForFree") {
            ImmersivePrefs.sanitizeForFree(app, app.course.mode == CourseMode.FREE)
        }
        // AI 接口配置（锁验证用）：读一次当前服务商，后面 ApiClient 直接用
        StartupHealth.step("ApiPrefs.load") { ApiPrefs.load(app) }
        // 上一次播放若被系统杀掉，「静音通知」设下的勿扰会残留在系统里，
        // 表现是手机一直没声音。启动时兜底还原一次。
        StartupHealth.step("QuietHour.forceReset") { QuietHour.forceReset(app) }
        StartupHealth.step("ImmersiveSession.init") { ImmersiveSession.init(app) }
        StartupHealth.step("Coyote.load") { Coyote.load(app) }
        StartupHealth.step("Timeline.load") { Timeline.load(app) }
        StartupHealth.step("Held.load") { Held.load(app) }

        // 无障碍之外的第二条执行通道：有「使用情况访问」时，服务被关也能继续拦
        StartupHealth.step("LimitWatchdog.start") { LimitWatchdog.start(app) }
        // 方向锁定一旦变化就记一笔（时间/前台/播放/档位），用来查"用着用着被解锁"到底是谁干的
        StartupHealth.step("RotationWatch.start") { RotationWatch.start(app) }

        // 铃声自愈：只有"制服没穿"时才检查。
        StartupHealth.step("Uniform.healPendingSound") { Uniform.healPendingSound(app) }

        // 兜底：如果「锁打卡」现在根本不在生效状态，但还留着"等验证"的挂起记录，
        // 就把它补成打卡清掉，避免那一天僵在未打卡。
        StartupHealth.step("LockVerify.onGateDisabled") {
            if (!LockVerify.gateActive(app)) {
                LockVerify.onGateDisabled(app)
            }
        }

        // 一次性迁移：单曲进度键从「计划:天:序号」改成「计划:轮次:天:序号」之后，
        // 第 1 轮里旧键（没轮次的那批）读不到。这里只补缺、不覆盖，且只做第 1 轮。
        StartupHealth.step("ProgressStore.migrateLegacyRoundKeys") {
            val ps = ProgressStore(app)
            var moved = 0
            app.plans.forEach { p ->
                if (app.course(p.id).round == 1) moved += ps.migrateLegacyRoundKeys(p.id)
            }
            if (moved > 0) android.util.Log.i("BambiMigration", "单曲进度迁移 $moved 条")
        }

        StartupHealth.step("NotifyStores.load") { NotifyStores.load(app) }

        // 偏好要在任何播放之前读好：通知口气、沉浸模式都在别处被查询
        // 全局累计收听时长（项圈门槛的依据）要在 PlayerEngine 之前初始化
        StartupHealth.step("ListenLedger.init") { ListenLedger.init(app) }
        // 学生证 XP 的“终身完成轮次”：第一次升级时按已有轮次补种一次，之后只增不减
        StartupHealth.step("ListenLedger.seedCompletedRounds") {
            val completed = app.plans.filter { it.id.isNotBlank() }
                .sumOf { p -> (app.course(p.id).round - 1).coerceAtLeast(0) }
            ListenLedger.seedCompletedRounds(completed)
        }
        // 项圈状态：设备所有者身份下把本地状态补写进系统镜像（防清数据洗白）
        StartupHealth.step("Collar.sync") { Collar.sync(app) }
        StartupHealth.step("DeviceOwner.applyOwnerIdentity") { DeviceOwner.applyOwnerIdentity(app) }

        StartupHealth.step("ReminderNotifier.ensureChannel") { ReminderNotifier.ensureChannel(app) }
        StartupHealth.step("AudioStore.init") { AudioStore.init(app) }
        StartupHealth.step("LocationSource.init") { LocationSource.init(app) }
        StartupHealth.step("MapStore.init") { MapStore.init(app) }
        StartupHealth.step("PlayerEngine.init") { PlayerEngine.init(app) }
        StartupHealth.step("ImmersiveSession.init#2") { ImmersiveSession.init(app) }
        // 桌面名字状态机：启动时按真实状态对齐一次（应用可能上次被强杀）
        StartupHealth.step("LauncherState.init") { LauncherState.init(app) }
        StartupHealth.persist(app)
    }

    /** 启动后段：播放回调已经安装好之后调用（锁模块评估、闹钟重排）。 */
    fun afterCallbacks(app: BambiApp) {
        StartupHealth.step("LockModule.evaluate") {
            if (UiPrefs.showLock) app.chastity.evaluate()
            if (UiPrefs.showLock) app.chastity.evaluateMissedDays(app.course.checkIns().map { it.epochDay }.toSet())
        }
        // 闹钟是一次性的，每次冷启动都重排，避免链断掉
        StartupHealth.step("AlarmScheduler.rescheduleAll") { AlarmScheduler.rescheduleAll(app) }
        StartupHealth.persist(app)
    }
}
