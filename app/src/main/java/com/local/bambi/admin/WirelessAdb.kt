package com.local.bambi.admin

import android.content.Context
import android.os.Build
import android.util.Base64
import android.util.Log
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
import java.util.concurrent.atomic.AtomicReference
import javax.security.auth.x500.X500Principal

/**
 * 本机无线 ADB 客户端：用 Android 11+ 的「无线调试」端口，以 shell 身份激活设备所有者。
 *
 * 流程（对应界面上的三步）：
 *   ① 用户在系统里打开无线调试；
 *   ② 点「使用配对码配对设备」，把通知栏里的 6 位配对码填进 App；这里通过 mDNS 找到配对端口后配对；
 *   ③ 连接已配对的 ADB 端口（mDNS `_adb-tls-connect._tcp`），拿到 uid=2000(shell) 的 shell，执行：
 *        settings put secure user_setup_complete 0
 *        CLASSPATH=/data/local/tmp/bambi-owner.jar app_process /system/bin RefreshSetup 0
 *        dpm set-device-owner --user 0 com.local.bambi/com.local.bambi.admin.BambiDeviceAdminReceiver
 *        settings put secure user_setup_complete 1
 *        CLASSPATH=/data/local/tmp/bambi-owner.jar app_process /system/bin RefreshSetup 0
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
    private const val HELPER_REMOTE = "/data/local/tmp/bambi-owner.jar"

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
     * 每次安装随机生成并保存在本应用私有 SharedPreferences 里；不放进 APK 内置的固定密钥，
     * 避免 APK 被拆包后别人用同一把私钥冒充本机 ADB 主机。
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
        val privB64 = sp.getString(KEY_PRIV, null)
        val certB64 = sp.getString(KEY_CERT, null)
        if (privB64 != null && certB64 != null) {
            runCatching {
                val priv = KeyFactory.getInstance("RSA").generatePrivate(
                    PKCS8EncodedKeySpec(Base64.decode(privB64, Base64.NO_WRAP))
                )
                val cert = CertificateFactory.getInstance("X.509").generateCertificate(
                    ByteArrayInputStream(Base64.decode(certB64, Base64.NO_WRAP))
                )
                return priv to cert
            }.onFailure { Log.w(TAG, "stored adb key unreadable: ${it.message}") }
        }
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
        sp.edit()
            .putString(KEY_PRIV, Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP))
            .putString(KEY_CERT, Base64.encodeToString(cert.encoded, Base64.NO_WRAP))
            .apply()
        return kp.private to cert
    }

    /** 通过 mDNS 找某个 ADB 服务（配对 / 连接）的 host:port。 */
    private fun discover(ctx: Context, serviceType: String, timeoutMs: Long): Pair<String, Int>? {
        val latch = CountDownLatch(1)
        val hostRef = AtomicReference<String?>(null)
        val portRef = AtomicInteger(-1)
        val mdns = AdbMdns(ctx.applicationContext, serviceType) { host: InetAddress?, port: Int ->
            val addr = host?.hostAddress
            if (addr != null && port > 0) {
                hostRef.set(addr)
                portRef.set(port)
                latch.countDown()
            }
        }
        mdns.start()
        try {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return null
            val host = hostRef.get() ?: return null
            val port = portRef.get()
            if (port <= 0) return null
            return host to port
        } finally {
            mdns.stop()
        }
    }

    /** 手动填写的「IP:端口」。 */
    data class Endpoint(val host: String, val port: Int)

    /**
     * 解析手动填写的「IP:端口」或「[IPv6]:端口」；不合法返回 null。
     * 只做格式校验（端口 1..65535），不校验连通性。
     */
    fun parseEndpoint(raw: String?): Endpoint? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        val host: String
        val portText: String
        if (s.startsWith("[")) {
            val close = s.indexOf(']')
            if (close <= 1 || close + 2 > s.length || s[close + 1] != ':') return null
            host = s.substring(1, close)
            portText = s.substring(close + 2)
        } else {
            val i = s.lastIndexOf(':')
            if (i <= 0) return null
            host = s.substring(0, i)
            portText = s.substring(i + 1)
        }
        if (host.isBlank() || host.any { it.isWhitespace() }) return null
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        return Endpoint(host, port)
    }

    /** 提前生成/加载本应用的 ADB 密钥，避免第一次配对时 RSA 生成耗掉系统配对弹窗的存活时间。 */
    fun warmUp(ctx: Context) {
        runCatching { loadOrCreateKey(ctx.applicationContext) }
            .onFailure { Log.w(TAG, "warmUp adb key failed: ${it.message}") }
    }

    /**
     * 配对：先打开系统「使用配对码配对设备」弹窗，再调这个。
     *
     * [rawAddress] 非空时直接用用户抄下来的「IP:端口」（配对弹窗上显示的地址和端口），
     * 不依赖 mDNS —— 部分路由器 / Android 16 本地网络保护会拦掉 mDNS 发现。
     * 系统配对码弹窗必须保持打开：关闭/切走后配对端口会失效（系统行为）。
     * 错误文本带机器可读前缀，方便 AutoPilot 映射成用户文案；不包含 6 位配对码。
     */
    fun pair(ctx: Context, code: String, rawAddress: String? = null): Result<Unit> = runCatching {
        lastPairTarget = ""
        val cleanCode = code.filter { it.isDigit() }
        if (cleanCode.length != 6) failActivation(ActivationStage.PAIR_BAD_CODE, "BAMBI_PAIR_BAD_CODE")
        val manual = if (rawAddress.isNullOrBlank()) null else parseEndpoint(rawAddress)
        if (!rawAddress.isNullOrBlank() && manual == null) failActivation(ActivationStage.PAIR_BAD_ADDRESS, "BAMBI_PAIR_BAD_ADDRESS")
        val (host, port) = manual?.let { it.host to it.port }
            ?: discover(ctx, AdbMdns.SERVICE_TYPE_TLS_PAIRING, 20_000)
            ?: failActivation(ActivationStage.PAIR_NO_MDNS, "BAMBI_PAIR_NO_MDNS 没有发现配对端口")
        lastPairTarget = "$host:$port"
        Log.i(TAG, "pairing $host:$port manual=${manual != null}")
        val manager = newManager(ctx)
        val ok = try {
            manager.pair(host, port, cleanCode)
        } catch (t: Throwable) {
            failActivation(ActivationStage.PAIR_ERROR, "BAMBI_PAIR_ERROR ${t.javaClass.simpleName}: ${t.message ?: ""}")
        }
        if (!ok) failActivation(ActivationStage.PAIR_REJECTED, "BAMBI_PAIR_REJECTED $host:$port")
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
            parseEndpoint(rawAddress) ?: failActivation(ActivationStage.CONNECT_BAD_ADDRESS, "BAMBI_CONNECT_BAD_ADDRESS")
        }
        // 无线调试走 TLS；个别 ROM 只暴露明文 adb 端口，自动发现失败后再试一次 TCP。
        // 手动填了连接地址时只连这个端口（系统无线调试的端口是 TLS）。
        val attempts = if (explicit != null) listOf(true) else listOf(true, false)
        for (tls in attempts) {
            val m = newManager(ctx)
            val ok = runCatching {
                if (explicit != null) {
                    lastConnectTarget = "${explicit.host}:${explicit.port}"
                    m.connect(explicit.host, explicit.port)
                } else {
                    if (tls) {
                        lastConnectTarget = "mdns:adb-tls-connect"
                        m.connectTls(ctx.applicationContext, 15_000)
                    } else {
                        lastConnectTarget = "mdns:adb"
                        m.connectTcp(ctx.applicationContext, 8_000)
                    }
                }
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

    /**
     * 激活设备所有者（并随后由界面调用 DeviceOwner.setUninstallBlocked(true)）。
     *
     * 整段 shell 脚本一次性执行：即使 dpm 失败，后面的恢复命令仍会跑，
     * 避免 user_setup_complete 留在 0。
     */
    fun activate(
        ctx: Context,
        mode: DeviceOwner.AdminMode = DeviceOwner.modePref(ctx),
        allowPrivateSpaceRemoval: Boolean = false,
        rawConnectAddress: String? = null,
        /** 切换模式时，在配对/检查/推送助手都完成之后、真正写入 dpm 之前调用（用来最后才释放旧身份）。 */
        beforeSetOwner: (() -> Unit)? = null,
        /**
         * 模式切换时释放掉的旧身份。目标模式激活失败后，在同一个无线 ADB 会话里
         * 尝试把它重新激活（回滚），避免 OEM 拒绝 DO 时留下「无 owner」的可卸载窗口。
         */
        fallbackMode: DeviceOwner.AdminMode? = null,

        /** 可选外部 shell（Shizuku 备用通道）。非空时跳过 connectReady/配对，用同一个激活脚本。 */
        externalShell: ((String) -> String)? = null,
    ): Result<Unit> = runCatching {
        val m = if (externalShell == null) connectReady(ctx, rawConnectAddress) else null
        val shellCall: (String) -> String = externalShell ?: { cmd -> shell(m!!, cmd) }
        var setupZeroedWhileOwned = false
        try {
            val idOut = shellCall( "id")
            if (!idOut.contains("uid=2000") && !idOut.contains("uid=0")) failActivation(ActivationStage.SHELL_UID_NOT_2000, "ADB 身份异常：${idOut.trim().take(120)}")

            // 标准模式(DO)与 Android 15+ 私密空间不能共存；在改任何系统设置、写 helper、设 DO 之前先查。
            // 正常 dpm 会以“多用户存在”拒绝设 DO，但下面的 user_setup_complete 绕过会让它设成功，
            // 所以必须先自己拦下，不能等系统移除已有私密空间。
            if (mode == DeviceOwner.AdminMode.DO && !allowPrivateSpaceRemoval) {
                val userDump = shellCall( "dumpsys user")
                // 注意：dumpsys user 末尾的 user-type 注册表固定列出 android.os.usertype.profile.PRIVATE，
                // 不能用全文 contains（会把没有私密空间的设备全部误判）。只匹配“已创建用户”的 Type 行；
                // label 匹配也只允许出现在 UserInfo{...} 行里。
                val hasPrivateSpace =
                    Regex("(?im)^\\s*Type:\\s*android\\.os\\.usertype\\.profile\\.PRIVATE\\b")
                        .containsMatchIn(userDump) ||
                        userDump.lineSequence().any { line ->
                            line.trimStart().startsWith("UserInfo{") &&
                                (line.contains("Private Space", ignoreCase = true) || line.contains("私密空间"))
                        }
                Log.i(TAG, "pre-DO private-space check: $hasPrivateSpace")
                if (hasPrivateSpace) failActivation(ActivationStage.DO_PRIVATE_SPACE_BLOCKED, "BAMBI_DO_PRIVATE_SPACE")
            }

            val helper = ctx.assets.open(HELPER_ASSET).use { it.readBytes() }
            val b64 = Base64.encodeToString(helper, Base64.NO_WRAP)
            val pushOut = shellCall( "echo '$b64' | base64 -d > $HELPER_REMOTE; ls -l $HELPER_REMOTE")
            if (!pushOut.contains("bambi-owner.jar")) {
                if (externalShell != null) {
                    failActivation(ActivationStage.HELPER_PUSH_FAILED, "写入激活助手失败：${pushOut.trim().take(160)}")
                }
                // 个别 ROM 没有 base64：退回直接往 shell 流里写文件（cat > 文件）
                val st = m!!.openStream("shell:cat > $HELPER_REMOTE")
                st.openOutputStream().use { os ->
                    os.write(helper)
                    os.flush()
                }
                st.close()
                val check = shellCall( "ls -l $HELPER_REMOTE")
                if (!check.contains("bambi-owner.jar")) {
                    failActivation(ActivationStage.HELPER_PUSH_FAILED, "写入激活助手失败：${pushOut.trim().take(160)}")
                }
            }

            val ownerCommand = ownerCommandFor(mode)
            val restore = "echo BAMBI_STEP=RESTORE_SETUP; " +
                "settings put secure user_setup_complete 1; echo BAMBI_RC_SETUP1=\$?; " +
                "CLASSPATH=$HELPER_REMOTE app_process /system/bin RefreshSetup 0; " +
                "echo BAMBI_RC_REFRESH1=\$?; " +
                "rm -f $HELPER_REMOTE; " +
                "echo \"DOUT=\$OUT\"; echo \"POUT=\$OUT2\"; echo \"DRC=\$RC\""
            val setup = "echo BAMBI_STEP=SETUP0; " +
                "settings put secure user_setup_complete 0; echo BAMBI_RC_SETUP0=\$?; " +
                "CLASSPATH=$HELPER_REMOTE app_process /system/bin RefreshSetup 0; " +
                "echo BAMBI_RC_REFRESH0=\$?; "
            if (beforeSetOwner != null) {
                // 无 owner 窗口优化：把 user_setup_complete=0 与第一次 RefreshSetup
                // 提前到旧 owner 还在时执行；释放后只剩 dpm 设置 + 恢复设置。
                val preOut = shellCall( setup)
                val setupOk = preOut.contains("BAMBI_RC_SETUP0=0")
                val refreshOk = preOut.contains("BAMBI_RC_REFRESH0=0")
                setupZeroedWhileOwned = setupOk
                if (!setupOk || !refreshOk) {
                    // 预置失败时绝不能先释放旧 owner，否则会留下无 owner 的项圈。
                    failActivation(ActivationStage.SWITCH_PREP_FAILED, "BAMBI_SWITCH_PREP_FAILED\n" + preOut.trim().take(1500))
                }
                beforeSetOwner.invoke()
                // 目标 owner 命令单独跑（先不 restore/删助手）：失败时还能用同一 ADB 会话回滚旧身份。
                setupZeroedWhileOwned = true
                val out = shellCall(
                    ownerCommand +
                        "echo \"DOUT=\$OUT\"; echo \"POUT=\$OUT2\"; echo \"DRC=\$RC\""
                )
                Log.i(TAG, "activate target output: ${out.replace("\n", " | ").take(400)}")
                if (!out.contains("Success")) {
                    val steps = out.lineSequence()
                        .map { it.trim() }
                        .filter { it.startsWith("BAMBI_") }
                        .joinToString(" | ")
                        .take(600)
                    if (fallbackMode != null && fallbackMode != mode) {
                        Log.w(TAG, "target mode failed; rollback to $fallbackMode")
                        val rb = shellCall( setup + ownerCommandFor(fallbackMode) + restore)
                        if (rb.contains("BAMBI_RC_SETUP1=0")) setupZeroedWhileOwned = false
                        Log.i(TAG, "rollback output: ${rb.replace("\n", " | ").take(400)}")
                        if (rb.contains("Success")) {
                            // 旧 owner 重新激活成功：还要等 DPM 缓存更新，并把防卸载/组织名一起恢复，
                            // 否则只有 owner、没有 uninstallBlocked 仍然不算佩戴态。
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
                                    "BAMBI_SWITCH_ROLLBACK_OK\n" +
                                        (if (steps.isNotBlank()) "steps=$steps\n" else "") +
                                        out.trim().take(1200)
                                )
                            }
                            failActivation(
                                ActivationStage.SWITCH_ROLLBACK_INCOMPLETE,
                                "BAMBI_SWITCH_ROLLBACK_INCOMPLETE ownerBack=$ownerBack blockedBack=$blockedBack\n" +
                                    (if (steps.isNotBlank()) "steps=$steps\n" else "") +
                                    out.trim().take(1200) + "\nROLLBACK:\n" + rb.trim().take(1200)
                            )
                        }
                        failActivation(
                            ActivationStage.SWITCH_ROLLBACK_FAILED,
                            "BAMBI_SWITCH_ROLLBACK_FAILED\n" +
                                (if (steps.isNotBlank()) "steps=$steps\n" else "") +
                                out.trim().take(1200) + "\nROLLBACK:\n" + rb.trim().take(1200)
                        )
                    }
                    failActivation(
                        if (mode == DeviceOwner.AdminMode.DO) ActivationStage.DO_COMMAND_FAILED else ActivationStage.PO_COMMAND_FAILED,
                        (if (steps.isNotBlank()) "steps=$steps\n" else "") +
                            out.trim().take(1500).ifBlank { "dpm 没有返回成功" }
                    )
                }
                val restoreOut = shellCall( restore)
                if (restoreOut.contains("BAMBI_RC_SETUP1=0")) setupZeroedWhileOwned = false
            } else {
                // 非切换路径保持原先的一口气脚本（含 setup / owner / restore）。
                setupZeroedWhileOwned = true
                val out = shellCall( setup + ownerCommand + restore)
                if (out.contains("BAMBI_RC_SETUP1=0")) setupZeroedWhileOwned = false
                Log.i(TAG, "activate output: ${out.replace("\n", " | ").take(400)}")
                if (!out.contains("Success")) {
                    val steps = out.lineSequence()
                        .map { it.trim() }
                        .filter { it.startsWith("BAMBI_") }
                        .joinToString(" | ")
                        .take(600)
                    failActivation(
                        if (mode == DeviceOwner.AdminMode.DO) ActivationStage.DO_COMMAND_FAILED else ActivationStage.PO_COMMAND_FAILED,
                        (if (steps.isNotBlank()) "steps=$steps\n" else "") +
                            out.trim().take(1500).ifBlank { "dpm 没有返回成功" }
                    )
                }
            }
            // 戴上项圈的同时把权限体检里的权限全部补上（都走同一个 shell）。
            // 失败只记日志，不影响设备所有者激活。
            runCatching {
                val pkg = ctx.packageName
                val grantCmd =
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
                val grantOut = shellCall( grantCmd)
                Log.i(TAG, "grant output: ${grantOut.replace("\n", " | ").take(300)}")
            }.onFailure { Log.w(TAG, "grant permissions failed: ${it.message}") }
        } finally {
            if (setupZeroedWhileOwned) {
                runCatching {
                    shellCall( "settings put secure user_setup_complete 1; " +
                        "CLASSPATH=$HELPER_REMOTE app_process /system/bin RefreshSetup 0; " +
                        "rm -f $HELPER_REMOTE")
                }
            }
            if (m != null) {
                // 无线调试只用于这一次激活：无论成败都关掉，不留着开放 ADB 端口
                runCatching { shell(m, "settings put global adb_wifi_enabled 0") }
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
}
