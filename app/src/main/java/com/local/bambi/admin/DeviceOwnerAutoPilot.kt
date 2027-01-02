package com.local.bambi.admin

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.local.bambi.R

/**
 * 设备所有者「一键自动激活」的推进器：由无障碍服务驱动，模拟用户点击，走完
 * 开发者选项 / 无线调试 / 配对码 / dpm 激活全套流程。
 *
 * 触发方式：[com.local.bambi.ui.SettingsAntiUninstall] 的「一键自动激活」按钮 → [start]；
 * 之后无障碍服务每次收到事件以及 600ms 轮询时调用 [tick] 推进一步，直到 DONE / FAILED。
 *
 * 界面识别用文本关键词（中 / 英 / 日），优先 tap（手势点按）而不是 ACTION_CLICK，
 * 这样即使目标 TextView 本身不可点、由父容器处理点击也能生效。
 *
 * ⚠️ 这是对系统设置界面的自动化操作，靠的是「无障碍服务」的读取 + 手势能力；
 * 不同 ROM 的设置页面结构/文案不同，路径识别可能需要按机型调整。
 */
object DeviceOwnerAutoPilot {

    private const val TAG = "AutoPilot"
    private const val MAX_NODES = 2500

    private val WIRELESS_LABELS = listOf(
        "无线调试", "Wireless debugging", "ワイヤレスデバッグ",
        // 繁体中文（台湾 / 香港）与韩文（三星）
        "無線偵錯", "無線除錯", "무선 디버깅",
        // 葡萄牙语（巴西 / 葡萄牙）、西语、法语、德语、意语、俄语、土耳其语、印尼语、越南语、阿拉伯语、印地语
        "Depuração por Wi-Fi", "Depuração sem fio", "Depuração sem fios", "Depuración inalámbrica",
        "Débogage sans fil", "Drahtloses Debugging", "Debug wireless",
        "Отладка по Wi-Fi", "Отладка по беспроводной сети", "Kablosuz hata ayıklama",
        "Debugging nirkabel", "Gỡ lỗi không dây", "تنقيح لاسلكي", "वायरलेस डिबगिंग",
    )
    private val PAIR_LABELS = listOf(
        "使用配对码配对设备", "Pair device with pairing code", "ペアリングコードでデバイスをペア設定",
        // vivo / iQOO OriginOS 的文案是「输入配对码配对设备」
        "输入配对码配对设备",
        "使用配對碼配對裝置", "使用配對碼配對設備", "페어링 코드로 기기 페어링",
        "código de pareamento", "código de emparelhamento", "código de emparejamiento",
        "code d'association", "Kopplungscode", "codice di abbinamento",
        "кода сопряжения", "eşleştirme koduyla", "kode pairing", "mã ghép nối",
        "رمز الإقران", "पेयरिंग कोड",
    )
    /** 部分 HyperOS / Redmi 机型：无线调试需要先开 USB 调试（否则开关不可用）。 */
    private val USB_DEBUG_LABELS = listOf(
        "USB调试", "USB 调试", "USB debugging", "USBデバッグ",
        "USB 偵錯", "USB偵錯", "USB 디버깅",
        "Depuração USB", "Depuración USB", "Débogage USB", "USB-Debugging", "Debug USB",
        "Отладка по USB", "USB hata ayıklama", "Debugging USB", "Gỡ lỗi USB",
        "تصحيح أخطاء USB", "USB डिबगिंग",
    )
    /** 小米/Redmi HyperOS 的第二个开关：USB调试（安全设置），允许通过 ADB 修改权限/模拟点击等。 */
    private val USB_DEBUG_SECURITY_LABELS = listOf(
        "USB调试（安全设置）", "USB 调试（安全设置）", "USB调试(安全设置)", "USB 调试(安全设置)",
        "USB debugging (Security settings)", "USB debugging (security settings)",
        "USBデバッグ（セキュリティ設定）", "USBデバッグ(セキュリティ設定)",
        "USB 偵錯（安全性設定）", "USB 偵錯 (安全性設定)", "USB 디버깅(보안 설정)",
    )
    private val BUILD_LABELS = listOf(
        "版本号", "Build number", "ビルド番号",
        "OS 版本", "OS版本", "OS version",
        "HyperOS 版本", "HyperOS版本", "HyperOS version",
        "MIUI版本", "MIUI 版本", "MIUI version",
        "版本號碼", "軟體版本號碼", "軟體版本", "빌드 번호",
        "Número da versão", "Número de compilação", "Número de compilación",
        "Numéro de build", "Build-Nummer", "Numero build", "Номер сборки",
        "Yapı numarası", "Nomor build", "Số bản dựng", "رقم الإصدار", "बिल्ड नंबर",
    )
    private val SPECS_LABELS = listOf(
        "全部参数与信息", "All specs", "すべての仕様", "所有規格", "모든 사양",
        "Todas as especificações", "Todas las especificaciones", "Toutes les spécifications",
        "Alle Spezifikationen", "Tutte le specifiche", "Все характеристики",
        "Tüm özellikler", "Semua spesifikasi", "Tất cả thông số kỹ thuật", "جميع المواصفات",
    )
    private val DEV_TOP_LABELS = listOf(
        "开启开发者选项", "Enable developer options", "開発者オプションを有効",
        "開啟開發人員選項", "개발자 옵션 사용 설정",
        "Ativar opções do desenvolvedor", "Ativar opções de programador",
        "Habilitar opciones de desarrollador", "Activer les options pour les développeurs",
        "Entwickleroptionen aktivieren", "Attiva opzioni sviluppatore",
        "Включить параметры разработчика", "Geliştirici seçeneklerini etkinleştir",
        "Aktifkan opsi pengembang", "Bật tùy chọn nhà phát triển",
        "تمكين خيارات المطور", "डेवलपर विकल्प सक्षम करें",
    )
    private val WIRELESS_MARKERS = listOf(
        "IP 地址", "IP address", "IP アドレス", "IP 位址", "IP 주소",
        "Endereço IP", "Dirección IP", "Adresse IP", "IP-Adresse", "Indirizzo IP",
        "IP-адрес", "IP adresi", "Alamat IP", "Địa chỉ IP", "عنوان IP",
    )
    private val ALLOW_LABELS = listOf(
        "允许", "Allow", "許可", "确定", "OK", "好的", "开启", "打开",
        "允許", "確定", "허용", "확인",
        "Permitir", "Aceptar", "Autoriser", "Zulassen", "Consenti", "Разрешить",
        "İzin ver", "Izinkan", "Cho phép", "السماح", "अनुमति दें", "Ativar", "Sim",
    )
    private val DENY_HINTS = listOf(
        "不允许", "不", "Don't", "Do not", "Deny", "しない", "キャンセル", "Cancel",
        "不允許", "不要", "拒絕", "취소", "허용 안 함",
        "Não permitir", "No permitir", "Ne pas autoriser", "Nicht zulassen",
        "Non consentire", "Запретить", "İzin verme", "Jangan izinkan",
        "Không cho phép", "عدم السماح", "अनुमति न दें",
        "Cancelar", "Annuler", "Abbrechen", "Annulla", "Отмена",
        "İptal", "Batal", "Hủy", "إلغاء", "रद्द करें", "Não", "Nicht", "Non",
    )

