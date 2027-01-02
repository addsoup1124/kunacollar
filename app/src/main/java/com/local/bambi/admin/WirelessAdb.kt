package com.local.bambi.admin

import android.content.Context
import android.os.Build
import android.util.Base64
import android.util.Log
import com.local.bambi.security.CredentialVault
import com.local.bambi.security.SecretRead
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import io.github.muntashirakon.adb.android.AdbMdns
import org.bouncycastle.x509.X509V3CertificateGenerator
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Security
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.security.auth.x500.X500Principal

/**
 * 本机无线 ADB 客户端：用 Android 11+ 的「无线调试」端口，以 shell 身份激活设备所有者。
 *
 * 流程（对应界面上的三步）：
 *   ① 用户在系统里打开无线调试；
 *   ② 点「使用配对码配对设备」，把通知栏里的 6 位配对码填进 App；这里通过 mDNS 找到配对端口后配对；
 *   ③ 连接已配对的 ADB 端口（mDNS `_adb-tls-connect._tcp`），拿到 uid=2000(shell) 的 shell，执行：
 *        settings put secure user_setup_complete 0
 *        CLASSPATH=/data/local/tmp/bambi-owner-<随机>.jar app_process /system/bin RefreshSetup 0
 *        dpm set-device-owner --user 0 com.local.bambi/com.local.bambi.admin.BambiDeviceAdminReceiver
 *        settings put secure user_setup_complete 1
 *        CLASSPATH=/data/local/tmp/bambi-owner-<随机>.jar app_process /system/bin RefreshSetup 0
 *      其中「user_setup_complete 先置 0 再调隐藏 API forceUpdateUserSetupComplete」是 Android 12+
 *      免清账号的绕过（同 Dhizuku / OwnDroid / WebviewKiosk 的做法）。
 *
 * 只在后台线程调用（所有方法都是阻塞的）。
 */
object WirelessAdb {

    private const val TAG = "WirelessAdb"
    private const val PREFS = "bambi_owner_key"
    private const val KEY_PRIV = "priv"
    private const val KEY_CERT = "cert"
    private const val HELPER_ASSET = "owner_shell.jar"

    /** [AbsAdbConnectionManager] 的简单实现：提供固定密钥对的 RSA 身份。 */
    private class Manager(
        private val priv: PrivateKey,
        private val cert: Certificate,
    ) : AbsAdbConnectionManager() {
        init {
            setApi(Build.VERSION.SDK_INT)
            setTimeout(20, TimeUnit.SECONDS)
            setThrowOnUnauthorised(false)
        }

        override fun getPrivateKey(): PrivateKey = priv
        override fun getCertificate(): Certificate = cert
        override fun getDeviceName(): String = "bambi-reminder"
    }

    private fun newManager(ctx: Context): AbsAdbConnectionManager {
        val (priv, cert) = loadOrCreateKey(ctx)
        return Manager(priv, cert)
    }

