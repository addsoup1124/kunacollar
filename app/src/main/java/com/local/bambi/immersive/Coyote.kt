package com.local.bambi.immersive

import com.local.bambi.R

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.local.bambi.player.PlayerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * 郊狼（DG-LAB Coyote 3.0）驱动。
 *
 * 两种用途：
 *  - **连接测试**：连上 → 最小输出 2 秒 → 归零断开，验证硬件链路。
 *  - **播放联动**：播放期间每 100ms 按 [Timeline] 的响度曲线给脉冲，
 *    静默段归零、说话段轻、强语气段重；通道强度用设置里的「上限」，开头 3 秒渐变拉起。
 *
 * 协议（官方开源 v3）：服务 `0x180C`，写 `0x150A`，通知 `0x150B`；B0 20 字节 / 100ms，BF 7 字节软限。
 *
 * 安全（都写死，不随设置放宽）：
 *  - 只动通道 A；通道 B 的脉冲频率写 0（非法值）→ 整通道丢弃；
 *  - 强度上限最多 200，且「上限」是设备软限 + B0 绝对值同时生效；
 *  - 停止先发强度 0；断连即停；播放暂停时持续发 0。
 */
object Coyote {

    /** 通道强度上限（0–200）。设置里可调，设备软限也用这个值。 */
    var capLevel by mutableStateOf(30)
        private set

    /** 播放前先连郊狼：进入播放先连设备，连上才开始。 */
    var autoConnect by mutableStateOf(false)
        private set

    var status by mutableStateOf("")
        private set
    var connected by mutableStateOf(false)
        private set

    private const val SP = "coyote"
    private const val NAME_V3 = "47L121000"

    private val SERVICE: UUID = uuid(0x180C)
    private val WRITE: UUID = uuid(0x150A)
    private val NOTIFY: UUID = uuid(0x150B)

    private fun uuid(short: Int): UUID =
        UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", short))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var scanCb: ScanCallback? = null
    private var loop: Job? = null
    private var scanTimeout: Job? = null

    /** 当前连接是为了测试还是播放。 */
    private var playMode = false

    /** 播放联动连上设备后要做的事（真正开始播放）。 */
    private var onReady: (() -> Unit)? = null