    var running by mutableStateOf(false)
        private set
    internal var stage by mutableStateOf(AutoPilotStage.IDLE)
        private set
    var detail by mutableStateOf("")
        private set

    private const val DIAG_PREFS = "bambi_autopilot_diag"
    private const val KEY_LAST_FAIL = "last_fail"
    private const val KEY_LAST_FAIL_AT = "last_fail_at"
    private const val KEY_LAST_FAIL_STAGE = "last_fail_stage"

    private var app: Context? = null
    private val handler = Handler(Looper.getMainLooper())
    /** 阶段/计数器/超时/失败码都在这个纯状态机里（JVM 单测覆盖）；这里只保留 Android 薄层。 */
    private val machine = AutoPilotMachine()
    private var busy = false
    /** 手动配对兜底：不依赖系统界面文案，只等用户在系统的配对码页面显示出 6 位码。 */
    private var manualMode = false
    /** 已佩戴状态下切换 DO/PO：配对完成后才释放旧身份，再在同一条 ADB 连接上设置新身份。 */
    @Volatile
    private var switchingFlow = false
    /** 手动填写的配对地址 / 连接地址（「IP:端口」）；空 = 走 mDNS 自动发现。 */
    private var pendingPairAddress: String? = null
    private var pendingConnectAddress: String? = null
    /** 用户在“检测到私密空间”弹窗里明确选择强制标准模式后的单次授权。 */
    @Volatile
    private var forceDoDespitePrivateSpace = false

