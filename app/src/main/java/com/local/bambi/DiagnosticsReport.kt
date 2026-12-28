package com.local.bambi

import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.local.bambi.admin.DeviceOwner
import com.local.bambi.admin.DeviceOwnerAutoPilot
import com.local.bambi.admin.Collar
import com.local.bambi.admin.CompatibilityHints
import com.local.bambi.admin.ShizukuShell
import com.local.bambi.admin.WirelessAdb
import com.local.bambi.alarm.PermissionAudit
import com.local.bambi.data.DataHealth
import com.local.bambi.data.LocalDay
import com.local.bambi.data.StartupHealth
import com.local.bambi.immersive.BambiAccessibilityService
import com.local.bambi.immersive.Held
import com.local.bambi.immersive.ImmersivePrefs
import com.local.bambi.immersive.LockTerm
import com.local.bambi.immersive.QuietHour
import com.local.bambi.immersive.UsageAccess
import com.local.bambi.lock.LockVerify
import com.local.bambi.lock.LockStore
import com.local.bambi.net.ImportDiag
import com.local.bambi.player.ListenLedger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置 → 系统 → 诊断 的“导出诊断报告”。
 *
 * 只收集排障需要的本机状态：版本/设备、管理员身份、项圈计数、无障碍连接、权限体检、
 * 最近一次自动/手动激活失败的原文（DeviceOwnerAutoPilot.fail 落盘）和最近日志尾巴。
 * 不包含账号、短信、联系人、应用列表等隐私数据；不含设备序列号/ANDROID_ID。
 */
object DiagnosticsReport {

