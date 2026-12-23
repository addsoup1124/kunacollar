package com.local.bambi.admin

/**
 * Shizuku UserService 端：以 Shizuku 启动身份（shell uid 2000 或 root）执行一条 shell 命令。
 * 只有用户手动选择「用 Shizuku 尝试」且 Shizuku 已运行/授权时才会被绑定。
 */
class ShizukuShellService : IShizukuShell.Stub() {
    override fun exec(command: String): String {
        return try {
            val p = ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val out = p.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val rc = p.waitFor()
            "$out\nRC=$rc"
        } catch (t: Throwable) {
            "RC=EXC ${t.javaClass.simpleName}: ${t.message ?: ""}"
        }
    }
}