    /**
     * 独立于无障碍 tick 的看门狗：tick 只会在无障碍服务活着时跑。
     * 如果服务被系统杀掉/断开（小米切到设置再回来时常见），或配对/激活线程卡住，running 会永远
     * 停在 true，界面一直显示「正在佩戴…」。看门狗在主线程每秒检查一次并超时收尾。
     */
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.elapsedRealtime()
            when (val d = machine.watchdog(
                now = now,
                manual = manualMode,
                accessibilityConnected = com.local.bambi.immersive.BambiAccessibilityService.connected,
            )) {
                AutoPilotWatchdogDecision.Idle -> return
                is AutoPilotWatchdogDecision.Fail -> {
                    fail(d.message, d.stageCode)
                    return
                }
                AutoPilotWatchdogDecision.Continue -> handler.postDelayed(this, 1_000L)
            }
        }
    }

    private fun armWatchdog() {
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, 1_000L)
    }

    /** 把纯状态机的阶段/运行标记同步到 Compose 可观察属性和本地 busy。 */
    private fun sync() {
        running = machine.running
        stage = machine.stage
        busy = machine.busy
    }

    /** 关闭「防卸载」/ 重置状态时清掉上一次的提示。 */
    fun reset() {
        handler.removeCallbacks(watchdog)
        machine.reset()
        sync()
        detail = ""
        manualMode = false
        switchingFlow = false
        pendingPairAddress = null
        pendingConnectAddress = null
        forceDoDespitePrivateSpace = false
    }

    /** 用户点「一键自动激活」。无障碍服务已经开着的话，下一次 tick 就会开始推进。 */
    fun start(ctx: Context, forceDo: Boolean = false, switching: Boolean = false) {
        if (running) return
        forceDoDespitePrivateSpace = forceDo
        switchingFlow = switching
        val c = ctx.applicationContext
        app = c
        detail = ""
        manualMode = false
        pendingPairAddress = null
        pendingConnectAddress = null
        com.local.bambi.immersive.ImmersivePrefs.prepareCollarMode(c)
        if (!androidVersionSupported()) {
            fail(com.local.bambi.i18n.L.s(R.string.au_auto_need_android11), ActivationStage.ANDROID_TOO_OLD)
            return
        }
        if (!hasWifi(c)) {
            fail(com.local.bambi.i18n.L.s(R.string.au_auto_need_wifi), ActivationStage.NO_WIFI)
            return
        }
        if (!switching && alreadyOwnerOrWrongMode(c)) return
        val dev = devOptionsEnabled(c)
        machine.beginAuto(dev, SystemClock.elapsedRealtime())
        sync()
        armWatchdog()
        Log.i(TAG, "start: devOptionsEnabled=$dev")
        if (dev) openDevOptions(c) else openDeviceInfo(c)
    }

    /**
     * 手动配对兜底：用户自己打开系统的无线调试 →「使用配对码配对设备」页面，
     * 这里只负责读 6 位配对码、后台配对与激活。用于未覆盖的 ROM / 语言 / 布局。
     */
    fun startManual(ctx: Context) {
        if (running) return
        val c = ctx.applicationContext
        app = c
        detail = ""
        manualMode = true
        switchingFlow = false
        pendingPairAddress = null
        pendingConnectAddress = null
        com.local.bambi.immersive.ImmersivePrefs.prepareCollarMode(c)
        if (!androidVersionSupported()) {
            fail(com.local.bambi.i18n.L.s(R.string.au_auto_need_android11), ActivationStage.ANDROID_TOO_OLD)
            return
        }
        if (!hasWifi(c)) {
            fail(com.local.bambi.i18n.L.s(R.string.au_auto_need_wifi), ActivationStage.NO_WIFI)
            return
        }
        if (alreadyOwnerOrWrongMode(c)) return
        machine.beginManual(SystemClock.elapsedRealtime())
        sync()
        armWatchdog()
        Log.i(TAG, "start manual pairing")
    }

    /**
     * 手动输入 6 位配对码（以及可选的配对/连接地址）：完全不走读屏 / 无障碍。
     *
     * 系统「使用配对码配对设备」弹窗必须保持打开（关闭或切走后端口与配对码会失效）。
     * 用户从弹窗抄下 6 位码和「IP 地址和端口」填进 [pairAddress]（只填端口也可；不填则 mDNS 自动发现端口），
     * 从无线调试主页抄下「IP 地址和端口」填进 [connectAddress]（同上）。
     * 地址里的主机一律改写为 `localhost`：adbd 就在本机，部分网络连不回自己的 Wi-Fi IP。
     * 配对、激活都由后台线程完成。
     */
    fun startWithCode(
        ctx: Context,
        rawCode: String,
        pairAddress: String = "",
        connectAddress: String = "",
    ) {
        if (running) return
        val c = ctx.applicationContext
        val code = rawCode.filter { it.isDigit() }
        app = c
        detail = ""
        manualMode = true
        switchingFlow = false
        pendingPairAddress = pairAddress.trim().ifBlank { null }
        pendingConnectAddress = connectAddress.trim().ifBlank { null }
        if (!androidVersionSupported()) {
            fail(com.local.bambi.i18n.L.s(R.string.au_auto_need_android11), ActivationStage.ANDROID_TOO_OLD)
            return
        }
        if (!hasWifi(c)) {
            fail(com.local.bambi.i18n.L.s(R.string.au_auto_need_wifi), ActivationStage.NO_WIFI)
            return
        }
        if (alreadyOwnerOrWrongMode(c)) return
        if (code.length != 6) {
            fail("BAMBI_PAIR_BAD_CODE", ActivationStage.PAIR_BAD_CODE)
            return
        }
        if (pendingPairAddress != null) {
            val ep = AdbEndpointPolicy.parse(pendingPairAddress)
            if (ep == null) {
                fail("BAMBI_PAIR_BAD_ADDRESS", ActivationStage.PAIR_BAD_ADDRESS)
                return
            }
            pendingPairAddress = AdbEndpointPolicy.format(AdbEndpointPolicy.loopback(ep.port))
        }
        if (pendingConnectAddress != null) {
            val ep = AdbEndpointPolicy.parse(pendingConnectAddress)
            if (ep == null) {
                fail("BAMBI_CONNECT_BAD_ADDRESS", ActivationStage.CONNECT_BAD_ADDRESS)
                return
            }
            pendingConnectAddress = AdbEndpointPolicy.format(AdbEndpointPolicy.loopback(ep.port))
        }
        com.local.bambi.immersive.ImmersivePrefs.prepareCollarMode(c)
        machine.beginCode(SystemClock.elapsedRealtime())
        sync()
        armWatchdog()
        Log.i(TAG, "manual code start")
        Thread {
            val pair = WirelessAdb.pair(c, code, pendingPairAddress)
            if (pair.isFailure) {
                handler.post { failFrom(pair.exceptionOrNull(), ActivationStage.PAIR_ERROR, "pair failed") }
                return@Thread
            }
            handler.post {
                machine.enterActivating()
                sync()
            }
            Thread.sleep(700L)
            val forceDo = forceDoDespitePrivateSpace
            forceDoDespitePrivateSpace = false
            val act = WirelessAdb.activate(c, DeviceOwner.modePref(c), forceDo, pendingConnectAddress)
            if (act.isFailure) {
                handler.post { failFrom(act.exceptionOrNull(), ActivationStage.ACTIVATE_ERROR, "activate failed") }
            } else {
                handler.post { done() }
            }
        }.start()
    }

    /**
     * 可选备用通道：用已经运行并已授权的 Shizuku 执行同一套激活/切换脚本。
     * 不打开开发者选项、不自动配对、不依赖无障碍；Shizuku 自己仍需要用户先启动。
     * 不会自动选择这条路径——只由 UI 上用户手动点「用 Shizuku 尝试」触发。
     */
    fun startShizuku(ctx: Context, switching: Boolean = false) {
        if (running) return
        forceDoDespitePrivateSpace = false
        switchingFlow = switching
        val c = ctx.applicationContext
        app = c
        detail = ""
        manualMode = false
        pendingPairAddress = null
        pendingConnectAddress = null
        com.local.bambi.immersive.ImmersivePrefs.prepareCollarMode(c)
        if (!androidVersionSupported()) {
            fail(com.local.bambi.i18n.L.s(R.string.au_auto_need_android11), ActivationStage.ANDROID_TOO_OLD)
            return
        }
        if (!ShizukuShell.isBinderAlive()) {
            fail("Shizuku 未运行；请先安装并启动 Shizuku，再回来重试", ActivationStage.SHIZUKU_NOT_RUNNING)
            return
        }
        if (!ShizukuShell.hasPermission()) {
            fail("Shizuku 未授权本应用；请在 Shizuku 弹窗里允许后重试", ActivationStage.SHIZUKU_NO_PERMISSION)
            return
        }
        if (!switching && alreadyOwnerOrWrongMode(c)) return
        val oldMode = if (switching) {
            when (DeviceOwner.ownerState(c)) {
                DeviceOwner.OwnerState.DO -> DeviceOwner.AdminMode.DO
                DeviceOwner.OwnerState.PO -> DeviceOwner.AdminMode.PO
                else -> null
            }
        } else null
        if (switching && oldMode == null) {
            fail("Shizuku 切换：当前没有项圈管理员身份", ActivationStage.SWITCH_NOT_OWNER)
            return
        }
        // 佩戴中点「用 Shizuku 尝试切换」时没有先走模式确认框，modePref 可能仍是旧模式。
        // 两种管理员身份互斥，切换目标必须是当前身份的另一面；同时写入目标模式供 activate()/最终核验使用。
        val targetMode = if (switching) {
            when (oldMode!!) {
                DeviceOwner.AdminMode.DO -> DeviceOwner.AdminMode.PO
                DeviceOwner.AdminMode.PO -> DeviceOwner.AdminMode.DO
            }.also { DeviceOwner.setModePref(c, it) }
        } else DeviceOwner.modePref(c)
        machine.beginShizuku(SystemClock.elapsedRealtime())
        sync()
        armWatchdog()
        Log.i(TAG, "shizuku start switching=$switching oldMode=$oldMode targetMode=$targetMode")
        Thread {
            val act = WirelessAdb.activate(
                ctx = c,
                mode = targetMode,
                allowPrivateSpaceRemoval = false,
                rawConnectAddress = null,
                beforeSetOwner = if (switchingFlow) {
                    {
                        val cur = DeviceOwner.ownerState(c)
                        if (cur != DeviceOwner.OwnerState.DO && cur != DeviceOwner.OwnerState.PO) {
                            throw ActivationFailure(ActivationStage.SWITCH_NOT_OWNER, "BAMBI_SWITCH_NOT_OWNER")
                        }
                        if (!DeviceOwner.release(c)) {
                            throw ActivationFailure(ActivationStage.SWITCH_RELEASE_FAILED, "BAMBI_SWITCH_RELEASE_FAILED")
                        }
                    }
                } else null,
                fallbackMode = oldMode,
                external = ShizukuShell.activationShell(c),
            )
            if (act.isFailure) {
                handler.post { failFrom(act.exceptionOrNull(), ActivationStage.ACTIVATE_ERROR, "activate failed") }
            } else {
                handler.post { done() }
            }
        }.start()
    }

    /**
     * 已经是某个管理员身份时：和本次选中的模式相同就完成，不同就报错；
     * 两种模式不能同时存在；戴着切换走 [start] 的 switching=true：
     * 配对完成后才释放旧身份并立刻设置新身份，不经过关闭阶梯。
     */
    private fun alreadyOwnerOrWrongMode(c: android.content.Context): Boolean {
        val current = when (DeviceOwner.ownerState(c)) {
            DeviceOwner.OwnerState.DO -> DeviceOwner.AdminMode.DO
            DeviceOwner.OwnerState.PO -> DeviceOwner.AdminMode.PO
            else -> return false
        }
        if (current == DeviceOwner.modePref(c)) {
            done()
        } else {
            fail(com.local.bambi.i18n.L.s(R.string.au_mode_mismatch), ActivationStage.MODE_MISMATCH)
        }
        return true
    }

    private fun done() {
        val c = app ?: run {
            fail("app context missing", ActivationStage.APP_CONTEXT_MISSING)
            return
        }
        // 最终核验 1：Owner 身份必须与选定模式一致，且是严格三态查询确认的。
        val want = when (DeviceOwner.modePref(c)) {
            DeviceOwner.AdminMode.DO -> DeviceOwner.OwnerState.DO
            DeviceOwner.AdminMode.PO -> DeviceOwner.OwnerState.PO
        }
        val actual = DeviceOwner.ownerState(c)
        if (actual != want) {
            fail("最终核验失败：Owner 身份不符（期望 $want，实际 $actual）", ActivationStage.DONE_OWNER_MISMATCH)
            return
        }
        // 自动激活过程中若档位/课程被改掉，落锁前再兜回可佩戴状态
        runCatching { com.local.bambi.immersive.ImmersivePrefs.prepareCollarMode(c) }
        // 最终核验 2：防卸载必须真的设置成功，失败/未知都不能报 DONE。
        if (!DeviceOwner.setUninstallBlocked(c, true)) {
            fail("最终核验失败：开启防卸载失败", ActivationStage.DONE_UNINSTALL_BLOCK_FAILED)
            return
        }
        // 最终核验 3：重新读取系统状态，确认确实处于佩戴态。
        if (DeviceOwner.isWearingVerified(c) != true) {
            fail("最终核验失败：防卸载未生效或状态未知", ActivationStage.DONE_NOT_WEARING)
            return
        }

        handler.removeCallbacks(watchdog)
        machine.doneState()
        sync()
        switchingFlow = false
        detail = ""
        pendingPairAddress = null
        pendingConnectAddress = null
        // 把 App 拉回前台，让用户看到结果。后台启动可能被系统拦；失败也不影响已完成的激活。
        runCatching {
            c.startActivity(
                Intent(c, com.local.bambi.ui.MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
    }

    private fun fail(msg: String, stageCode: String = ActivationStage.UNKNOWN) {
        handler.removeCallbacks(watchdog)
        machine.failState()
        sync()
        switchingFlow = false
        detail = msg
        Log.w(TAG, "failed: $msg")
        // 把最近一次失败的原文落盘：诊断页导出时能带出去（界面仍只显示一句用户可读的提示）。
        app?.let { c ->
            runCatching {
                val now = System.currentTimeMillis()
                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(java.util.Date(now))
                c.getSharedPreferences(DIAG_PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_LAST_FAIL, msg.take(6000))
                    .putLong(KEY_LAST_FAIL_AT, now)
                    .putString(KEY_LAST_FAIL_STAGE, stageCode)
                    .apply()
                val f = java.io.File(c.getExternalFilesDir(null), "last-activation.txt")
                f.parentFile?.mkdirs()
                f.writeText(
                    "time: $stamp\n" +
                        "modePref: ${DeviceOwner.modePref(c)}\n" +
                        "stage: FAILED\n" +
                        "failureStage: $stageCode\n" +
                        "manualMode: $manualMode\n" +
                        "pairTarget: ${WirelessAdb.lastPairTarget}\n" +
                        "connectTarget: ${WirelessAdb.lastConnectTarget}\n" +
                        "manualPairAddress: ${pendingPairAddress ?: ""}\n" +
                        "manualConnectAddress: ${pendingConnectAddress ?: ""}\n" +
                        "detail:\n${msg.take(6000)}\n"
                )
            }
        }
        // 失败时把 App 拉回前台，让用户看到失败原因与手动配对引导（尤其是导航还在系统设置里失败时）。
        val c = app
        if (c != null) {
            runCatching {
                c.startActivity(
                    Intent(c, com.local.bambi.ui.MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }
        }
    }

    /** 当前这次流程是否由用户手动打开配对码页面（失败时不再重复弹手动引导）。 */
    fun isManualMode(): Boolean = manualMode

    /** 最近一次自动/手动激活失败的原文（已截断）；诊断导出用。 */
    fun lastFailure(ctx: Context): String? =
        ctx.getSharedPreferences(DIAG_PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_FAIL, null)

    fun lastFailureAt(ctx: Context): Long =
        ctx.getSharedPreferences(DIAG_PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_FAIL_AT, 0L)

    /** 最近一次激活失败的稳定阶段码（诊断/兼容性矩阵用；无失败为 null）。 */
    fun lastFailureStage(ctx: Context): String? =
        ctx.getSharedPreferences(DIAG_PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_FAIL_STAGE, null)

    private fun failFrom(t: Throwable?, fallbackStage: String, fallbackMsg: String) {
        val f = t as? ActivationFailure
        fail(t?.message ?: fallbackMsg, f?.stage ?: fallbackStage)
    }

    private fun hasWifi(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        val n = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(n) ?: return@runCatching false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }.getOrDefault(false)

    /** 界面预检：无线调试必须走 Wi-Fi / 以太网；没连就先提示，不再往下走无障碍指引。 */
    fun hasWifiForAuto(ctx: Context): Boolean = hasWifi(ctx.applicationContext)

    /** 无线调试是 Android 11（API 30）才有的功能；更老的系统只能走电脑 adb。 */
    fun androidVersionSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    private fun devOptionsEnabled(ctx: Context): Boolean = runCatching {
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
    }.getOrDefault(false)

    private fun openDevOptions(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            machine.markOpened(SystemClock.elapsedRealtime())
        }
    }

    private fun openDeviceInfo(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            machine.markOpened(SystemClock.elapsedRealtime())
        }
    }

    /** 无障碍服务事件 / 轮询里调用；按当前屏幕内容推进一步。 */
    fun tick(service: AccessibilityService) {
        val c = app ?: return
        val now = SystemClock.elapsedRealtime()
        when (machine.gate(now, manualMode)) {
            AutoPilotGate.SKIP -> return
            AutoPilotGate.TIMEOUT -> {
                fail("timeout", machine.timeoutStage())
                return
            }
            AutoPilotGate.RUN -> Unit
        }
        if (!switchingFlow && alreadyOwnerOrWrongMode(c)) return
        // 个别 ROM（HyperOS）上 getRootInActiveWindow 在切换窗口后会返回 null；
        // 退回遍历交互窗口（需要 flagRetrieveInteractiveWindows）。
        val root = runCatching { service.rootInActiveWindow }.getOrNull()
            ?: runCatching {
                service.windows.firstOrNull { it.isActive || it.isFocused }?.root
            }.getOrNull()
            ?: runCatching {
                service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.root
            }.getOrNull()
        if (root == null) {
            if (machine.shouldLogRootNull(now)) {
                val wins = runCatching {
                    service.windows.map { "type=${it.type} active=${it.isActive} focused=${it.isFocused} title=${it.title}" }
                }.getOrNull()
                Log.i(TAG, "root null; windows=$wins")
            }
            return
        }
        // 自己在前台时不要碰自己的界面；但也不能默默空等（系统可能把设置页的启动拦掉，
        // 或玩家退回来了）—— 隔 1.2 秒重新打开对应设置页。
        val rootPkg = runCatching { root.packageName?.toString() }.getOrNull()
        if (rootPkg == c.packageName) {
            when (machine.onOwnWindow(now)) {
                AutoPilotOwnWindowDecision.OpenDevOptions -> {
                    sync()
                    openDevOptions(c)
                }
                AutoPilotOwnWindowDecision.OpenDeviceInfo -> {
                    sync()
                    openDeviceInfo(c)
                }
                AutoPilotOwnWindowDecision.Cooldown, AutoPilotOwnWindowDecision.None -> Unit
            }
            sync()
            return
        }
        // 只对设置/安全/权限相关的窗口动手；别的 App 刚好弹了个“允许”不能误点。
        if (!isTrustedAutomationWindow(rootPkg)) return
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collect(root, nodes, 0)

        // 先把屏幕上显示的端口记下来（配对弹窗 / 无线调试主页），后面配对与连接都走环回。
        rememberScreenEndpoints(nodes)

        val ui = screenUi(service, nodes)
        val effect = when (machine.stage) {
            AutoPilotStage.DEV_WAIT -> machine.stepDevWait(ui, now)
            AutoPilotStage.DEV_LIST -> machine.stepDevList(ui, now)
            AutoPilotStage.WIRELESS_PAGE -> machine.stepWirelessPage(ui, now)
            AutoPilotStage.PAIRING_WAIT -> machine.stepPairingWait(ui, now)
            else -> AutoPilotEffect.None
        }
        sync()
        handleEffect(effect, c, service)
    }

    /** 把 Android 节点/手势操作的薄层适配器交给纯状态机。 */
    private fun screenUi(
        service: AccessibilityService,
        nodes: List<AccessibilityNodeInfo>,
    ): AutoPilotUi<AccessibilityNodeInfo> = object : AutoPilotUi<AccessibilityNodeInfo> {
        override fun allowButton(): AccessibilityNodeInfo? = findAllowButton(nodes)
        override fun wirelessEntry(): AccessibilityNodeInfo? = findByAny(nodes, WIRELESS_LABELS)
        override fun pairEntry(): AccessibilityNodeInfo? = findByAny(nodes, PAIR_LABELS)
        override fun wirelessMarker(): AccessibilityNodeInfo? = findByAny(nodes, WIRELESS_MARKERS)
        override fun buildLabel(): AccessibilityNodeInfo? = findByAny(nodes, BUILD_LABELS)
        override fun specsLabel(): AccessibilityNodeInfo? = findByAny(nodes, SPECS_LABELS)
        override fun devTopLabel(): AccessibilityNodeInfo? = findByAny(nodes, DEV_TOP_LABELS)
        override fun usbDebugToggle(): AutoPilotToggle<AccessibilityNodeInfo>? =
            toggleFor(findByExact(nodes, USB_DEBUG_LABELS), nodes)
        override fun usbSecurityToggle(): AutoPilotToggle<AccessibilityNodeInfo>? =
            toggleFor(findByExact(nodes, USB_DEBUG_SECURITY_LABELS), nodes)
        override fun firstSwitch(): AutoPilotToggle<AccessibilityNodeInfo>? {
            val sw = findSwitch(nodes) ?: return null
            return AutoPilotToggle(sw, sw.isChecked)
        }
        override fun pairingCode(): String? = findPairingCode(nodes)
        override fun signature(): String = screenSig(nodes)
        override fun tap(node: AccessibilityNodeInfo, atStage: AutoPilotStage) {
            Log.i(TAG, "tap stage=$atStage text=${nodeTexts(node).joinToString("|").take(40)}")
            if (!GestureDriver.tap(service, node)) {
                Log.w(TAG, "tap not accepted stage=$atStage")
            }
        }
        override fun scroll(forward: Boolean): Boolean =
            if (forward) scrollForward(service, nodes) else scrollBackward(service, nodes)
        override fun logInfo(message: String) { Log.i(TAG, message) }
    }

    private fun toggleFor(
        label: AccessibilityNodeInfo?,
        nodes: List<AccessibilityNodeInfo>,
    ): AutoPilotToggle<AccessibilityNodeInfo>? {
        if (label == null) return null
        val sw = switchFor(label, nodes) ?: return null
        return AutoPilotToggle(sw, sw.isChecked)
    }

    /** 执行状态机返回的后续动作（打开设置页 / 启动后台线程 / 报失败）。 */
    private fun handleEffect(
        effect: AutoPilotEffect,
        ctx: Context,
        service: AccessibilityService,
    ) {
        when (effect) {
            AutoPilotEffect.None -> Unit
            is AutoPilotEffect.OpenDevOptions -> {
                if (effect.delayMs > 0L) {
                    handler.postDelayed({ openDevOptions(ctx) }, effect.delayMs)
                } else {
                    openDevOptions(ctx)
                }
            }
            is AutoPilotEffect.OpenDeviceInfo -> {
                if (effect.delayMs > 0L) {
                    handler.postDelayed({ openDeviceInfo(ctx) }, effect.delayMs)
                } else {
                    openDeviceInfo(ctx)
                }
            }
            is AutoPilotEffect.StartPairing -> startPairingThread(ctx, service, effect.code)
            is AutoPilotEffect.Fail -> fail(effect.message, effect.stageCode)
        }
    }

    /** 读到配对码后：后台配对、成功则切到激活阶段（并关掉弹窗）、再激活。 */
    private fun startPairingThread(
        ctx: Context,
        service: AccessibilityService,
        code: String,
    ) {
        Thread {
            val pair = WirelessAdb.pair(ctx, code, pendingPairAddress)
            if (pair.isFailure) {
                handler.post { failFrom(pair.exceptionOrNull(), ActivationStage.PAIR_ERROR, "pair failed") }
                return@Thread
            }
            handler.post {
                machine.enterActivating()
                sync()
                // 关掉配对码弹窗，回到无线调试页
                runCatching { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
            }
            Thread.sleep(700L)
            refreshConnectEndpoint(service)
            val forceDo = forceDoDespitePrivateSpace
            forceDoDespitePrivateSpace = false
            val fallbackMode = if (switchingFlow) {
                when (DeviceOwner.ownerState(ctx)) {
                    DeviceOwner.OwnerState.DO -> DeviceOwner.AdminMode.DO
                    DeviceOwner.OwnerState.PO -> DeviceOwner.AdminMode.PO
                    else -> null
                }
            } else null
            val act = WirelessAdb.activate(
                ctx, DeviceOwner.modePref(ctx), forceDo, pendingConnectAddress,
                beforeSetOwner = if (switchingFlow) {
                    {
                        if (DeviceOwner.ownerState(ctx) != DeviceOwner.OwnerState.DO &&
                            DeviceOwner.ownerState(ctx) != DeviceOwner.OwnerState.PO
                        ) throw ActivationFailure(ActivationStage.SWITCH_NOT_OWNER, "BAMBI_SWITCH_NOT_OWNER")
                        // 配对/连接/检查都完成后才在这里释放旧身份，紧接着设置新身份。
                        if (!DeviceOwner.release(ctx)) throw ActivationFailure(ActivationStage.SWITCH_RELEASE_FAILED, "BAMBI_SWITCH_RELEASE_FAILED")
                    }
                } else null,
                fallbackMode = fallbackMode,
            )
            if (act.isFailure) {
                handler.post { failFrom(act.exceptionOrNull(), ActivationStage.ACTIVATE_ERROR, "activate failed") }
            } else {
                handler.post { done() }
            }
        }.start()
    }

    // ---------------- 节点查找 / 操作 ----------------

    private fun collect(node: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (depth > 40 || out.size >= MAX_NODES) return
        out.add(node)
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            collect(child, out, depth + 1)
        }
    }

    private fun nodeTexts(n: AccessibilityNodeInfo): List<String> =
        listOfNotNull(
            n.text?.toString(),
            n.contentDescription?.toString(),
        )

    private fun findByAny(
        nodes: List<AccessibilityNodeInfo>,
        labels: List<String>,
    ): AccessibilityNodeInfo? {
        // 先只看用户可见且在屏幕内的节点；RecyclerView 里可能有看不见/边界在屏幕外的缓存节点，
        // 点到它上面不会有任何反应（曾出现「点了无线调试没进去、随后一直往下拉」）。
        for (requireVisible in listOf(true, false)) {
            for (n in nodes) {
                if (requireVisible && !n.isVisibleToUser) continue
                if (!onScreen(n)) continue
                for (t in nodeTexts(n)) {
                    if (t.isBlank()) continue
                    if (labels.any { t.contains(it, ignoreCase = true) }) return n
                }
            }
        }
        return null
    }

    private fun findAllowButton(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        // 先找可点击的按钮节点，再退到任意节点（按钮文字可能挂在子节点上，由父节点处理点击）
        for (clickableOnly in listOf(true, false)) {
            for (n in nodes) {
                if (!n.isVisibleToUser) continue
                if (clickableOnly && !n.isClickable) continue
                for (raw in nodeTexts(n)) {
                    if (AutoPilotPolicy.isAllowLabel(raw, ALLOW_LABELS, DENY_HINTS)) return n
                }
            }
        }
        return null
    }

    private fun findByExact(
        nodes: List<AccessibilityNodeInfo>,
        labels: List<String>,
    ): AccessibilityNodeInfo? {
        for (requireVisible in listOf(true, false)) {
            for (n in nodes) {
                if (requireVisible && !n.isVisibleToUser) continue
                if (!onScreen(n)) continue
                for (t in nodeTexts(n)) {
                    val s = t.trim()
                    if (s.isNotEmpty() && labels.any { s.equals(it, ignoreCase = true) }) return n
                }
            }
        }
        return null
    }

    /** 找到标题节点同一行/祖先的 checkable 开关，用来读 USB 调试当前开关状态。 */
    private fun switchFor(labelNode: AccessibilityNodeInfo, nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = labelNode
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur.isCheckable) return cur
            cur = runCatching { cur.parent }.getOrNull()
            depth++
        }
        val r = Rect()
        runCatching { labelNode.getBoundsInScreen(r) }
        if (r.width() <= 0 || r.height() <= 0) return null
        return nodes.firstOrNull { n ->
            if (!n.isCheckable || !n.isVisibleToUser || !onScreen(n)) return@firstOrNull false
            val q = Rect()
            runCatching { n.getBoundsInScreen(q) }.isSuccess &&
                q.top < r.bottom && q.bottom > r.top && q.left < r.right && q.right > r.left
        }
    }

    private fun findSwitch(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? =
        nodes.firstOrNull { it.isCheckable && it.isVisibleToUser && onScreen(it) }

    private fun findPairingCode(nodes: List<AccessibilityNodeInfo>): String? {
        for (n in nodes) {
            if (!n.isVisibleToUser) continue
            for (t in nodeTexts(n)) {
                AutoPilotPolicy.pairingCodeFromText(t)?.let { return it }
            }
        }
        return null
    }

    /**
     * 从当前屏幕可见文字里找无线调试显示的「IP:端口」的端口。
     * 先看对用户可见的节点，找不到再退到整棵树（滚动后行可能被标成不可见）。
     */
    private fun endpointPortFromNodes(nodes: List<AccessibilityNodeInfo>): Int? {
        for (requireVisible in listOf(true, false)) {
            for (n in nodes) {
                if (requireVisible && !n.isVisibleToUser) continue
                for (t in nodeTexts(n)) {
                    AdbEndpointPolicy.portFromText(t)?.let { return it }
                }
            }
        }
        return null
    }

    /**
     * 把屏幕上显示的端口记成环回端点（不走 mDNS，丢广播的网络也能工作）：
     *   - 配对码弹窗（读到 6 位配对码）→ 配对端口；
     *   - 无线调试主页（有主开关、没有配对码）→ 连接端口。
     * 两者端口不同，不能混用；没有主开关时（配对弹窗）绝不写连接端口。
     */
    private fun rememberScreenEndpoints(nodes: List<AccessibilityNodeInfo>) {
        if (machine.stage != AutoPilotStage.WIRELESS_PAGE && machine.stage != AutoPilotStage.PAIRING_WAIT) return
        val port = endpointPortFromNodes(nodes) ?: return
        val target = AdbEndpointPolicy.format(AdbEndpointPolicy.loopback(port))
        if (findPairingCode(nodes) != null) {
            if (pendingPairAddress != target) {
                pendingPairAddress = target
                Log.i(TAG, "pair endpoint from screen: $target")
            }
        } else if (findSwitch(nodes) != null && pendingConnectAddress != target) {
            pendingConnectAddress = target
            Log.i(TAG, "connect endpoint from screen: $target")
        }
    }

    /**
     * 配对成功、按返回回到无线调试主页后，重新读一次连接端口（配对后端口可能刷新）。
     * 读不到就保留之前记下的值；仍然没有则交给 mDNS 端口 + 环回兜底。
     */
    private fun refreshConnectEndpoint(service: AccessibilityService) {
        runCatching {
            val root = service.rootInActiveWindow ?: return@runCatching
            val pkg = root.packageName?.toString()
            if (!isTrustedAutomationWindow(pkg)) return@runCatching
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            collect(root, nodes, 0)
            // 配对弹窗还开着（返回没生效）：端口是配对端口，不能当连接端口。
            if (findPairingCode(nodes) != null) return@runCatching
            // 确认回到了无线调试主页：有主开关，或页面标题还在（页面被滚下去时开关可能不可见）。
            // 不是主页（例如退到了开发者选项）就不动，保留之前记下的值。
            val onWirelessPage = findSwitch(nodes) != null ||
                findByAny(nodes, WIRELESS_LABELS) != null
            if (!onWirelessPage) return@runCatching
            val port = endpointPortFromNodes(nodes) ?: return@runCatching
            val target = AdbEndpointPolicy.format(AdbEndpointPolicy.loopback(port))
            pendingConnectAddress = target
            Log.i(TAG, "connect endpoint from wireless page: $target")
        }.onFailure { Log.w(TAG, "refresh connect endpoint failed: ${it.message}") }
    }

    /**
     * 只允许在系统设置/安全中心/权限弹窗这类窗口里做自动操作。
     * 覆盖 MIUI/HyperOS、AOSP、各家 Settings 的常见包名；其它 App 不动。
     */
    private fun isTrustedAutomationWindow(pkg: String?): Boolean {
        if (!AutoPilotPolicy.isTrustedAutomationWindow(pkg)) return false
        // 包名白名单之外再确认确实是系统应用，拒绝任何第三方仿冒/自装包。
        val ctx = app ?: return false
        return runCatching {
            val ai = ctx.packageManager.getApplicationInfo(pkg!!, 0)
            (ai.flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or
                android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        }.getOrDefault(false)
    }

    private fun onScreen(node: AccessibilityNodeInfo): Boolean {
        val r = Rect()
        runCatching { node.getBoundsInScreen(r) }
        val dm = Resources.getSystem().displayMetrics
        return r.width() > 0 && r.height() > 0 &&
            r.left < dm.widthPixels && r.right > 0 &&
            r.top < dm.heightPixels && r.bottom > 0
    }

    /** 当前可见内容的指纹：文字 + top 坐标；滚动前后相等 = 屏幕没有动（到底/到顶）。 */
    private fun screenSig(nodes: List<AccessibilityNodeInfo>): String {
        val sb = StringBuilder()
        for (n in nodes) {
            if (!n.isVisibleToUser || !onScreen(n)) continue
            for (t in nodeTexts(n)) {
                val s = t.trim()
                if (s.isEmpty()) continue
                val r = Rect()
                runCatching { n.getBoundsInScreen(r) }
                sb.append(s).append('@').append(r.top).append('|')
                break
            }
            if (sb.length > 1500) break
        }
        return sb.toString()
    }

    private fun scrollBackward(service: AccessibilityService, nodes: List<AccessibilityNodeInfo>): Boolean {
        return GestureDriver.swipe(service, nodes, forward = false)
    }

    private fun scrollForward(service: AccessibilityService, nodes: List<AccessibilityNodeInfo>): Boolean {
        return GestureDriver.swipe(service, nodes, forward = true)
    }
}
