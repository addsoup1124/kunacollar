package com.local.bambi.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.local.bambi.R
import com.local.bambi.admin.AutoPilotStage
import com.local.bambi.admin.Collar
import com.local.bambi.admin.DeviceOwner
import com.local.bambi.admin.DeviceOwnerAutoPilot
import com.local.bambi.admin.ShizukuShell
import com.local.bambi.admin.WirelessAdb
import com.local.bambi.immersive.BambiAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「项圈」页（设置 → 系统 → 项圈）。
 *
 * 开着 = 设备所有者 + setUninstallBlocked(true)。关掉要过「关闭阶梯」：
 * 第一次免费；第 2/3 次分别要累计收听 20/80 小时；第三次之后的下一次佩戴成功后
 * 直接进入永久态（没有“第四次摘下”）。
 * 开的过程全自动（无障碍模拟点击：无线调试 → 配对 → dpm）。
 * 累计时长只在后台（不显示）；各阶段的提示放在开关弹出的弹窗里。
 */
@Composable
internal fun SettingsAntiUninstall(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var owner by remember { mutableStateOf(DeviceOwner.isOwner(ctx)) }
    var blocked by remember { mutableStateOf(DeviceOwner.isUninstallBlocked(ctx)) }
    var selectedMode by remember { mutableStateOf(DeviceOwner.modePref(ctx)) }
    var modeInfo by remember { mutableStateOf<DeviceOwner.AdminMode?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var offDialog by remember { mutableStateOf<CollarOffDialog?>(null) }
    var confirmAuto by remember { mutableStateOf(false) }
    var pendingAuto by remember { mutableStateOf(false) }
    var pendingManual by remember { mutableStateOf(false) }
    var a11yGuide by remember { mutableStateOf(false) }
    var manualGuide by remember { mutableStateOf(false) }
    var manualReason by remember { mutableStateOf<String?>(null) }
    var manualCodeOpen by remember { mutableStateOf(false) }
    var manualCode by remember { mutableStateOf("") }
    var manualPairAddress by remember { mutableStateOf("") }
    var manualConnectAddress by remember { mutableStateOf("") }
    var doPrivateSpaceBlocked by remember { mutableStateOf(false) }
    var switchConfirm by remember { mutableStateOf<DeviceOwner.AdminMode?>(null) }
    var pendingSwitchTarget by remember { mutableStateOf<DeviceOwner.AdminMode?>(null) }
    var switchingMode by remember { mutableStateOf(false) }
    // Android 16+ 的本地网络保护：没有「附近设备」/本地网络权限时 mDNS 找不到配对端口。
    val localPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pendingSwitch = pendingSwitchTarget
        if (granted && pendingSwitch != null) {
            pendingSwitchTarget = null
            switchConfirm = pendingSwitch
        } else if (granted) {
            confirmAuto = true
        } else {
            pendingSwitchTarget = null
            status = com.local.bambi.i18n.L.s(R.string.au_need_nearby_perm)
            statusIsError = true
        }
    }
    val pilotStage = DeviceOwnerAutoPilot.stage
    val pilotRunning = DeviceOwnerAutoPilot.running

    // 提前生成 ADB 密钥（RSA 生成放在后台），避免第一次配对时耗掉系统配对码弹窗的存活时间。
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { WirelessAdb.warmUp(ctx) } }
    }

    fun refresh() {
        val current = DeviceOwner.currentMode(ctx)
        owner = current != null
        blocked = DeviceOwner.isUninstallBlocked(ctx)
        if (current != null && !switchingMode) {
            // 旧版本升上来（例如已经是 PO）时，把模式选择同步成实际身份，避免界面写错。
            if (!DeviceOwner.hasModeChoice(ctx) || DeviceOwner.modePref(ctx) != current) {
                DeviceOwner.setModePref(ctx, current)
            }
            selectedMode = current
        }
    }

    fun applyStatus(msg: String?, ok: Boolean) {
        status = msg
        statusIsError = !ok
    }

    // 测试构建：长按标题 → 测试面板；发布构建：src/nohook 的空实现（无手势、无弹窗、无文案）
    val titleModifier = rememberCollarTitleModifier(ctx, { refresh() }, { msg, ok -> applyStatus(msg, ok) })
    CollarPageOverlayHost(ctx, { refresh() }, { msg, ok -> applyStatus(msg, ok) })

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refresh()
                runCatching { BambiAccessibilityService.refreshEnabled(ctx) }
                if (pendingAuto) {
                    pendingAuto = false
                    val manual = pendingManual
                    pendingManual = false
                    if (BambiAccessibilityService.enabled() && !DeviceOwnerAutoPilot.running && !DeviceOwner.isOwner(ctx)) {
                        statusIsError = false
                        if (manual) {
                            status = com.local.bambi.i18n.L.s(R.string.au_manual_wait)
                            DeviceOwnerAutoPilot.startManual(ctx)
                        } else {
                            status = null
                            DeviceOwnerAutoPilot.start(ctx)
                        }
                    } else if (!BambiAccessibilityService.enabled()) {
                        // 从无障碍设置返回但没开：开关仍是关的，再点一次会重新弹开启指引
                        status = ctx.getString(R.string.au_auto_need_a11y)
                        statusIsError = false
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(pilotStage) {
        when (pilotStage) {
            AutoPilotStage.DONE -> {
                switchingMode = false
                refresh()
                status = null
                statusIsError = false
            }
            AutoPilotStage.FAILED -> {
                val wasSwitching = switchingMode
                if (wasSwitching) {
                    switchingMode = false
                    refresh()
                }
                // 具体失败原因在 logcat（AutoPilot / WirelessAdb），界面只给一句短提示
                val reason = autoFailureText(ctx, DeviceOwnerAutoPilot.detail)
                status = when {
                    wasSwitching && DeviceOwner.isWearing(ctx) ->
                        ctx.getString(R.string.au_mode_switch_failed_still)
                    wasSwitching -> ctx.getString(R.string.au_mode_switch_failed)
                    else -> reason
                }
                statusIsError = true
                // 自动导航/配对失败 → 自动弹出手动配对引导；Wi-Fi / Android 版本不满足时手动也走不通，只显示提示。
                val wifi = com.local.bambi.i18n.L.s(R.string.au_auto_need_wifi)
                val old = com.local.bambi.i18n.L.s(R.string.au_auto_need_android11)
                val mismatch = com.local.bambi.i18n.L.s(R.string.au_mode_mismatch)
                if (!wasSwitching || !DeviceOwner.isOwner(ctx)) {
                    if (DeviceOwnerAutoPilot.detail == "BAMBI_DO_PRIVATE_SPACE") {
                        // 标准模式在设置 DO 前检测到私密空间：不弹手动配对，直接弹专用警告并提供改用 PO。
                        doPrivateSpaceBlocked = true
                    } else if (!DeviceOwnerAutoPilot.isManualMode() &&
                        DeviceOwnerAutoPilot.detail != wifi &&
                        DeviceOwnerAutoPilot.detail != old &&
                        DeviceOwnerAutoPilot.detail != mismatch
                    ) {
                        manualReason = reason
                        manualGuide = true
                    }
                }
            }
            else -> Unit
        }
    }

    /** 打开开关后的实际动作：无障碍已开就直接开始；没开就跳系统页，返回后自动继续。 */
    fun beginAuto() {
        runCatching { BambiAccessibilityService.refreshEnabled(ctx) }
        val perm = requiredLocalNetworkPermission()
        if (perm != null && ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            status = com.local.bambi.i18n.L.s(R.string.au_need_nearby_perm)
            statusIsError = true
            return
        }
        if (!DeviceOwnerAutoPilot.androidVersionSupported()) {
            status = com.local.bambi.i18n.L.s(R.string.au_auto_need_android11)
            statusIsError = true
            return
        }
        if (!DeviceOwnerAutoPilot.hasWifiForAuto(ctx)) {
            status = ctx.getString(R.string.au_auto_need_wifi)
            statusIsError = true
            return
        }
        if (!BambiAccessibilityService.enabled()) {
            // 先弹开启指引（写清楚在系统无障碍页点哪里），由用户点「去开启」再跳转
            pendingAuto = false
            pendingManual = false
            a11yGuide = true
        } else {
            pendingAuto = false
            pendingManual = false
            status = null
            statusIsError = false
            DeviceOwnerAutoPilot.start(ctx)
        }
    }

    /** 手动兜底：用户自己在系统里打开「使用配对码配对设备」页面，App 只读配对码并激活。 */
    fun beginManual() {
        runCatching { BambiAccessibilityService.refreshEnabled(ctx) }
        if (!DeviceOwnerAutoPilot.androidVersionSupported()) {
            status = com.local.bambi.i18n.L.s(R.string.au_auto_need_android11)
            statusIsError = true
            return
        }
        if (!DeviceOwnerAutoPilot.hasWifiForAuto(ctx)) {
            status = ctx.getString(R.string.au_auto_need_wifi)
            statusIsError = true
            return
        }
        val perm = requiredLocalNetworkPermission()
        if (perm != null && ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            status = com.local.bambi.i18n.L.s(R.string.au_need_nearby_perm)
            statusIsError = true
            return
        }
        if (!BambiAccessibilityService.enabled()) {
            pendingAuto = true
            pendingManual = true
            status = null
            statusIsError = false
            a11yGuide = true
        } else {
            pendingAuto = false
            pendingManual = false
            status = com.local.bambi.i18n.L.s(R.string.au_manual_wait)
            statusIsError = false
            DeviceOwnerAutoPilot.startManual(ctx)
        }
    }

    /** 手动输入 6 位配对码（可选配对地址 / 连接地址）：不走无障碍、不读屏。 */
    fun beginByCode(code: String, pairAddr: String, connectAddr: String) {
        if (!DeviceOwnerAutoPilot.androidVersionSupported()) {
            status = com.local.bambi.i18n.L.s(R.string.au_auto_need_android11)
            statusIsError = true
            return
        }
        if (!DeviceOwnerAutoPilot.hasWifiForAuto(ctx)) {
            status = ctx.getString(R.string.au_auto_need_wifi)
            statusIsError = true
            return
        }
        if (pairAddr.isBlank()) {
            val perm = requiredLocalNetworkPermission()
            if (perm != null && ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
                status = com.local.bambi.i18n.L.s(R.string.au_need_nearby_perm)
                statusIsError = true
                return
            }
        }
        status = com.local.bambi.i18n.L.s(R.string.au_manual_code_wait)
        statusIsError = false
        DeviceOwnerAutoPilot.startWithCode(ctx, code, pairAddr, connectAddr)
    }

    /** 切换模式前先确认自动激活所需条件；不满足就不释放当前项圈。 */
    fun modeSwitchBlocker(): String? {
        runCatching { BambiAccessibilityService.refreshEnabled(ctx) }
        val perm = requiredLocalNetworkPermission()
        if (perm != null && ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            return com.local.bambi.i18n.L.s(R.string.au_need_nearby_perm)
        }
        if (!DeviceOwnerAutoPilot.androidVersionSupported()) {
            return com.local.bambi.i18n.L.s(R.string.au_auto_need_android11)
        }
        if (!DeviceOwnerAutoPilot.hasWifiForAuto(ctx)) {
            return ctx.getString(R.string.au_auto_need_wifi)
        }
        if (!BambiAccessibilityService.enabled()) {
            return com.local.bambi.i18n.L.s(R.string.au_auto_need_a11y)
        }
        return null
    }

    /**
     * 戴着项圈直接切换 DO/PO：不调用 Collar.recordClose，不改 closes / listen。
     *
     * Android 不允许 DO 和 PO 同时存在，所以底层必须短暂 release 当前身份，
     * 再立刻用目标模式自动重新激活；界面上用 [switchingMode] 保持「已佩戴」。
     */
    fun startModeSwitch(target: DeviceOwner.AdminMode) {
        val blocker = modeSwitchBlocker()
        if (blocker != null) {
            status = blocker
            statusIsError = true
            return
        }
        switchingMode = true
        DeviceOwner.setModePref(ctx, target)
        selectedMode = target
        runCatching { DeviceOwnerAutoPilot.reset() }
        statusIsError = false
        status = ctx.getString(R.string.au_mode_switch_switching)
        // AutoPilot 会先在仍佩戴旧身份的情况下完成无线调试/配对/检查，
        // 最后在 WirelessAdb.activate 的 beforeSetOwner 里才释放旧身份并立刻设置新身份。
        DeviceOwnerAutoPilot.start(ctx, switching = true)
    }

    /**
     * 走完关闭阶梯后真正解除：先记一次摘下（此时还是 owner，能写系统镜像），再释放 Device Owner。
     * 次数和释放是否成功由 Collar 的 close_pending 事务按系统实际 owner 状态对账。
     */
    fun closeNow() {
        runCatching { DeviceOwnerAutoPilot.reset() }
        val recorded = runCatching { Collar.recordClose(ctx) }.getOrDefault(false)
        if (!recorded) {
            refresh()
            status = ctx.getString(R.string.au_off_failed)
            statusIsError = true
            return
        }
        runCatching { DeviceOwner.release(ctx) }
        val result = runCatching { Collar.finishClose(ctx) }.getOrNull()
        val ok = result?.released ?: !DeviceOwner.isOwner(ctx)
        refresh()
        status = ctx.getString(if (ok) R.string.au_off_done else R.string.au_off_failed)
        statusIsError = !ok
    }

    offDialog?.let { dlg ->
        when (dlg) {
            is CollarOffDialog.Confirm -> CollarOffConfirmDialog(
                dlg = dlg,
                onConfirm = { offDialog = null; closeNow() },
                onCancel = { offDialog = null },
            )
            is CollarOffDialog.Blocked -> CollarOffBlockedDialog(
                dlg = dlg,
                onDismiss = { offDialog = null },
            )
            CollarOffDialog.PermanentBlocked -> CollarRefusalDialog(onDismiss = { offDialog = null })
        }
    }
    switchConfirm?.let { target ->
        val targetLabel = stringResource(
            if (target == DeviceOwner.AdminMode.PO) R.string.au_mode_short_private
            else R.string.au_mode_short_standard
        )
        val switchBody = stringResource(R.string.au_mode_switch_body, targetLabel) + "\n\n" +
            stringResource(
                if (target == DeviceOwner.AdminMode.PO) R.string.au_mode_private_desc
                else R.string.au_mode_standard_desc
            )
        CollarDialogShell(
            title = stringResource(R.string.au_mode_switch_title),
            onDismiss = { switchConfirm = null },
        ) {
            CollarDialogBody(switchBody)
            CollarDialogPrimaryButton(stringResource(R.string.au_mode_switch_ok), onClick = {
                switchConfirm = null
                startModeSwitch(target)
            })
            CollarDialogSecondaryButton(stringResource(R.string.s_cancel)) {
                switchConfirm = null
            }
        }
    }
    if (confirmAuto) {
        CollarConfirmDialog(
            showDoWarning = selectedMode == DeviceOwner.AdminMode.DO,
            onConfirm = {
                confirmAuto = false
                if (owner) {
                    // 身份已经在，只差把系统里的防卸载打开；不用再走一遍无线 ADB 激活。
                    val ok = DeviceOwner.setUninstallBlocked(ctx, true)
                    refresh()
                    status = if (ok) null else ctx.getString(R.string.au_auto_failed)
                    statusIsError = !ok
                } else {
                    beginAuto()
                }
            },
            onCancel = { confirmAuto = false },
        )
    }
    modeInfo?.let { info ->
        CollarModeInfoDialog(mode = info, onDismiss = { modeInfo = null })
    }
    if (a11yGuide) {
        CollarA11yGuideDialog(
            onGo = {
                a11yGuide = false
                pendingAuto = true
                status = null
                statusIsError = false
                runCatching { ctx.startActivity(BambiAccessibilityService.settingsIntent(ctx)) }
            },
            onCancel = {
                a11yGuide = false
                pendingAuto = false
                pendingManual = false
            },
        )
    }
    if (manualGuide) {
        AlertDialog(
            onDismissRequest = { manualGuide = false; manualReason = null },
            title = { Text(stringResource(R.string.au_manual_title)) },
            text = {
                val finalWear = if (Collar.state(ctx).isFinalWear) {
                    "\n\n" + stringResource(R.string.au_wear_stage_permanent)
                } else {
                    ""
                }
                Text(
                    (manualReason?.let { it + "\n\n" } ?: "") +
                        stringResource(R.string.au_manual_body) + finalWear,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = {
                        manualGuide = false
                        manualReason = null
                        beginManual()
                    }) { Text(stringResource(R.string.au_manual_start)) }
                    TextButton(onClick = {
                        manualGuide = false
                        manualReason = null
                        manualCode = ""
                        manualPairAddress = ""
                        manualConnectAddress = ""
                        manualCodeOpen = true
                    }) { Text(stringResource(R.string.au_manual_input_btn)) }
                }
            },
            dismissButton = {
                TextButton(onClick = { manualGuide = false; manualReason = null }) {
                    Text(stringResource(R.string.s_cancel))
                }
            },
        )
    }
    if (manualCodeOpen) {
        val badAddr = (manualPairAddress.isNotBlank() && WirelessAdb.parseEndpoint(manualPairAddress) == null) ||
            (manualConnectAddress.isNotBlank() && WirelessAdb.parseEndpoint(manualConnectAddress) == null)
        AlertDialog(
            onDismissRequest = { manualCodeOpen = false },
            title = { Text(stringResource(R.string.au_manual_code_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        stringResource(R.string.au_manual_code_body),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = manualCode,
                        onValueChange = { manualCode = it.filter { ch -> ch.isDigit() }.take(6) },
                        label = { Text(stringResource(R.string.au_manual_code_label)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = manualPairAddress,
                        onValueChange = { manualPairAddress = it.take(80) },
                        label = { Text(stringResource(R.string.au_manual_pair_addr_label)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = manualConnectAddress,
                        onValueChange = { manualConnectAddress = it.take(80) },
                        label = { Text(stringResource(R.string.au_manual_connect_addr_label)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (badAddr) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.au_manual_addr_invalid),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = manualCode.length == 6 && !badAddr,
                    onClick = {
                        val code = manualCode
                        val pa = manualPairAddress.trim()
                        val ca = manualConnectAddress.trim()
                        manualCodeOpen = false
                        manualCode = ""
                        manualPairAddress = ""
                        manualConnectAddress = ""
                        beginByCode(code, pa, ca)
                    },
                ) { Text(stringResource(R.string.au_manual_start)) }
            },
            dismissButton = {
                TextButton(onClick = { manualCodeOpen = false }) {
                    Text(stringResource(R.string.s_cancel))
                }
            },
        )
    }
    if (doPrivateSpaceBlocked) {
        CollarDialogShell(
            title = stringResource(R.string.au_do_private_space_title),
            onDismiss = { doPrivateSpaceBlocked = false },
        ) {
            CollarDialogBody(stringResource(R.string.au_do_private_space_body))
            CollarDialogPrimaryButton(stringResource(R.string.au_do_private_space_switch), onClick = {
                DeviceOwner.setModePref(ctx, DeviceOwner.AdminMode.PO)
                selectedMode = DeviceOwner.AdminMode.PO
                doPrivateSpaceBlocked = false
                status = null
                statusIsError = false
            })
            CollarDialogSecondaryButton(stringResource(R.string.au_do_private_space_force)) {
                DeviceOwner.setModePref(ctx, DeviceOwner.AdminMode.DO)
                selectedMode = DeviceOwner.AdminMode.DO
                doPrivateSpaceBlocked = false
                status = null
                statusIsError = false
                // 用户已明确选择“清除已有私密空间，仍用标准模式”：本次激活跳过私密空间拦截。
                DeviceOwnerAutoPilot.start(ctx, forceDo = true)
            }
        }
    }
    SettingsSubPage(stringResource(R.string.au_title), onBack) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 14.dp)) {
                            Text(
                                stringResource(R.string.au_title),
                                style = MaterialTheme.typography.titleSmall,
                                // 测试构建：长按进测试面板；发布构建：空 Modifier
                                modifier = titleModifier,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                if ((owner && blocked) || switchingMode) stringResource(R.string.s_anti_uninstall_on)
                                else stringResource(R.string.s_anti_uninstall_off),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = (owner && blocked) || switchingMode,
                            enabled = !pilotRunning && !pendingAuto,
                            onCheckedChange = { on ->
                                if (on) com.local.bambi.immersive.ImmersivePrefs.prepareCollarMode(ctx)
                                when {
                                    on && owner -> {
                                        // owner 还在但防卸载没开（通常是上一次释放/开启的半失败状态）：
                                        // 如果这次是第三次摘下后的最后一次佩戴，同样先给永久提示再确认。
                                        if (Collar.state(ctx).isFinalWear) {
                                            confirmAuto = true
                                        } else {
                                            val ok = DeviceOwner.setUninstallBlocked(ctx, true)
                                            refresh()
                                            status = if (ok) null else ctx.getString(R.string.au_auto_failed)
                                            statusIsError = !ok
                                        }
                                    }
                                    on && !owner -> {
                                        val perm = requiredLocalNetworkPermission()
                                        if (perm != null &&
                                            ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED
                                        ) {
                                            runCatching { localPermLauncher.launch(perm) }
                                        } else {
                                            confirmAuto = true
                                        }
                                    }
                                    !on && owner -> {
                                        offDialog = when (val d = Collar.decide(ctx)) {
                                            is Collar.Decision.Allowed -> CollarOffDialog.Confirm(
                                                d.closeNumber, d.requiredMs
                                            )
                                            is Collar.Decision.NotEnough -> CollarOffDialog.Blocked(
                                                d.closeNumber, d.requiredMs
                                            )
                                            Collar.Decision.FinalWear -> CollarOffDialog.PermanentBlocked
                                            Collar.Decision.AlreadyPermanent -> CollarOffDialog.PermanentBlocked
                                        }
                                        refresh()
                                    }
                                    else -> refresh()
                                }
                            },
                        )
                    }
                    HorizontalDivider(
                        Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                    )
                    val shownMode = if (owner) (DeviceOwner.currentMode(ctx) ?: selectedMode) else selectedMode
                    val modeEnabled = !pilotRunning && !pendingAuto
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.au_mode_caption),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.weight(1f))
                        CollarModeControl(
                            mode = shownMode,
                            enabled = modeEnabled,
                        ) { picked ->
                            if (modeEnabled) {
                                if (owner) {
                                    val current = DeviceOwner.currentMode(ctx) ?: shownMode
                                    if (picked == current) {
                                        modeInfo = picked
                                    } else {
                                        val perm = requiredLocalNetworkPermission()
                                        if (perm != null &&
                                            ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED
                                        ) {
                                            pendingSwitchTarget = picked
                                            runCatching { localPermLauncher.launch(perm) }
                                        } else {
                                            val blocker = modeSwitchBlocker()
                                            if (blocker != null) {
                                                status = blocker
                                                statusIsError = true
                                            } else {
                                                switchConfirm = picked
                                            }
                                        }
                                    }
                                } else if (picked != selectedMode) {
                                    DeviceOwner.setModePref(ctx, picked)
                                    selectedMode = picked
                                    status = null
                                    statusIsError = false
                                    modeInfo = picked
                                } else {
                                    modeInfo = picked
                                }
                            }
                        }
                    }
                }
            }

            if (pilotRunning) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        status ?: stringResource(R.string.au_busy),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (statusIsError) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (status != null) {
                Text(
                    status!!,
                    modifier = Modifier.padding(horizontal = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (statusIsError) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!owner && !pilotRunning) {
                TextButton(
                    onClick = { manualReason = null; manualGuide = true },
                    modifier = Modifier.padding(start = 2.dp),
                ) {
                    Text(
                        stringResource(R.string.au_manual_btn),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            if (!pilotRunning && ShizukuShell.isBinderAlive()) {
                TextButton(
                    onClick = {
                        if (!ShizukuShell.hasPermission()) {
                            ShizukuShell.requestPermission()
                            status = com.local.bambi.i18n.L.s(R.string.au_shizuku_need_perm)
                            statusIsError = false
                        } else {
                            status = com.local.bambi.i18n.L.s(
                                if (owner) R.string.au_shizuku_switching else R.string.au_shizuku_starting,
                            )
                            statusIsError = false
                            DeviceOwnerAutoPilot.startShizuku(ctx, switching = owner)
                        }
                    },
                    modifier = Modifier.padding(start = 2.dp),
                ) {
                    Text(
                        com.local.bambi.i18n.L.s(
                            if (ShizukuShell.hasPermission()) R.string.au_shizuku_try
                            else R.string.au_shizuku_authorize,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}