    /**
     * 读取（或首次生成）ADB 用的 RSA 密钥与自签证书。
     *
     * 每次安装随机生成，只以 Android Keystore AES-256-GCM 密文保存在本应用私有 SharedPreferences；
     * 旧明文键读取时迁移，验证密文能解回原文后才删旧值。迁移/解密失败绝不默默生成新密钥（会丢配对）。
     */
    private fun loadOrCreateKey(ctx: Context): Pair<PrivateKey, Certificate> {
        // X509V3CertificateGenerator 内部用 "BC" 这个 Provider 名签名；不注册就会
        // NoSuchAlgorithmException: no such algorithm: SHA256WithRSAEncryption for provider BC
        runCatching {
            // Android 自带一个同名的精简版 "BC" Provider（没有 RSA 签名算法），
            // 直接 getProvider("BC") != null 会误以为已注册。替换成完整版 BC。
            val existing = Security.getProvider("BC")
            if (existing == null || existing.javaClass.name != BouncyCastleProvider::class.java.name) {
                if (existing != null) Security.removeProvider("BC")
                Security.addProvider(BouncyCastleProvider())
            }
        }.onFailure { Log.w(TAG, "add BC provider failed: ${it.message}") }
        val sp = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val privRead = CredentialVault.read(sp, KEY_PRIV)
        val certRead = CredentialVault.read(sp, KEY_CERT)
        when {
            privRead is SecretRead.Unreadable || certRead is SecretRead.Unreadable ->
                failActivation(
                    ActivationStage.ADB_KEY_UNREADABLE,
                    "已保存的无线调试密钥无法解密（Android Keystore 密钥丢失或密文损坏）；请在系统无线调试里取消已配对设备后重新配对，不要清除应用数据",
                )
            privRead is SecretRead.Value && certRead is SecretRead.Value -> {
                val parsed = runCatching {
                    val priv = KeyFactory.getInstance("RSA").generatePrivate(
                        PKCS8EncodedKeySpec(Base64.decode(privRead.value, Base64.NO_WRAP))
                    )
                    val cert = CertificateFactory.getInstance("X.509").generateCertificate(
                        ByteArrayInputStream(Base64.decode(certRead.value, Base64.NO_WRAP))
                    )
                    priv to cert
                }.getOrNull()
                if (parsed != null) return parsed
                failActivation(
                    ActivationStage.ADB_KEY_UNREADABLE,
                    "已保存的无线调试密钥无法解析；请在系统无线调试里取消已配对设备后重新配对",
                )
            }
            privRead !is SecretRead.Missing || certRead !is SecretRead.Missing ->
                failActivation(
                    ActivationStage.ADB_KEY_UNREADABLE,
                    "无线调试密钥存储不完整（只有私钥或证书之一）；请重新配对恢复",
                )
        }
        // 只有两处都确实没有记录（全新安装）才生成新密钥。
        val gen = KeyPairGenerator.getInstance("RSA")
        gen.initialize(2048)
        val kp = gen.generateKeyPair()
        val now = System.currentTimeMillis()
        @Suppress("DEPRECATION")
        val certGen = X509V3CertificateGenerator()
        val dn = X500Principal("CN=bambi-reminder")
        certGen.setSerialNumber(BigInteger.valueOf(now))
        certGen.setIssuerDN(dn)
        certGen.setSubjectDN(dn)
        certGen.setNotBefore(Date(now - 24L * 3600_000L))
        certGen.setNotAfter(Date(now + 20L * 365 * 24 * 3600_000L))
        certGen.setPublicKey(kp.public)
        // BC 1.81 的 Provider 不认 "SHA256WithRSAEncryption" 这个旧别名，用标准名
        certGen.setSignatureAlgorithm("SHA256withRSA")
        @Suppress("DEPRECATION")
        val cert = certGen.generateX509Certificate(kp.private)
        val saved = CredentialVault.writeAll(
            sp,
            mapOf(
                KEY_PRIV to Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP),
                KEY_CERT to Base64.encodeToString(cert.encoded, Base64.NO_WRAP),
            ),
            synchronous = true,
        )
        if (!saved) {
            failActivation(
                ActivationStage.ADB_KEY_STORAGE_FAILED,
                "无法用 Android Keystore 加密保存无线调试密钥，已中止（不会写入明文）；请重试",
            )
        }
        return kp.private to cert
    }

    /**
     * 通过 mDNS 找某个 ADB 服务（配对 / 连接）的端口。
     * 只取端口：主机一律走环回（见 [AdbEndpointPolicy]），mDNS 返回的 Wi-Fi IP 不再使用。
     * 部分网络丢 mDNS 广播时这里会等满超时返回 null，由界面读到的端口兜底。
     */
    private fun discoverPort(ctx: Context, serviceType: String, timeoutMs: Long): Int? {
        val latch = CountDownLatch(1)
        val portRef = AtomicInteger(-1)
        val mdns = AdbMdns(ctx.applicationContext, serviceType) { _: InetAddress?, port: Int ->
            if (port > 0) {
                portRef.set(port)
                latch.countDown()
            }
        }
        mdns.start()
        try {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return null
            val port = portRef.get()
            if (port <= 0) return null
            return port
        } finally {
            mdns.stop()
        }
    }

    /** 手动填写的「IP:端口」。 */
    data class Endpoint(val host: String, val port: Int)

    /**
     * 解析手动填写的「IP:端口」「[IPv6]:端口」，也接受只填端口（等价 `localhost:端口`）。
     * 只做格式校验（端口 1..65535），不校验连通性。
     */
    fun parseEndpoint(raw: String?): Endpoint? =
        AdbEndpointPolicy.parse(raw)?.let { Endpoint(it.host, it.port) }

    /** 提前生成/加载本应用的 ADB 密钥，避免第一次配对时 RSA 生成耗掉系统配对弹窗的存活时间。 */
    fun warmUp(ctx: Context) {
        runCatching { loadOrCreateKey(ctx.applicationContext) }
            .onFailure { Log.w(TAG, "warmUp adb key failed: ${it.message}") }
    }

    /**
     * 配对：先打开系统「使用配对码配对设备」弹窗，再调这个。
     *
     * [rawAddress] 非空时只取其中的端口（来自用户抄下 / AutoPilot 从配对弹窗读到的端口），
     * 不依赖 mDNS —— 部分路由器丢 mDNS 广播、禁止客户端互访或 Android 16 本地网络保护
     * 都会让发现 / 回连本机 Wi-Fi IP 失败。
     * [rawAddress] 为空时才用 mDNS 发现端口。
     * 无论端口从哪来，都连 `localhost:<port>`（失败再试 `127.0.0.1:<port>`）：
     * adbd 就在本机，环回不经过 Wi-Fi 网络。
     * 系统配对码弹窗必须保持打开：关闭/切走后配对端口会失效（系统行为）。
     * 错误文本带机器可读前缀，方便 AutoPilot 映射成用户文案；不包含 6 位配对码。
     */
    fun pair(ctx: Context, code: String, rawAddress: String? = null): Result<Unit> = runCatching {
        lastPairTarget = ""
        val cleanCode = code.filter { it.isDigit() }
        if (cleanCode.length != 6) failActivation(ActivationStage.PAIR_BAD_CODE, "BAMBI_PAIR_BAD_CODE")
        val manual = if (rawAddress.isNullOrBlank()) null else AdbEndpointPolicy.parse(rawAddress)
        if (!rawAddress.isNullOrBlank() && manual == null) failActivation(ActivationStage.PAIR_BAD_ADDRESS, "BAMBI_PAIR_BAD_ADDRESS")
        val port = manual?.port
            ?: discoverPort(ctx, AdbMdns.SERVICE_TYPE_TLS_PAIRING, 20_000)
            ?: failActivation(ActivationStage.PAIR_NO_MDNS, "BAMBI_PAIR_NO_MDNS 没有发现配对端口")
        val manager = newManager(ctx)
        var lastError: Throwable? = null
        var rejectedAt = ""
        for (host in AdbEndpointPolicy.LOOPBACK_CANDIDATES) {
            lastPairTarget = "$host:$port"
            Log.i(TAG, "pairing $lastPairTarget manual=${manual != null}")
            lastError = null
            val ok = try {
                manager.pair(host, port, cleanCode)
            } catch (t: Throwable) {
                lastError = t
                false
            }
            if (ok) return@runCatching
            if (lastError == null) rejectedAt = lastPairTarget
        }
        val err = lastError
        if (err != null) {
            failActivation(ActivationStage.PAIR_ERROR, "BAMBI_PAIR_ERROR ${err.javaClass.simpleName}: ${err.message ?: ""}")
        } else {
            failActivation(ActivationStage.PAIR_REJECTED, "BAMBI_PAIR_REJECTED ${rejectedAt.ifEmpty { lastPairTarget }}")
        }
    }

    /** 最近一次配对/连接地址（诊断用，不含配对码）。 */
    @Volatile
    var lastPairTarget: String = ""
        private set

    @Volatile
    var lastConnectTarget: String = ""
        private set

    private fun connectReady(ctx: Context, rawAddress: String? = null): AbsAdbConnectionManager {
        var lastError: String? = null
        val explicit = if (rawAddress.isNullOrBlank()) null else {
            AdbEndpointPolicy.parse(rawAddress)
                ?: failActivation(ActivationStage.CONNECT_BAD_ADDRESS, "BAMBI_CONNECT_BAD_ADDRESS")
        }
        // 无线调试的 TLS 端口：显式给的端口（界面读到的 / 用户填的）优先；
        // 否则用 mDNS 只发现端口。主机一律走环回：adbd 与 App 同机。
        val tlsPort = explicit?.port
            ?: discoverPort(ctx, AdbMdns.SERVICE_TYPE_TLS_CONNECT, 15_000)
        if (tlsPort != null) {
            for (host in AdbEndpointPolicy.LOOPBACK_CANDIDATES) {
                val m = newManager(ctx)
                lastConnectTarget = "$host:$tlsPort"
                val ok = runCatching {
                    m.connect(host, tlsPort)
                }.fold(
                    onSuccess = { it },
                    onFailure = { e ->
                        lastError = e.message ?: e.javaClass.simpleName
                        false
                    },
                )
                if (ok && m.isConnected) return m
                if (lastError == null) lastError = "connect returned false"
            }
        }
        // 个别 ROM 只暴露明文 adb 端口，自动发现失败后再试一次 TCP 自动连接。
        // 显式给了地址时只连这个端口（系统无线调试的端口是 TLS）。
        if (explicit == null) {
            val m = newManager(ctx)
            lastConnectTarget = "mdns:adb"
            val ok = runCatching {
                m.connectTcp(ctx.applicationContext, 8_000)
            }.fold(
                onSuccess = { it },
                onFailure = { e ->
                    lastError = e.message ?: e.javaClass.simpleName
                    false
                },
            )
            if (ok && m.isConnected) return m
            if (lastError == null) lastError = "connect returned false"
        }
        failActivation(
            ActivationStage.CONNECT_FAILED,
            "BAMBI_CONNECT_FAILED 连接无线调试失败（${lastError ?: "没有发现 ADB 端口"}）：确认无线调试已打开，且已配对",
        )
    }

    /** 执行一条 shell 命令并读完整输出（`shell:cmd` 在命令结束后由 adbd 关闭流）。 */
    private fun shell(m: AbsAdbConnectionManager, cmd: String): String {
        val stream: AdbStream = m.openStream("shell:$cmd")
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        val inp = stream.openInputStream()
        // 兜底：libadb 曾在对端关闭后偶发卡在 wait()（读线程永远不返回）。
        // 30 秒还没读完就关流，让 read 抛 "Stream closed."（下面按 EOF 处理），不把整个激活线程挂死。
        val watchdog = java.util.Timer("bambi-adb-watchdog", true)
        try {
            watchdog.schedule(object : java.util.TimerTask() {
                override fun run() {
                    Log.w(TAG, "shell timeout, closing stream")
                    runCatching { stream.close() }
                }
            }, 30_000L)
            while (true) {
                // libadb 的 AdbStream 在对端关闭后、队列已读完时会抛 IOException("Stream closed.")
                // 而不是返回 -1（isClosed 的竞态）；这里把它当作 EOF。
                val n = try {
                    inp.read(buf)
                } catch (e: java.io.IOException) {
                    if (e.message?.contains("Stream closed") == true) break else throw e
                }
                if (n < 0) break
                out.write(buf, 0, n)
            }
        } finally {
            watchdog.cancel()
        }
        return out.toString("UTF-8")
    }

    /** 测试按钮：连上后执行 id，返回 uid=... 那一行。 */
    fun test(ctx: Context): Result<String> = runCatching {
        val m = connectReady(ctx)
        try {
            shell(m, "id").trim()
        } finally {
            runCatching { m.disconnect() }
        }
    }

    fun activate(
        ctx: Context,
        mode: DeviceOwner.AdminMode = DeviceOwner.modePref(ctx),
        allowPrivateSpaceRemoval: Boolean = false,
        rawConnectAddress: String? = null,
        /** 切换模式时，在配对/检查/推送助手都完成之后、真正写入 dpm 之前调用（用来最后才释放旧身份）。 */
        beforeSetOwner: (() -> Unit)? = null,
        /** 模式切换时释放掉的旧身份；目标失败后在同一会话里尝试回滚，避免无 owner 窗口。 */
        fallbackMode: DeviceOwner.AdminMode? = null,
        /** 可选结构化执行器（Shizuku UserService 白名单）；非空时跳过无线 ADB 连接。 */
        external: ActivationShell? = null,
    ): Result<Unit> = runCatching {
        val m = if (external == null) connectReady(ctx, rawConnectAddress) else null
        val sh: ActivationShell = external ?: AdbActivationShell(m!!)
        var helperRemote: String? = null
        var setupZeroedWhileOwned = false
        var markerSaved = false
        var restoreAction: (() -> Boolean)? = null
        try {
            val idOut = sh.getIdentity()
            if (!idOut.contains("uid=2000") && !idOut.contains("uid=0")) {
                failActivation(ActivationStage.SHELL_UID_NOT_2000, "ADB 身份异常：${idOut.trim().take(120)}")
            }

            // 标准模式(DO)与 Android 15+ 私密空间不能共存；在改任何系统设置、写 helper、设 DO 之前先查。
            if (mode == DeviceOwner.AdminMode.DO && !allowPrivateSpaceRemoval && sh.hasPrivateSpace()) {
                failActivation(ActivationStage.DO_PRIVATE_SPACE_BLOCKED, "BAMBI_DO_PRIVATE_SPACE")
            }

            // 改 0 前读取原始值（不假设一定是 1）；非法值直接中止，尚未改系统设置。
            val pendingOriginal = if (SetupRecoveryStore.isPending(ctx)) SetupRecoveryStore.original(ctx) else null
            val originalSetup = SetupRecoveryPolicy.originalForRetry(sh.getSetupComplete(), pendingOriginal) ?: failActivation(
                ActivationStage.SETUP_STATE_QUERY_FAILED,
                "无法读取 user_setup_complete（原值需为 0 / 1 / 未设置），已中止激活，尚未修改系统设置",
            )

            fun ensureRecoveryMarker() {
                if (markerSaved) return
                if (SetupRecoveryStore.isPending(ctx) && SetupRecoveryStore.original(ctx) == originalSetup) {
                    markerSaved = true
                    return
                }
                if (!SetupRecoveryStore.markPending(ctx, originalSetup)) {
                    failActivation(
                        ActivationStage.SETUP_RECOVERY_MARK_FAILED,
                        "无法保存 user_setup_complete 的恢复标记，已中止激活，尚未修改系统设置",
                    )
                }
                markerSaved = true
            }

            /** 写回原始值（null 用 delete）并 RefreshSetup；两步都成功才清恢复标记。 */
            fun restoreOriginalSetup(): Boolean {
                val helper = helperRemote ?: return false
                val setupOk = runCatching {
                    when (originalSetup) {
                        "1" -> sh.setSetupComplete(1)
                        "0" -> sh.setSetupComplete(0)
                        "null" -> sh.deleteSetupComplete()
                        else -> false
                    }
                }.getOrDefault(false)
                if (!setupOk) return false
                val refreshOk = runCatching { sh.refreshSetup(helper) }.getOrDefault(false)
                if (!refreshOk) return false
                setupZeroedWhileOwned = false
                if (SetupRecoveryStore.clear(ctx)) markerSaved = false
                return true
            }
            restoreAction = { restoreOriginalSetup() }

            val helperBytes = ctx.assets.open(HELPER_ASSET).use { it.readBytes() }
            helperRemote = sh.installHelper(helperBytes)
                ?: failActivation(ActivationStage.HELPER_PUSH_FAILED, "写入激活助手失败（随机临时文件 / chmod 600）")

            val ownerStage = if (mode == DeviceOwner.AdminMode.DO) ActivationStage.DO_COMMAND_FAILED else ActivationStage.PO_COMMAND_FAILED
            if (beforeSetOwner != null) {
                // 无 owner 窗口优化：把 user_setup_complete=0 与第一次 RefreshSetup 提前到旧 owner 还在时执行。
                ensureRecoveryMarker()
                setupZeroedWhileOwned = true
                if (!sh.setSetupComplete(0)) {
                    failActivation(ActivationStage.SWITCH_PREP_FAILED, "BAMBI_SWITCH_PREP_FAILED 无法把 user_setup_complete 置 0")
                }
                if (!sh.refreshSetup(helperRemote!!)) {
                    failActivation(ActivationStage.SWITCH_PREP_FAILED, "BAMBI_SWITCH_PREP_FAILED RefreshSetup 失败")
                }
                beforeSetOwner.invoke()
                val out = sh.setOwner(mode)
                Log.i(TAG, "activate target output: ${out.replace("\n", " | ").take(400)}")
                if (!out.contains("Success")) {
                    if (fallbackMode != null && fallbackMode != mode) {
                        Log.w(TAG, "target mode failed; rollback to $fallbackMode")
                        val rbSetup = runCatching {
                            sh.setSetupComplete(0) && sh.refreshSetup(helperRemote!!)
                        }.getOrDefault(false)
                        val rbOwner = runCatching { sh.setOwner(fallbackMode) }.getOrDefault("")
                        val rbRestored = restoreOriginalSetup()
                        Log.i(TAG, "rollback output: setup=$rbSetup restored=$rbRestored ${rbOwner.replace("\n", " | ").take(400)}")
                        if (rbOwner.contains("Success")) {
                            val wantState = when (fallbackMode) {
                                DeviceOwner.AdminMode.DO -> DeviceOwner.OwnerState.DO
                                DeviceOwner.AdminMode.PO -> DeviceOwner.OwnerState.PO
                            }
                            var ownerBack = false
                            for (i in 0 until 12) {
                                if (DeviceOwner.ownerState(ctx) == wantState) {
                                    ownerBack = true
                                    break
                                }
                                Thread.sleep(300)
                            }
                            var blockedBack = false
                            if (ownerBack) {
                                for (i in 0 until 5) {
                                    if (DeviceOwner.setUninstallBlocked(ctx, true)) {
                                        blockedBack = true
                                        break
                                    }
                                    Thread.sleep(300)
                                }
                            }
                            if (ownerBack && blockedBack) {
                                failActivation(
                                    ActivationStage.SWITCH_ROLLBACK_OK,
                                    "BAMBI_SWITCH_ROLLBACK_OK\n" + out.trim().take(1200),
                                )
                            }
                            failActivation(
                                ActivationStage.SWITCH_ROLLBACK_INCOMPLETE,
                                "BAMBI_SWITCH_ROLLBACK_INCOMPLETE ownerBack=$ownerBack blockedBack=$blockedBack\n" +
                                    out.trim().take(1200) + "\nROLLBACK:\n" + rbOwner.trim().take(1200),
                            )
                        }
                        failActivation(
                            ActivationStage.SWITCH_ROLLBACK_FAILED,
                            "BAMBI_SWITCH_ROLLBACK_FAILED\n" +
                                out.trim().take(1200) + "\nROLLBACK:\n" + rbOwner.trim().take(1200),
                        )
                    }
                    failActivation(ownerStage, out.trim().take(1500).ifBlank { "dpm 没有返回成功" })
                }
                if (!restoreOriginalSetup()) {
                    Log.w(TAG, "user_setup_complete restore not verified; recovery marker kept")
                }
            } else {
                ensureRecoveryMarker()
                setupZeroedWhileOwned = true
                if (!sh.setSetupComplete(0)) {
                    failActivation(ownerStage, "无法把 user_setup_complete 置 0")
                }
                if (!sh.refreshSetup(helperRemote!!)) {
                    failActivation(ownerStage, "RefreshSetup（置 0 后）失败")
                }
                val out = sh.setOwner(mode)
                Log.i(TAG, "activate output: ${out.replace("\n", " | ").take(400)}")
                if (!out.contains("Success")) {
                    failActivation(ownerStage, out.trim().take(1500).ifBlank { "dpm 没有返回成功" })
                }
                if (!restoreOriginalSetup()) {
                    Log.w(TAG, "user_setup_complete restore not verified; recovery marker kept")
                }
            }

            // 戴上项圈的同时尝试补齐权限（走同一结构化执行器）；失败只记日志，不影响 owner 激活。
            runCatching {
                val grantOut = sh.grantActivationPermissions(ctx.packageName)
                Log.i(TAG, "grant output: ${grantOut.replace("\n", " | ").take(300)}")
            }.onFailure { Log.w(TAG, "grant permissions failed: ${it.message}") }
        } finally {
            if (setupZeroedWhileOwned) {
                runCatching {
                    if (restoreAction?.invoke() != true) {
                        Log.w(TAG, "finally restore user_setup_complete not verified; recovery marker kept")
                    }
                }
            }
            helperRemote?.let { p -> runCatching { sh.deleteHelper(p) } }
            if (m != null) {
                // 无线调试只用于这一次激活：无论成败都关掉，不留着开放 ADB 端口
                runCatching { sh.disableWirelessAdb() }
                runCatching { m.disconnect() }
            }
        }

        // dpm 已经成功，但当前进程的 DevicePolicyManager 缓存可能慢半拍：轮询确认。
        var owner = false
        for (i in 0 until 12) {
            if (DeviceOwner.currentMode(ctx) == mode) {
                owner = true
                break
            }
            Thread.sleep(300)
        }
        if (!owner) failActivation(
            ActivationStage.OWNER_VERIFY_FAILED,
            if (mode == DeviceOwner.AdminMode.PO) "dpm 返回成功，但本应用还不是主用户 Profile Owner"
            else "dpm 返回成功，但本应用还不是设备所有者",
        )
        if (!DeviceOwner.setUninstallBlocked(ctx, true)) failActivation(
            ActivationStage.UNINSTALL_BLOCK_FAILED,
            "设备所有者已激活，但开启防卸载失败",
        )
    }

    /** 本机无线 ADB 的结构化执行器：内部仍走固定 shell 脚本，但参数由服务端代码限定。 */
    private class AdbActivationShell(private val m: AbsAdbConnectionManager) : ActivationShell {
        private fun ok(out: String, marker: String) = out.contains("$marker=0")

        override fun getIdentity(): String = shell(m, "id")
        override fun hasPrivateSpace(): Boolean = PrivateSpacePolicy.hasPrivateSpace(shell(m, "dumpsys user"))
        override fun getSetupComplete(): String = shell(m, "settings get secure user_setup_complete")
        override fun setSetupComplete(value: Int): Boolean {
            if (value !in 0..1) return false
            return ok(shell(m, "settings put secure user_setup_complete $value; echo BAMBI_RC_SETUP_VAL=\$?"), "BAMBI_RC_SETUP_VAL")
        }
        override fun deleteSetupComplete(): Boolean =
            ok(shell(m, "settings delete secure user_setup_complete; echo BAMBI_RC_SETUP_DEL=\$?"), "BAMBI_RC_SETUP_DEL")
        override fun refreshSetup(helperPath: String): Boolean =
            ok(shell(m, "CLASSPATH=$helperPath app_process /system/bin RefreshSetup 0; echo BAMBI_RC_REFRESH_VAL=\$?"), "BAMBI_RC_REFRESH_VAL")

        override fun installHelper(data: ByteArray): String? {
            val path = SetupRecoveryPolicy.newHelperRemotePath()
            val b64 = Base64.encodeToString(data, Base64.NO_WRAP)
            val pushOut = shell(
                m,
                "echo '$b64' | base64 -d > $path; echo BAMBI_RC_WRITE=\$?; " +
                    "chmod 600 $path; echo BAMBI_RC_CHMOD=\$?; ls -l $path",
            )
            if (pushOut.contains("BAMBI_RC_WRITE=0") && pushOut.contains("BAMBI_RC_CHMOD=0") && pushOut.contains(path)) {
                return path
            }
            // 个别 ROM 没有 base64：退回直接往 shell 流里写文件（cat > 随机临时路径）
            runCatching {
                val st = m.openStream("shell:cat > $path")
                st.openOutputStream().use { os ->
                    os.write(data)
                    os.flush()
                }
                st.close()
            }
            val check = shell(m, "chmod 600 $path; echo BAMBI_RC_CHMOD=\$?; ls -l $path")
            if (check.contains("BAMBI_RC_CHMOD=0") && check.contains(path)) return path
            runCatching { shell(m, "rm -f $path") }
            return null
        }

        override fun setOwner(mode: DeviceOwner.AdminMode): String =
            shell(m, ownerCommandFor(mode) + "echo \"DOUT=\$OUT\"; echo \"POUT=\$OUT2\"; echo \"DRC=\$RC\"")

        override fun grantActivationPermissions(packageName: String): String = shell(m, grantCommand(packageName))
        override fun disableWirelessAdb(): Boolean =
            ok(shell(m, "settings put global adb_wifi_enabled 0; echo BAMBI_RC_WIFI_OFF=\$?"), "BAMBI_RC_WIFI_OFF")
        override fun deleteHelper(helperPath: String) { shell(m, "rm -f $helperPath") }
    }

    private fun failActivation(stage: String, message: String): Nothing =
        throw ActivationFailure(stage, message)

    private fun ownerCommandFor(mode: DeviceOwner.AdminMode): String = when (mode) {
        DeviceOwner.AdminMode.DO ->
            "echo BAMBI_STEP=DO_SET_DEVICE_OWNER; " +
                "OUT=\$(dpm set-device-owner --user 0 ${DeviceOwner.COMPONENT} 2>&1); RC=\$?; " +
                "echo BAMBI_RC_DPM=\$RC; "
        DeviceOwner.AdminMode.PO ->
            "echo BAMBI_STEP=PO_SET_ACTIVE_ADMIN; " +
                "OUT=\$(dpm set-active-admin --user 0 ${DeviceOwner.COMPONENT} 2>&1); " +
                "echo BAMBI_RC_ACTIVE=\$?; " +
                "echo BAMBI_STEP=PO_SET_PROFILE_OWNER; " +
                "OUT2=\$(dpm set-profile-owner --user 0 ${DeviceOwner.COMPONENT} 2>&1); RC=\$?; " +
                "echo BAMBI_RC_DPM=\$RC; "
    }

    /** 激活成功后尝试补齐权限（固定命令，pkg 来自本应用包名）。 */
    private fun grantCommand(pkg: String): String =
        "pm grant $pkg android.permission.POST_NOTIFICATIONS; " +
            "pm grant $pkg android.permission.CAMERA; " +
            "pm grant $pkg android.permission.ACCESS_FINE_LOCATION; " +
            "pm grant $pkg android.permission.ACCESS_COARSE_LOCATION; " +
            "pm grant $pkg android.permission.BLUETOOTH_CONNECT; " +
            "pm grant $pkg android.permission.BLUETOOTH_SCAN; " +
            "pm grant $pkg android.permission.READ_MEDIA_AUDIO; " +
            "pm grant $pkg android.permission.READ_EXTERNAL_STORAGE; " +
            "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS; " +
            "appops set $pkg SYSTEM_ALERT_WINDOW allow; " +
            "appops set $pkg WRITE_SETTINGS allow; " +
            "appops set $pkg GET_USAGE_STATS allow; " +
            "appops set $pkg SCHEDULE_EXACT_ALARM allow; " +
            "appops set $pkg USE_FULL_SCREEN_INTENT allow; " +
            "cmd notification allow_dnd $pkg; " +
            "dumpsys deviceidle whitelist +$pkg; " +
            "echo GRANT_DONE"
}