    // ---------------- 设置 ----------------

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
        capLevel = p.getInt("cap", 30).coerceIn(0, 200)
        autoConnect = p.getBoolean("auto", false)
    }

    fun setCap(ctx: Context, v: Int) {
        capLevel = v.coerceIn(0, 200)
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putInt("cap", capLevel).apply()
        // 上限改了，重连时 BF 会重新发；已经连着就立刻重发一次
        if (connected) writeBf()
    }

    fun setAutoConnect(ctx: Context, on: Boolean) {
        autoConnect = on
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putBoolean("auto", on).apply()
    }

    // ---------------- 权限 ----------------

    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasPermissions(ctx: Context): Boolean = permissions().all {
        ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
    }

    // ---------------- 对外 ----------------

    /** 设置页的「连接测试」：2 秒最小输出，然后断开。 */
    fun test(ctx: Context) {
        playMode = false
        onReady = null
        startConnect(ctx)
    }

    /** 播放联动：连上之后按时间轴驱动，然后回调 [ready]（真正开始播放）。 */
    fun connectForPlayback(ctx: Context, ready: () -> Unit) {
        playMode = true
        if (connected && writeChar != null) {
            startDrive()
            ready()
            return
        }
        onReady = ready
        startConnect(ctx)
    }

    /** 播放停止：归零并断开。 */
    fun stopPlayback() {
        loop?.cancel(); loop = null
        onReady = null
        writeZero()
        scope.launch {
            delay(120)
            runCatching { gatt?.disconnect() }
            runCatching { gatt?.close() }
            gatt = null
            writeChar = null
            connected = false
        }
    }

    /** 手动停止（设置页）。 */
    fun stop() {
        loop?.cancel(); loop = null
        onReady = null
        writeZero()
        scope.launch {
            delay(150)
            runCatching { gatt?.disconnect() }
            runCatching { gatt?.close() }
            gatt = null
            writeChar = null
            connected = false
            status = com.local.bambi.i18n.L.s(R.string.cy_disconnected2)
        }
    }

    // ---------------- 连接 ----------------

    private fun startConnect(ctx: Context) {
        if (!hasPermissions(ctx)) {
            status = com.local.bambi.i18n.L.s(R.string.cy_no_perm)
            return
        }
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            status = com.local.bambi.i18n.L.s(R.string.cy_bt_off)
            return
        }
        if (gatt != null) {
            status = com.local.bambi.i18n.L.s(R.string.cy_already)
            return
        }
        status = com.local.bambi.i18n.L.s(R.string.cy_scanning, NAME_V3)
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            status = com.local.bambi.i18n.L.s(R.string.cy_scan_unavailable)
            return
        }
        val cb = object : ScanCallback() {
            @SuppressLint("MissingPermission")
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                val dev = result?.device ?: return
                val name = runCatching { dev.name }.getOrNull()
                if (name != NAME_V3) return
                runCatching { scanner.stopScan(this) }
                scanTimeout?.cancel()
                status = com.local.bambi.i18n.L.s(R.string.cy_found)
                gatt = dev.connectGatt(ctx.applicationContext, false, gattCallback)
            }

            override fun onScanFailed(errorCode: Int) {
                status = com.local.bambi.i18n.L.s(R.string.cy_scan_failed, errorCode)
            }
        }
        scanCb = cb
        runCatching {
            scanner.startScan(
                null,
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                cb,
            )
        }
        scanTimeout = scope.launch {
            delay(15_000)
            if (gatt == null) {
                runCatching { scanner.stopScan(cb) }
                onReady = null
                status = com.local.bambi.i18n.L.s(R.string.cy_not_found)
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt?, statusCode: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true
                status = com.local.bambi.i18n.L.s(R.string.cy_init)
                gatt = g
                runCatching { g?.discoverServices() }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false
                loop?.cancel(); loop = null
                writeChar = null
                gatt = null
                onReady = null
                status = com.local.bambi.i18n.L.s(R.string.cy_gatt_disconnected, statusCode)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt?, statusCode: Int) {
            if (g == null || statusCode != BluetoothGatt.GATT_SUCCESS) {
                status = com.local.bambi.i18n.L.s(R.string.cy_discovery_failed, statusCode)
                return
            }
            val svc = g.getService(SERVICE)
            val w = svc?.getCharacteristic(WRITE)
            val n = svc?.getCharacteristic(NOTIFY)
            if (w == null || n == null) {
                status = com.local.bambi.i18n.L.s(R.string.cy_not_v3)
                return
            }
            writeChar = w
            runCatching {
                g.setCharacteristicNotification(n, true)
                val cccd = n.getDescriptor(
                    UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
                )
                cccd?.let {
                    g.writeDescriptor(it, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                }
            }
            status = com.local.bambi.i18n.L.s(R.string.cy_softcap)
            scope.launch {
                delay(200)
                writeBf()
                delay(150)
                if (playMode) {
                    startDrive()
                    onReady?.invoke()
                    onReady = null
                } else {
                    startTestLoop()
                }
            }
        }
    }

    // ---------------- 写入 ----------------

    private fun writeChar(bytes: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = writeChar ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(
                    c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.value = bytes
                @Suppress("DEPRECATION")
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        }.getOrDefault(false)
    }

    /** BF：软限 = 设置里的上限；两个平衡参数置 0（不追刺激）。 */
    private fun writeBf() {
        val limit = capLevel.coerceIn(0, 200).toByte()
        writeChar(byteArrayOf(0xBF.toByte(), limit, limit, 0, 0, 0, 0))
        status = com.local.bambi.i18n.L.s(R.string.cy_softcap_connected, capLevel)
    }

    /** 一包 B0：通道 A 绝对强度 [strength]，四帧脉冲由 [pulse] 决定。 */
    private fun writeB0(strength: Int, pulse: IntArray, freq: Int) {
        // byte2 = 序列号(高4位)=0 | 强度解释(低4位)：A=0b11 绝对设置, B=0b00 不变
        val b0 = ByteArray(20)
        b0[0] = 0xB0.toByte()
        b0[1] = 0x0C.toByte()
        b0[2] = strength.coerceIn(0, capLevel).toByte()
        b0[3] = 0
        val f = freq.coerceIn(10, 240).toByte()
        for (i in 0 until 4) {
            b0[4 + i] = f
            b0[8 + i] = pulse[i].coerceIn(0, 100).toByte()
            b0[12 + i] = 0      // B 通道频率 0 = 非法 → 整通道丢弃
            b0[16 + i] = 0
        }
        writeChar(b0)
    }

    private fun writeZero() {
        runCatching { if (connected) writeB0(0, intArrayOf(0, 0, 0, 0), 30) }
    }

    // ---------------- 测试循环 ----------------

    private fun startTestLoop() {
        loop?.cancel()
        loop = scope.launch {
            val t0 = System.currentTimeMillis()
            val strength = minOf(capLevel, 40)
            while (true) {
                val el = System.currentTimeMillis() - t0
                val s = when {
                    el < 300 -> 0
                    el < 2_300 -> strength
                    else -> 0
                }
                writeB0(s, intArrayOf(10, 20, 30, 40), 30)
                if (el >= 2_600) break
                delay(100)
            }
            status = com.local.bambi.i18n.L.s(R.string.cy_test_done)
            delay(200)
            runCatching { gatt?.disconnect() }
            runCatching { gatt?.close() }
            gatt = null
            writeChar = null
            connected = false
            status = com.local.bambi.i18n.L.s(R.string.cy_disconnected2)
        }
    }

    // ---------------- 播放联动 ----------------

    /** 每 100ms 按时间轴给一帧；暂停/停止时持续归零。 */
    private fun startDrive() {
        loop?.cancel()
        status = com.local.bambi.i18n.L.s(R.string.cy_linked, capLevel)
        loop = scope.launch {
            val t0 = System.currentTimeMillis()
            var lastPulse = 0
            while (true) {
                val st = PlayerEngine.state.value
                if (!st.playing || st.current == null) {
                    writeB0(0, intArrayOf(0, 0, 0, 0), 30)
                    lastPulse = 0
                    delay(200)
                    continue
                }
                // 开头 3 秒把通道强度从 0 拉到上限，避免一上来猛一下
                val rampEl = System.currentTimeMillis() - t0
                val strength = if (rampEl < 3_000) {
                    (capLevel * rampEl / 3_000L).toInt()
                } else {
                    capLevel
                }

                val blob = st.current?.blob ?: ""
                val hit = Timeline.at(blob, st.positionMs)
                val level = hit?.first ?: 0
                val kind = hit?.second ?: 0

                // 目标脉冲强度：静默 0 / 说话按响度 / 强语气拉高
                val target = when (kind) {
                    0 -> 0
                    2 -> (level * 0.75f).toInt().coerceIn(20, 100)
                    else -> (level * 0.45f).toInt().coerceIn(0, 60)
                }
                // 上限每 100ms 最多 +6，下降可以快（安全优先）
                val pulse = if (target > lastPulse) minOf(target, lastPulse + 6) else target
                lastPulse = pulse

                val freq = when (kind) {
                    0 -> 120
                    2 -> 20
                    else -> 60
                }
                writeB0(strength, intArrayOf(pulse, pulse, pulse, pulse), freq)
                delay(100)
            }
        }
    }
}
