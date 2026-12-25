package com.local.bambi.admin

import android.system.Os
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shizuku UserService 端：只提供设备所有者激活所需的结构化白名单方法。
 *
 * 不再暴露任意 `exec(command)`；服务端自己构造固定命令/进程参数，参数只有枚举整数、原始字节、
 * 固定格式的随机助手路径和已核验的本应用包名。每次子进程有超时和输出上限。
 */
class ShizukuShellService : IShizukuShell.Stub() {

    companion object {
        private const val MAX_OUTPUT_BYTES = 64 * 1024
        private const val TIMEOUT_MS = 15_000L
        private const val MAX_HELPER_BYTES = 256 * 1024
        private val HELPER_PATH = Regex("^/data/local/tmp/bambi-owner-[0-9a-f]{24}\\.jar$")
        private val PACKAGE_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

        private fun validHelper(path: String): Boolean = HELPER_PATH.matches(path)
        private fun ok(out: String): Boolean = Regex("(?m)^RC=0$").containsMatchIn(out)
    }

    override fun getIdentity(): String = runFixed(listOf("/system/bin/id"))

    override fun hasPrivateSpace(): Boolean =
        PrivateSpacePolicy.hasPrivateSpace(runFixed(listOf("/system/bin/dumpsys", "user")))

    override fun getSetupComplete(): String {
        val out = runFixed(listOf("/system/bin/settings", "get", "secure", "user_setup_complete"))
        // runFixed 末尾附带 RC=... 行；原值解析只认 0/1/null，必须只返回 settings 的输出行。
        return out.lineSequence()
            .lastOrNull { it.isNotBlank() && !it.startsWith("RC=") }
            ?.trim()
            ?: ""
    }

    override fun installHelper(data: ByteArray?): String {
        if (data == null || data.isEmpty() || data.size > MAX_HELPER_BYTES) return ""
        val path = SetupRecoveryPolicy.newHelperRemotePath()
        return try {
            FileOutputStream(path).use { it.write(data) }
            Os.chmod(path, 384) // 0600
            path
        } catch (t: Throwable) {
            runCatching { File(path).delete() }
            ""
        }
    }

    override fun setSetupComplete(value: Int): Boolean {
        if (value !in 0..1) return false
        return ok(runFixed(listOf("/system/bin/settings", "put", "secure", "user_setup_complete", value.toString())))
    }

    override fun deleteSetupComplete(): Boolean =
        ok(runFixed(listOf("/system/bin/settings", "delete", "secure", "user_setup_complete")))

    override fun refreshSetup(helperPath: String?): Boolean {
        if (helperPath == null || !validHelper(helperPath)) return false
        return ok(
            runFixed(
                listOf("/system/bin/app_process", "/system/bin", "RefreshSetup", "0"),
                mapOf("CLASSPATH" to helperPath),
            ),
        )
    }

    override fun setOwner(mode: Int): String {
        val component = "${com.local.bambi.BuildConfig.APPLICATION_ID}/com.local.bambi.admin.BambiDeviceAdminReceiver"
        val cmd = when (mode) {
            0 -> "/system/bin/dpm set-device-owner --user 0 $component"
            1 -> "/system/bin/dpm set-active-admin --user 0 $component; " +
                "/system/bin/dpm set-profile-owner --user 0 $component"
            else -> return "RC=INVALID_MODE"
        }
        return runFixed(listOf("/system/bin/sh", "-c", cmd))
    }

    override fun grantActivationPermissions(packageName: String?): String {
        if (packageName == null || !PACKAGE_NAME.matches(packageName) ||
            packageName != com.local.bambi.BuildConfig.APPLICATION_ID
        ) return "RC=DENIED"
        val p = packageName
        val cmd =
            "/system/bin/pm grant $p android.permission.POST_NOTIFICATIONS; " +
                "/system/bin/pm grant $p android.permission.CAMERA; " +
                "/system/bin/pm grant $p android.permission.ACCESS_FINE_LOCATION; " +
                "/system/bin/pm grant $p android.permission.ACCESS_COARSE_LOCATION; " +
                "/system/bin/pm grant $p android.permission.BLUETOOTH_CONNECT; " +
                "/system/bin/pm grant $p android.permission.BLUETOOTH_SCAN; " +
                "/system/bin/pm grant $p android.permission.READ_MEDIA_AUDIO; " +
                "/system/bin/pm grant $p android.permission.READ_EXTERNAL_STORAGE; " +
                "/system/bin/pm grant $p android.permission.WRITE_SECURE_SETTINGS; " +
                "/system/bin/appops set $p SYSTEM_ALERT_WINDOW allow; " +
                "/system/bin/appops set $p WRITE_SETTINGS allow; " +
                "/system/bin/appops set $p GET_USAGE_STATS allow; " +
                "/system/bin/appops set $p SCHEDULE_EXACT_ALARM allow; " +
                "/system/bin/appops set $p USE_FULL_SCREEN_INTENT allow; " +
                "/system/bin/cmd notification allow_dnd $p; " +
                "/system/bin/dumpsys deviceidle whitelist +$p; " +
                "echo GRANT_DONE"
        return runFixed(listOf("/system/bin/sh", "-c", cmd))
    }

    override fun disableWirelessAdb(): Boolean =
        ok(runFixed(listOf("/system/bin/settings", "put", "global", "adb_wifi_enabled", "0")))

    override fun deleteHelper(helperPath: String?): Boolean {
        if (helperPath == null || !validHelper(helperPath)) return false
        return runCatching { File(helperPath).delete() }.getOrDefault(false)
    }

    /** 固定参数启动（不经客户端提供的 shell 字符串）；有超时与输出上限。 */
    private fun runFixed(
        args: List<String>,
        extraEnv: Map<String, String> = emptyMap(),
    ): String {
        val p = try {
            ProcessBuilder(args).redirectErrorStream(true).apply {
                environment().putAll(extraEnv)
            }.start()
        } catch (t: Throwable) {
            return "RC=EXC ${t.javaClass.simpleName}: ${t.message ?: ""}"
        }
        runCatching { p.outputStream.close() }
        val out = ByteArrayOutputStream()
        val truncated = AtomicBoolean(false)
        val reader = Thread {
            runCatching {
                p.inputStream.use { input ->
                    val buf = ByteArray(4096)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        synchronized(out) {
                            val room = MAX_OUTPUT_BYTES - out.size()
                            if (room <= 0) {
                                truncated.set(true)
                                runCatching { p.destroyForcibly() }
                                break
                            }
                            val take = minOf(n, room)
                            out.write(buf, 0, take)
                            if (take < n) {
                                truncated.set(true)
                                runCatching { p.destroyForcibly() }
                                break
                            }
                        }
                    }
                }
            }
        }
        reader.isDaemon = true
        reader.start()
        val finished = runCatching { p.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!finished) {
            runCatching { p.destroyForcibly() }
            runCatching { p.waitFor(1, TimeUnit.SECONDS) }
        }
        runCatching { reader.join(500) }
        val text = synchronized(out) { out.toString("UTF-8") }
        val suffix = when {
            truncated.get() -> "\n[output truncated at $MAX_OUTPUT_BYTES bytes]"
            !finished -> "\n[TIMEOUT after ${TIMEOUT_MS}ms]"
            else -> ""
        }
        val rc = if (finished && !truncated.get()) runCatching { p.exitValue() }.getOrDefault(-1) else -1
        return "$text$suffix\nRC=$rc"
    }
}