    private val stampFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)

    fun build(ctx: Context): String = buildString {
        val app = ctx.applicationContext
        val pkg = app.packageName
        appendLine("Bambi 诊断报告")
        appendLine("生成时间: ${stampFmt.format(Date())}")
        appendLine("包名: $pkg")
        appendLine("版本: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})  type=${BuildConfig.BUILD_TYPE}  enBuild=${BuildConfig.BAMBI_EN_BUILD}")
        appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL}; Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}); ABI=${Build.SUPPORTED_ABIS.joinToString()}")
        appendLine("设备识别: brand=${Build.BRAND}  device=${Build.DEVICE}  build=${Build.DISPLAY}")
        appendLine("厂商提示: ${runCatching { CompatibilityHints.forThisDevice() }.getOrElse { "?" }}")
        appendLine("系统语言: ${Locale.getDefault()}")
        appendLine()

        appendLine("== 启动健康 ==")
        appendLine(StartupHealth.summary())
        runCatching { StartupHealth.lastSummary(app) }.getOrNull()?.let {
            appendLine("上次启动: ${it.replace("\n", " | ")}")
        }
        appendLine()

        appendLine("== 数据健康 ==")
        appendLine(DataHealth.summary())
        appendLine()

        appendLine("== 方向 ==")
        val rotation = runCatching {
            android.provider.Settings.System.getInt(app.contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, -1)
        }.getOrDefault(-1)
        appendLine("accelerometer_rotation=$rotation (0=方向锁定, 1=自动旋转, -1=读不到)")
        appendLine("方向锁定变化历史见下方 uniform-log.txt 的「方向锁定变化」行（含时间/旧值->新值/当时前台/播放/档位）。")
        appendLine()

        appendLine("== 管理员 / 项圈 ==")
        val current = runCatching { DeviceOwner.currentMode(app) }.getOrNull()
        val isDo = runCatching { DeviceOwner.isDeviceOwner(app) }.getOrDefault(false)
        val isPo = runCatching { DeviceOwner.isProfileOwner(app) }.getOrDefault(false)
        val isOwner = runCatching { DeviceOwner.isOwner(app) }.getOrDefault(false)
        val blocked = runCatching { DeviceOwner.isUninstallBlocked(app) }.getOrDefault(false)
        val pref = runCatching { DeviceOwner.modePref(app) }.getOrNull()
        appendLine("currentMode=${current ?: "none"}  isDeviceOwner=$isDo  isProfileOwner=$isPo  isOwner=$isOwner")
        appendLine(
            "ownerState=${runCatching { DeviceOwner.ownerState(app).name }.getOrElse { "err" }}  " +
                "uninstallBlockedState=${runCatching { DeviceOwner.uninstallBlockedState(app).name }.getOrElse { "err" }}  " +
                "wearingVerified=${runCatching { DeviceOwner.isWearingVerified(app) }.getOrNull()}"
        )
        appendLine("uninstallBlocked=$blocked  modePref=${pref ?: "?"}  modeChosen=${runCatching { DeviceOwner.hasModeChoice(app) }.getOrDefault(false)}")
        val collar = runCatching { Collar.state(app) }.getOrNull()
        if (collar != null) {
            appendLine(
                "collar: phase=${collar.phase} closes=${collar.closes} " +
                    "permanent=${collar.permanent} pending=${Collar.pendingCloseForDiag(app)}"
            )
        } else {
            appendLine("collar: <read failed>")
        }
        val totalMs = runCatching { ListenLedger.totalMs() }.getOrDefault(0L)
        appendLine("listenTotal: ${totalMs / 3600000} h ${(totalMs / 60000) % 60} min")
        appendLine("collarDecision: ${runCatching { Collar.decide(app).toString() }.getOrElse { "err:${it.javaClass.simpleName}" }}")
        val lockSession = runCatching { (app as? com.local.bambi.BambiApp)?.chastity?.status() }.getOrNull()
        val lockSessionText = when (lockSession) {
            null -> "unknown(unavailable)"
            LockStore.SessionState.None -> "NONE"
            is LockStore.SessionState.Active -> "ACTIVE"
            LockStore.SessionState.Corrupt -> "DATA_CORRUPT"
            else -> lockSession.javaClass.simpleName
        }
        appendLine("chastityLockSession=$lockSessionText")
        appendLine()

        appendLine("== 接管档位 / 锁定期 ==")
        runCatching {
            appendLine("immersiveMode=${ImmersivePrefs.mode.name}  holdApps=${ImmersivePrefs.holdApps}  holdUniform=${ImmersivePrefs.holdUniform}  muteNotifications=${ImmersivePrefs.muteNotifications}  holdScreen=${ImmersivePrefs.holdScreen}  requireCode=${ImmersivePrefs.requireCode}")
            appendLine("modeCooldownUntil=${ImmersivePrefs.modeCooldownUntil(app)}  modeCooldownRemainingMs=${ImmersivePrefs.modeCooldownRemaining(app)}")
            appendLine(
                "modeBlock: OFF=${ImmersivePrefs.modeBlockReason(app, ImmersivePrefs.Mode.OFF)?.name ?: "none"}  " +
                    "IMMERSIVE=${ImmersivePrefs.modeBlockReason(app, ImmersivePrefs.Mode.IMMERSIVE)?.name ?: "none"}  " +
                    "FULL=${ImmersivePrefs.modeBlockReason(app, ImmersivePrefs.Mode.FULL)?.name ?: "none"}"
            )
            appendLine("planSwitchBlocked=${LockTerm.active}")
            appendLine("lockTermActive=${LockTerm.active}  countedDays=${LockTerm.countedDays}  targetDays=${LockTerm.targetDays}  byPlan=${LockTerm.byPlan}  codeReady=${LockTerm.codeReady}  dailyCodeReady=${LockTerm.dailyCodeReady}  escaped=${LockTerm.escaped}")
            appendLine("lockTermFreeRemainingMs=${LockTerm.freeRemainingMs()}")
            appendLine("held=${Held.held}  heldDay=${Held.heldDayForDiag()}  heldPackages=${ImmersivePrefs.heldPackages.size}  lockTermInFreeWindow=${LockTerm.inFreeWindow()}  lockTermStalled=${LockTerm.stalled()}")
            appendLine("heldSampleBlocks=${ImmersivePrefs.heldPackages.firstOrNull()?.let { "$it -> ${Held.blocks(app, it)}" } ?: "<no held packages>"}")
            val nm = app.getSystemService(NotificationManager::class.java)
            val dndFilter = nm?.currentInterruptionFilter ?: Int.MIN_VALUE
            val dndFilterName = when (dndFilter) {
                NotificationManager.INTERRUPTION_FILTER_ALL -> "ALL"
                NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "PRIORITY"
                NotificationManager.INTERRUPTION_FILTER_NONE -> "NONE"
                NotificationManager.INTERRUPTION_FILTER_ALARMS -> "ALARMS"
                NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> "UNKNOWN"
                else -> "?"
            }
            val dndPolicy = runCatching { nm?.notificationPolicy }.getOrNull()
            appendLine(
                "dndFilter=$dndFilterName($dndFilter)  dndAccess=${runCatching { nm?.isNotificationPolicyAccessGranted }.getOrNull()}  " +
                    "dndPolicyCategories=${dndPolicy?.priorityCategories}  quietHourMarker=${QuietHour.markerActive(app)}"
            )
            appendLine("lockTermLastCountedDay=${LockTerm.lastCountedDayForDiag()}  lockTermDailyCodeDay=${LockTerm.dailyCodeDayForDiag()}  lockTermCodeIssuedAt=${LockTerm.codeIssuedAtForDiag()}  lockTermFreeUntil=${LockTerm.freeUntilForDiag()}")
            val lvPending = runCatching { LockVerify.pending(app) }.getOrNull()
            appendLine(
                "lockVerify: switchVisible=${runCatching { LockVerify.switchVisible() }.getOrDefault(false)}  " +
                    "checkinEnabled=${runCatching { LockVerify.checkinEnabled(app) }.getOrDefault(false)}  " +
                    "requiredForCheckin=${runCatching { LockVerify.requiredForCheckin(app) }.getOrDefault(false)}  " +
                    "todayPassed=${runCatching { LockVerify.todayPassed(app) }.getOrDefault(false)}  " +
                    "pending=${lvPending?.let { "${it.planId}/${it.round}/${it.day} at ${stampFmt.format(Date(it.at))}" } ?: "<none>"}"
            )
            appendLine("dayFinishLastError=${DayFinishDiag.lastError(app) ?: "<none>"}")
            appendLine("note: 锁定期 active=true 时，App 启动的 LockTerm.load() 会把档位对齐成 FULL（支配）。")
        }.onFailure {
            appendLine("immersive section failed: ${it.javaClass.simpleName}: ${it.message}")
        }
        appendLine("== 锁打卡本机判定（不含照片）==")
        appendLine(
            runCatching { com.local.bambi.lock.LockModelDiag.summary(app) }
                .getOrElse { "lock model diag failed: ${it.javaClass.simpleName}: ${it.message}" }
        )
        appendLine()

        appendLine("== 课程 / 打卡 ==")
        runCatching {
            val a = app as? BambiApp
            if (a == null) {
                appendLine("app context is not BambiApp")
            } else {
                val c = a.course
                val avail = a.plan.availableDays.map { it.dayIndex }
                appendLine("planId=${a.plan.id}  courseMode=${c.mode.name}  round=${c.round}")
                appendLine(
                    "courseBlock: toPlan=${ImmersivePrefs.courseModeBlockReason(app, targetFree = false)?.name ?: "none"}  " +
                        "toFree=${ImmersivePrefs.courseModeBlockReason(app, targetFree = true)?.name ?: "none"}  " +
                        "courseDowngradeBlocked=${ImmersivePrefs.courseDowngradeBlocked(app)}"
                )
                appendLine("availableDays=${avail.size}  completed=${c.completedCount(avail)}  dueDay=${c.firstIncomplete(avail)}  todayCheckedIn=${c.todayCheckedIn()}  roundComplete=${c.isRoundComplete(avail)}")
                appendLine(
                    "todayCheckins=" + c.checkIns()
                        .filter { it.epochDay == LocalDay.today() }
                        .joinToString(",") { "${it.round}:${it.dayIndex}" }
                        .ifBlank { "<none>" }
                )
            }
        }.onFailure {
            appendLine("course section failed: ${it.javaClass.simpleName}: ${it.message}")
        }
        appendLine()

        appendLine("== 用户限制（应用分身 / 私密空间）==")
        runCatching {
            val um = app.getSystemService(UserManager::class.java)
            if (um == null) {
                appendLine("UserManager: unavailable")
            } else {
                val b = runCatching { um.userRestrictions }.getOrElse { e ->
                    appendLine("userRestrictions: <${e.javaClass.simpleName}: ${e.message}>")
                    null
                }
                if (b != null) {
                    val keys = b.keySet().sorted()
                    appendLine(
                        "userRestrictions: " + keys.joinToString(", ") { "$it=${b.getBoolean(it)}" }
                            .ifBlank { "<empty>" }
                    )
                    appendLine(
                        "noAddCloneProfile=${b.getBoolean("no_add_clone_profile")}  " +
                            "noAddPrivateProfile=${b.getBoolean("no_add_private_profile")}  " +
                            "noAddUser=${b.getBoolean("no_add_user")}"
                    )
                }
                appendLine("managedProfile=${runCatching { um.isManagedProfile }.getOrElse { "err:${it.javaClass.simpleName}" }}")
                appendLine("userCount=${runCatching { um.userCount }.getOrElse { "err:${it.javaClass.simpleName}" }}")
                appendLine("profiles=${runCatching { um.userProfiles.size }.getOrElse { "err:${it.javaClass.simpleName}" }}")
            }
        }.onFailure {
            appendLine("user restrictions section failed: ${it.javaClass.simpleName}: ${it.message}")
        }
        appendLine("note: DO(标准模式)由系统自动设置 no_add_clone_profile / no_add_private_profile；PO(私密模式)不设置。no_add_clone_profile=true 时系统应用分身/双开无法新建，已有分身也可能不可用。")
        appendLine()

        appendLine("== 网络 / 无线调试 ==")
        runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            val n = cm?.activeNetwork
            val caps = if (cm != null && n != null) cm.getNetworkCapabilities(n) else null
            val transports = if (caps == null) "<none>" else listOfNotNull(
                "WIFI".takeIf { caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) },
                "CELLULAR".takeIf { caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) },
                "ETHERNET".takeIf { caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) },
                "VPN".takeIf { caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) },
                "BLUETOOTH".takeIf { caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) },
            ).joinToString(",").ifBlank { "<other>" }
            appendLine(
                "activeNetwork=$transports  " +
                    "validated=${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ?: false}  " +
                    "internet=${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: false}"
            )
        }.onFailure { appendLine("network: ${it.javaClass.simpleName}: ${it.message}") }
        appendLine("hasWifiForAuto=${runCatching { DeviceOwnerAutoPilot.hasWifiForAuto(app) }.getOrDefault(false)}  androidVersionSupported=${runCatching { DeviceOwnerAutoPilot.androidVersionSupported() }.getOrDefault(false)}")
        appendLine("developmentSettingsEnabled=${globalInt(app, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)}  adbEnabled=${globalInt(app, Settings.Global.ADB_ENABLED)}  adbWifiEnabled=${globalInt(app, "adb_wifi_enabled")}")
        val simState = runCatching { app.getSystemService(TelephonyManager::class.java)?.simState ?: -1 }.getOrDefault(-1)
        appendLine("simState=${simLabel(simState)} ($simState); 无线调试本身不要求 SIM，小米「USB调试（安全设置）」可能要求 SIM + 小米账号")
        appendLine("nearbyWifiGranted=${granted(app, "android.permission.NEARBY_WIFI_DEVICES")}  localNetworkGranted=${granted(app, "android.permission.ACCESS_LOCAL_NETWORK")}")
        appendLine("lastPairTarget=${runCatching { WirelessAdb.lastPairTarget }.getOrDefault("")}  lastConnectTarget=${runCatching { WirelessAdb.lastConnectTarget }.getOrDefault("")}")
        appendLine("shizukuBinder=${runCatching { ShizukuShell.isBinderAlive() }.getOrDefault(false)}  shizukuPermission=${runCatching { ShizukuShell.hasPermission() }.getOrDefault(false)}")
        appendLine()

        appendLine("== 自动/手动激活 ==")
        appendLine("stage=${DeviceOwnerAutoPilot.stage.name}  running=${DeviceOwnerAutoPilot.running}  manualMode=${runCatching { DeviceOwnerAutoPilot.isManualMode() }.getOrDefault(false)}")
        appendLine("currentDetail=${DeviceOwnerAutoPilot.detail.ifBlank { "<empty>" }.take(1500)}")
        val lastFail = runCatching { DeviceOwnerAutoPilot.lastFailure(app) }.getOrNull()
        val lastFailAt = runCatching { DeviceOwnerAutoPilot.lastFailureAt(app) }.getOrDefault(0L)
        appendLine("lastFailureAt=${if (lastFailAt > 0) stampFmt.format(Date(lastFailAt)) else "<none>"}")
        appendLine("lastFailureStage=${runCatching { DeviceOwnerAutoPilot.lastFailureStage(app) }.getOrNull() ?: "<none>"}")
        appendLine("lastFailureRaw:")
        appendLine(lastFail?.take(6000) ?: "<none>")
        appendLine()

        appendLine("== 无障碍 ==")
        runCatching { BambiAccessibilityService.refreshEnabled(app) }
        appendLine("enabledInSettings=${runCatching { BambiAccessibilityService.enabled() }.getOrDefault(false)}  connected=${runCatching { BambiAccessibilityService.connected }.getOrDefault(false)}  usable=${runCatching { BambiAccessibilityService.usable() }.getOrDefault(false)}  overlayDenied=${runCatching { BambiAccessibilityService.overlayDenied }.getOrDefault(false)}")
        appendLine("writeSecureSettings=${runCatching { BambiAccessibilityService.hasWriteSecurePermission(app) }.getOrDefault(false)}")
        appendLine("compatExemptRemainingSec=${com.local.bambi.startup.AccessibilityCompatExemption.remainingMs(app) / 1000L}")
        appendLine("restrictedSettingsAppOp=${restrictedSettingsMode(app)}")
        appendLine("accessibilityEnabledSecure=${runCatching { android.provider.Settings.Secure.getInt(app.contentResolver, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, -1) }.getOrDefault(-1)}")
        appendLine("bambiServiceInEnabledList=${bambiServiceListed(app)}")
        appendLine()

        appendLine("== 权限体检 ==")
        runCatching { PermissionAudit.check(app) }.getOrElse { emptyList() }.forEach { p ->
            val key = p.refusedKey ?: "-"
            val grp = p.group.ifBlank { "-" }
            appendLine("[${grp}] ${p.title}: ${if (p.ok) "OK" else "MISSING"}  key=$key  ${p.detail}")
        }
        appendLine("mediaAudioGranted=${granted(app, "android.permission.READ_MEDIA_AUDIO")}  readExternalGranted=${granted(app, "android.permission.READ_EXTERNAL_STORAGE")}")
        appendLine("writeSettings=${runCatching { android.provider.Settings.System.canWrite(app) }.getOrDefault(false)}  overlay=${runCatching { android.provider.Settings.canDrawOverlays(app) }.getOrDefault(false)}  usageAccess=${runCatching { UsageAccess.granted(app) }.getOrDefault(false)}")
        appendLine()

        appendLine("== 资源包导入 ==")
        appendLine("lastImportFailure:")
        appendLine(runCatching { ImportDiag.summary(app) }.getOrDefault("<none>"))
        appendLine("-- import-log.txt tail --")
        appendLine(runCatching { ImportDiag.logTail(app, 6000) }.getOrDefault("<none>"))
        appendLine("lastExportError=" + runCatching {
            app.getSharedPreferences("bambi_diag_export", Context.MODE_PRIVATE).getString("last_error", null)
        }.getOrNull().orEmpty().ifBlank { "<none>" })
        appendLine()

        appendLine("== 最近日志 ==")
        val ext = app.getExternalFilesDir(null)
        appendLine("-- uniform-log.txt tail --")
        appendLine(tail(File(ext, "uniform-log.txt"), 5000))
        appendLine("-- playback-log.txt tail --")
        appendLine(tail(File(ext, "playback-log.txt"), 3000))
        appendLine("-- last-activation.txt --")
        appendLine(tail(File(ext, "last-activation.txt"), 5000))
        appendLine("-- last crash --")
        appendLine(runCatching { CrashLogger.last(app) }.getOrNull()?.take(5000) ?: "<none>")
    }

    /** 写到 cacheDir（FileProvider 的 cache-path 根），返回文件。文件名带时间，便于多次导出对比。 */
    fun writeToCache(ctx: Context): File {
        val file = File(ctx.cacheDir, "bambi-diagnostics-${System.currentTimeMillis()}.txt")
        file.writeText(build(ctx), Charsets.UTF_8)
        return file
    }

    /** 记录导出/复制失败的原因，下一次报告里带出来（7.2.3 只 Toast「导出失败，请重试」没有下文）。 */
    fun recordExportFailure(ctx: Context, t: Throwable) {
        runCatching {
            val app = ctx.applicationContext
            app.getSharedPreferences("bambi_diag_export", Context.MODE_PRIVATE).edit()
                .putString(
                    "last_error",
                    "time=${stampFmt.format(Date())} ${t.javaClass.simpleName}: ${t.message ?: ""}".take(800),
                )
                .apply()
        }
    }

    private fun granted(ctx: Context, permission: String): Boolean =
        runCatching { ContextCompat.checkSelfPermission(ctx, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED }
            .getOrDefault(false)

    private fun restrictedSettingsMode(ctx: Context): String {
        if (Build.VERSION.SDK_INT < 33) return "n/a (API<33)"
        return runCatching {
            val aom = ctx.getSystemService(AppOpsManager::class.java) ?: return@runCatching "no appops"
            val mode = aom.checkOpNoThrow(
                "android:access_restricted_settings",
                Process.myUid(),
                ctx.packageName,
            )
            "$mode (${when (mode) {
                AppOpsManager.MODE_ALLOWED -> "ALLOWED"
                AppOpsManager.MODE_IGNORED -> "IGNORED"
                AppOpsManager.MODE_ERRORED -> "ERRORED"
                AppOpsManager.MODE_DEFAULT -> "DEFAULT"
                4 -> "FOREGROUND"
                else -> "?"
            }})"
        }.getOrElse { "query failed: ${it.javaClass.simpleName}: ${it.message}" }
    }

    private fun bambiServiceListed(ctx: Context): Boolean {
        val want = ctx.packageName + "/" + BambiAccessibilityService::class.java.name
        return runCatching {
            val list = android.provider.Settings.Secure.getString(
                ctx.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return@runCatching false
            list.split(':').any { it.trim() == want }
        }.getOrDefault(false)
    }

    private fun tail(file: File, maxChars: Int): String {
        return runCatching {
            if (!file.isFile) "<none>"
            else {
                val text = file.readText(Charsets.UTF_8)
                if (text.length > maxChars) text.takeLast(maxChars) else text
            }
        }.getOrElse { "read failed: ${it.javaClass.simpleName}" }
    }

    private fun globalInt(ctx: Context, key: String): String = runCatching {
        Settings.Global.getInt(ctx.contentResolver, key, -1).toString()
    }.getOrElse { "err:${it.javaClass.simpleName}" }

    private fun simLabel(state: Int): String = when (state) {
        TelephonyManager.SIM_STATE_ABSENT -> "ABSENT"
        TelephonyManager.SIM_STATE_PIN_REQUIRED -> "PIN_REQUIRED"
        TelephonyManager.SIM_STATE_PUK_REQUIRED -> "PUK_REQUIRED"
        TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "NETWORK_LOCKED"
        TelephonyManager.SIM_STATE_READY -> "READY"
        TelephonyManager.SIM_STATE_NOT_READY -> "NOT_READY"
        TelephonyManager.SIM_STATE_PERM_DISABLED -> "PERM_DISABLED"
        TelephonyManager.SIM_STATE_CARD_IO_ERROR -> "CARD_IO_ERROR"
        TelephonyManager.SIM_STATE_CARD_RESTRICTED -> "CARD_RESTRICTED"
        TelephonyManager.SIM_STATE_UNKNOWN -> "UNKNOWN"
        else -> "STATE_$state"
    }
}
