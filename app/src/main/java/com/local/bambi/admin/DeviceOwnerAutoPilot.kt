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

    enum class Stage {
        IDLE,
        /** 在找「版本号」连点 7 次开启开发者选项 */
        DEV_WAIT,
        /** 在开发者选项页找「无线调试」 */
        DEV_LIST,
        /** 在无线调试页打开开关并点「使用配对码配对设备」 */
        WIRELESS_PAGE,
        /** 配对码弹窗已打开，等读取 6 位码 */
        PAIRING_WAIT,
        /** 后台配对中 */
        PAIRING,
        /** 后台激活中 */
        ACTIVATING,
        DONE,
        FAILED,
    }

    private const val TAG = "AutoPilot"
    private const val ACTION_GAP_MS = 650L
    private const val TIMEOUT_MS = 180_000L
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
    var stage by mutableStateOf(Stage.IDLE)
        private set
    var detail by mutableStateOf("")
        private set

    private const val DIAG_PREFS = "bambi_autopilot_diag"
    private const val KEY_LAST_FAIL = "last_fail"
    private const val KEY_LAST_FAIL_AT = "last_fail_at"
    private const val KEY_LAST_FAIL_STAGE = "last_fail_stage"

    private var app: Context? = null
    private val handler = Handler(Looper.getMainLooper())
    private var startedAt = 0L
    private var lastActionAt = 0L
    private var devTapCount = 0
    private var busy = false
    private var lastRootNullLogAt = 0L
    private var devResetLeft = 0
    private var usbDebugAttempts = 0
    private var usbSecurityAttempts = 0
    private var devForwardCount = 0
    private var wirelessScrollCount = 0
    private var lastOpenAt = 0L
    /** 上一次滑动手势之前的屏幕内容指纹 + 方向（-1 回退 / +1 下滑）；用于判断是否已经到顶/到底。 */
    private var lastSwipeSig: String? = null
    private var lastSwipeDir = 0
    private var disconnectedSince = 0L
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
            val limit = if (manualMode) 300_000L else TIMEOUT_MS
            if (now - startedAt > limit) {
                fail("timeout", timeoutStage())
                return
            }
            // 只有还依赖无障碍 tick 的阶段才检查服务连接；PAIRING/ACTIVATING 线程可独立完成。
            val needTick = stage == Stage.DEV_WAIT || stage == Stage.DEV_LIST ||
                stage == Stage.WIRELESS_PAGE || stage == Stage.PAIRING_WAIT
            if (needTick) {
                if (!com.local.bambi.immersive.BambiAccessibilityService.connected) {
                    if (disconnectedSince == 0L) disconnectedSince = now
                    if (now - disconnectedSince > 5_000L) {
                        fail("accessibility service disconnected", ActivationStage.A11Y_DISCONNECTED)
                        return
                    }
                } else {
                    disconnectedSince = 0L
                }
            }
            handler.postDelayed(this, 1_000L)
        }
    }

    private fun armWatchdog() {
        handler.removeCallbacks(watchdog)
        disconnectedSince = 0L
        handler.postDelayed(watchdog, 1_000L)
    }

    /** 关闭「防卸载」/ 重置状态时清掉上一次的提示。 */
    fun reset() {
        handler.removeCallbacks(watchdog)
        running = false
        busy = false
        stage = Stage.IDLE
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
        devTapCount = 0
        busy = false
        lastActionAt = 0L
        devResetLeft = 12
        usbDebugAttempts = 0
        usbSecurityAttempts = 0
        devForwardCount = 0
        wirelessScrollCount = 0
        lastOpenAt = 0L
        lastSwipeSig = null
        lastSwipeDir = 0
        startedAt = SystemClock.elapsedRealtime()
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
        running = true
        armWatchdog()
        val dev = devOptionsEnabled(c)
        Log.i(TAG, "start: devOptionsEnabled=$dev")
        if (dev) {
            stage = Stage.DEV_LIST
            openDevOptions(c)
        } else {
            stage = Stage.DEV_WAIT
            openDeviceInfo(c)
        }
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
        devTapCount = 0
        busy = false
        lastActionAt = 0L
        devResetLeft = 12
        usbDebugAttempts = 0
        usbSecurityAttempts = 0
        devForwardCount = 0
        wirelessScrollCount = 0
        lastOpenAt = 0L
        lastSwipeSig = null
        lastSwipeDir = 0
        startedAt = SystemClock.elapsedRealtime()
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
        running = true
        stage = Stage.PAIRING_WAIT
        armWatchdog()
        Log.i(TAG, "start manual pairing")
    }

    /**
     * 手动输入 6 位配对码（以及可选的配对/连接地址）：完全不走读屏 / 无障碍。
     *
     * 系统「使用配对码配对设备」弹窗必须保持打开（关闭或切走后端口与配对码会失效）。
     * 用户从弹窗抄下 6 位码和「IP 地址和端口」填进 [pairAddress]（不填则 mDNS 自动发现），
     * 从无线调试主页抄下「IP 地址和端口」填进 [connectAddress]（不填则 mDNS 自动发现）。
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
        startedAt = SystemClock.elapsedRealtime()
        manualMode = true
        switchingFlow = false
        busy = false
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
            val ep = WirelessAdb.parseEndpoint(pendingPairAddress)
            if (ep == null) {
                fail("BAMBI_PAIR_BAD_ADDRESS", ActivationStage.PAIR_BAD_ADDRESS)
                return
            }
            pendingPairAddress = "${ep.host}:${ep.port}"
        }
        if (pendingConnectAddress != null) {
            val ep = WirelessAdb.parseEndpoint(pendingConnectAddress)
            if (ep == null) {
                fail("BAMBI_CONNECT_BAD_ADDRESS", ActivationStage.CONNECT_BAD_ADDRESS)
                return
            }
            pendingConnectAddress = "${ep.host}:${ep.port}"
        }
        com.local.bambi.immersive.ImmersivePrefs.prepareCollarMode(c)
        running = true
        stage = Stage.PAIRING
        busy = true
        armWatchdog()
        lastActionAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "manual code start")
        Thread {
            val pair = WirelessAdb.pair(c, code, pendingPairAddress)
            if (pair.isFailure) {
                handler.post { failFrom(pair.exceptionOrNull(), ActivationStage.PAIR_ERROR, "pair failed") }
                return@Thread
            }
            handler.post { stage = Stage.ACTIVATING }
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
        devTapCount = 0
        busy = false
        lastActionAt = 0L
        devResetLeft = 12
        usbDebugAttempts = 0
        usbSecurityAttempts = 0
        devForwardCount = 0
        wirelessScrollCount = 0
        lastOpenAt = 0L
        lastSwipeSig = null
        lastSwipeDir = 0
        startedAt = SystemClock.elapsedRealtime()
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
        running = true
        stage = Stage.ACTIVATING
        busy = true
        armWatchdog()
        lastActionAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "shizuku start switching=$switching oldMode=$oldMode")
        Thread {
            val act = WirelessAdb.activate(
                ctx = c,
                mode = DeviceOwner.modePref(c),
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
                externalShell = { cmd -> ShizukuShell.exec(c, cmd) },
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
        running = false
        busy = false
        stage = Stage.DONE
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
        running = false
        busy = false
        stage = Stage.FAILED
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

    /** 超时也要分阶段：导航等待超时 / 等配对码超时 / 其它（配对/激活后台超时）。 */
    private fun timeoutStage(): String = when (stage) {
        Stage.DEV_WAIT, Stage.DEV_LIST, Stage.WIRELESS_PAGE -> ActivationStage.NAV_TIMEOUT
        Stage.PAIRING_WAIT -> ActivationStage.PAIRING_TIMEOUT
        else -> ActivationStage.TIMEOUT
    }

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
            lastOpenAt = SystemClock.elapsedRealtime()
        }
    }

    private fun openDeviceInfo(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            lastOpenAt = SystemClock.elapsedRealtime()
        }
    }

    /** 无障碍服务事件 / 轮询里调用；按当前屏幕内容推进一步。 */
    fun tick(service: AccessibilityService) {
        val c = app ?: return
        if (!running || busy) return
        if (stage == Stage.PAIRING || stage == Stage.ACTIVATING || stage == Stage.DONE) return
        val now = SystemClock.elapsedRealtime()
        val limit = if (manualMode) 300_000L else TIMEOUT_MS
        if (now - startedAt > limit) {
            fail("timeout", timeoutStage())
            return
        }
        if (now - lastActionAt < ACTION_GAP_MS) {
            return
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
            if (now - lastRootNullLogAt > 5000L) {
                lastRootNullLogAt = now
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
            if (now - lastOpenAt > 1200L) {
                when (stage) {
                    Stage.DEV_LIST, Stage.WIRELESS_PAGE -> {
                        stage = Stage.DEV_LIST
                        resetScanFeedback()
                        openDevOptions(c)
                    }
                    Stage.DEV_WAIT -> openDeviceInfo(c)
                    else -> Unit
                }
                lastActionAt = now
            }
            return
        }
        // 只对设置/安全/权限相关的窗口动手；别的 App 刚好弹了个“允许”不能误点。
        if (!isTrustedAutomationWindow(rootPkg)) return
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collect(root, nodes, 0)

        when (stage) {
            Stage.DEV_WAIT -> stepDevWait(service, c, nodes, now)
            Stage.DEV_LIST -> stepDevList(service, c, nodes, now)
            Stage.WIRELESS_PAGE -> stepWirelessPage(service, c, nodes, now)
            Stage.PAIRING_WAIT -> stepPairingWait(service, c, nodes, now)
            else -> Unit
        }
    }

    // ---------------- 各步 ----------------

    private fun stepDevWait(
        service: AccessibilityService,
        ctx: Context,
        nodes: List<AccessibilityNodeInfo>,
        now: Long,
    ) {
        val confirm = findAllowButton(nodes)
        if (confirm != null) {
            tap(service, confirm)
            lastActionAt = now
            handler.postDelayed({ openDevOptions(ctx) }, 450L)
            stage = Stage.DEV_LIST
            return
        }
        // 已经在开发者选项页（有无线调试入口）→ 直接进下一步
        if (findByAny(nodes, WIRELESS_LABELS) != null && findByAny(nodes, PAIR_LABELS) == null) {
            stage = Stage.DEV_LIST
            return
        }
        val build = findByAny(nodes, BUILD_LABELS)
        if (build != null) {
            devTapCount++
            tap(service, build)
            lastActionAt = now
            Log.i(TAG, "tap build number $devTapCount")
            if (devTapCount >= 7) {
                handler.postDelayed({ openDevOptions(ctx) }, 450L)
                stage = Stage.DEV_LIST
        devResetLeft = 12
        usbDebugAttempts = 0
        usbSecurityAttempts = 0
                devForwardCount = 0
                lastActionAt = now
            }
            return
        }
        val specs = findByAny(nodes, SPECS_LABELS)
        if (specs != null) {
            tap(service, specs)
            lastActionAt = now
            return
        }
        // 找不到就滚一下；滚动本身也算动作，避免每拍都刷
        if (scrollForward(service, nodes)) lastActionAt = now
    }

    private fun stepDevList(
        service: AccessibilityService,
        ctx: Context,
        nodes: List<AccessibilityNodeInfo>,
        now: Long,
    ) {
        // 「要开启开发者选项吗？」之类的确认框
        val confirm = findAllowButton(nodes)
        if (confirm != null) {
            tap(service, confirm)
            lastActionAt = now
            handler.postDelayed({ openDevOptions(ctx) }, 450L)
            return
        }
        // 已经到无线调试页（有配对入口，或至少有「IP 地址…」；后者在配对入口被挤到屏幕外时也能识别）
        if (findByAny(nodes, PAIR_LABELS) != null || findByAny(nodes, WIRELESS_MARKERS) != null) {
            stage = Stage.WIRELESS_PAGE
            wirelessScrollCount = 0
            resetScanFeedback()
            return
        }
        val wl = findByAny(nodes, WIRELESS_LABELS)
        // Redmi Turbo 3 等 HyperOS 机型：未开 USB 调试时无线调试可能开不了；先在开发者选项里把 USB 调试打开。
        val usb = findByExact(nodes, USB_DEBUG_LABELS)
        if (usb != null) {
            val usbSwitch = switchFor(usb, nodes)
            if (usbSwitch != null && !usbSwitch.isChecked && usbDebugAttempts < 4) {
                usbDebugAttempts++
                tap(service, usbSwitch)
                Log.i(TAG, "tap USB debugging to enable ($usbDebugAttempts)")
                lastActionAt = now
                return
            }
        }
        // 小米 / Redmi HyperOS 的「USB调试（安全设置）」：不打开时 ADB 可能无法改权限 / 模拟点击 / 完成部分 dpm 操作。
        val usbSec = findByExact(nodes, USB_DEBUG_SECURITY_LABELS)
        if (usbSec != null) {
            val secSwitch = switchFor(usbSec, nodes)
            if (secSwitch != null && !secSwitch.isChecked && usbSecurityAttempts < 3) {
                usbSecurityAttempts++
                tap(service, secSwitch)
                Log.i(TAG, "tap USB debugging security settings to enable ($usbSecurityAttempts)")
                lastActionAt = now
                return
            }
        }
        if (wl != null) {
            tap(service, wl)
            lastActionAt = now
            return
        }
        // 上一次滑动手势前后屏幕内容一样 → 已经到顶或到底，不再重复拉。
        if (lastSwipeDir != 0) {
            val dir = lastSwipeDir
            val moved = screenSig(nodes) != lastSwipeSig
            lastSwipeDir = 0
            lastSwipeSig = null
            if (!moved) {
                if (dir < 0) {
                    devResetLeft = 0
                } else {
                    fail("bottom reached: wireless entry not found", ActivationStage.DEV_OPTIONS_NAV_FAILED)
                    return
                }
            }
        }
        // 先往下滑到顶，再从顶往下扫——开发者选项会记住上次滚动位置，
        // 只向下滚会错过已经在屏幕上方的「无线调试」。
        if (devResetLeft > 0) {
            // 回到顶部（最多 12 次下滑手势）；看到「开启开发者选项」说明已到顶，就直接转到向下扫。
            if (findByAny(nodes, DEV_TOP_LABELS) != null) {
                devResetLeft = 0
            } else {
                devResetLeft--
                val before = screenSig(nodes)
                if (scrollBackward(service, nodes)) {
                    lastSwipeSig = before
                    lastSwipeDir = -1
                    lastActionAt = now
                }
                return
            }
        }
        if (devForwardCount < 8) {
            val before = screenSig(nodes)
            if (scrollForward(service, nodes)) {
                devForwardCount++
                lastSwipeSig = before
                lastSwipeDir = 1
                lastActionAt = now
            }
            return
        }
        // 找过了还是找不到就停，不再在底部无限上滑
        fail("wireless entry not found", ActivationStage.DEV_OPTIONS_NAV_FAILED)
    }

    private fun stepWirelessPage(
        service: AccessibilityService,
        ctx: Context,
        nodes: List<AccessibilityNodeInfo>,
        now: Long,
    ) {
        // 系统弹窗「允许在此网络进行无线调试？」→ 点允许
        val allow = findAllowButton(nodes)
        if (allow != null) {
            tap(service, allow)
            lastActionAt = now
            return
        }
        val pair = findByAny(nodes, PAIR_LABELS)
        val sw = findSwitch(nodes)
        // 先把主开关打开；关着的时候系统不展开「使用配对码配对设备」
        if (sw != null && !sw.isChecked) {
            tap(service, sw)
            lastActionAt = now
            return
        }
        if (pair != null) {
            tap(service, pair)
            lastActionAt = now
            stage = Stage.PAIRING_WAIT
            return
        }
        if (lastSwipeDir == 1) {
            val moved = screenSig(nodes) != lastSwipeSig
            lastSwipeDir = 0
            lastSwipeSig = null
            if (!moved) {
                fail("pair entry not found", ActivationStage.PAIRING_PAGE_NAV_FAILED)
                return
            }
        }
        // 配对入口不在当前可见区域（已配对设备多时会被挤下去，或开关刚打开页面还在刷新）：
        // 用上滑手势翻页；最多 5 次，找不到就停，不能无限拉。
        if (wirelessScrollCount < 5) {
            val before = screenSig(nodes)
            if (scrollForward(service, nodes)) {
                wirelessScrollCount++
                lastSwipeSig = before
                lastSwipeDir = 1
                lastActionAt = now
            }
        } else {
            fail("pair entry not found", ActivationStage.PAIRING_PAGE_NAV_FAILED)
        }
    }

    private fun stepPairingWait(
        service: AccessibilityService,
        ctx: Context,
        nodes: List<AccessibilityNodeInfo>,
        now: Long,
    ) {
        val code = findPairingCode(nodes)
        if (code == null) {
            // 配对码弹窗可能还没出来或者需要通知栏读取；先等
            return
        }
        Log.i(TAG, "pairing code found (6 digits)")
        busy = true
        stage = Stage.PAIRING
        lastActionAt = now
        Thread {
            val pair = WirelessAdb.pair(ctx, code, pendingPairAddress)
            if (pair.isFailure) {
                handler.post { failFrom(pair.exceptionOrNull(), ActivationStage.PAIR_ERROR, "pair failed") }
                return@Thread
            }
            handler.post {
                stage = Stage.ACTIVATING
                // 关掉配对码弹窗，回到无线调试页
                runCatching { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
            }
            Thread.sleep(700L)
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
                    val t = raw.trim()
                    if (t.isBlank()) continue
                    if (DENY_HINTS.any { t.contains(it, ignoreCase = true) }) continue
                    if (ALLOW_LABELS.any { t.equals(it, ignoreCase = true) }) return n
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
        val direct = Regex("^\\d{6}$")
        val loose = Regex("(?<!\\d)(\\d{3})[\\s-]?(\\d{3})(?!\\d)")
        for (n in nodes) {
            if (!n.isVisibleToUser) continue
            for (t in nodeTexts(n)) {
                val s = t.trim()
                if (direct.matches(s)) return s
                val m = loose.find(s)
                if (m != null) return m.groupValues[1] + m.groupValues[2]
            }
        }
        return null
    }

    private fun tap(service: AccessibilityService, node: AccessibilityNodeInfo) {
        resetScanFeedback()
        Log.i(TAG, "tap stage=$stage text=${nodeTexts(node).joinToString("|").take(40)}")
        if (!GestureDriver.tap(service, node)) {
            Log.w(TAG, "tap not accepted stage=$stage")
        }
    }

    /**
     * 只允许在系统设置/安全中心/权限弹窗这类窗口里做自动操作。
     * 覆盖 MIUI/HyperOS、AOSP、各家 Settings 的常见包名；其它 App 不动。
     */
    private fun isTrustedAutomationWindow(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        if (pkg == "android" || pkg == "com.android.systemui") return true
        val p = pkg.lowercase(java.util.Locale.US)
        return p.contains("settings") || p.contains("security") || p.contains("permission")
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

    private fun resetScanFeedback() {
        lastSwipeDir = 0
        lastSwipeSig = null
    }

    private fun scrollBackward(service: AccessibilityService, nodes: List<AccessibilityNodeInfo>): Boolean {
        val ok = GestureDriver.swipe(service, nodes, forward = false)
        if (ok) lastActionAt = SystemClock.elapsedRealtime()
        return ok
    }

    private fun scrollForward(service: AccessibilityService, nodes: List<AccessibilityNodeInfo>): Boolean {
        val ok = GestureDriver.swipe(service, nodes, forward = true)
        if (ok) lastActionAt = SystemClock.elapsedRealtime()
        return ok
    }
}
