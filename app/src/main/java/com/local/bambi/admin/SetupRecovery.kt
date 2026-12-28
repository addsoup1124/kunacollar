package com.local.bambi.admin

import android.content.Context
import android.provider.Settings
import java.security.SecureRandom

/**
 * 激活期间修改 `Settings.Secure.USER_SETUP_COMPLETE` 的防砖策略（纯逻辑，可 JVM 测试）。
 *
 * 流程要求：
 *  1. 改 0 之前读取原始值（"1" / "0" / "null"），只接受这三种，不假设一定是 1；
 *  2. 先把恢复标记与原始值 commit 到磁盘，成功后才允许改 0；
 *  3. 恢复时写回原始值（null 用 settings delete）并调用 RefreshSetup；
 *  4. 只有写回命令与 RefreshSetup 都返回 0（BAMBI_RC_SETUP1=0 且 BAMBI_RC_REFRESH1=0）才清标记。
 */
internal object SetupRecoveryPolicy {

    const val RC_SETUP = "BAMBI_RC_SETUP1=0"
    const val RC_REFRESH = "BAMBI_RC_REFRESH1=0"

    /** 解析 `settings get secure user_setup_complete` 的原始输出；非法/未知返回 null（应中止，不得改 0）。 */
    fun normalizeOriginal(raw: String): String? {
        val v = raw.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: return null
        return when (v) {
            "1", "0" -> v
            "null" -> "null"
            else -> null
        }
    }

    /** 写回原始设置值的 shell 片段（原值未设置时用 delete，而不是擅自写 1）。 */
    fun restoreSettingCommand(original: String): String = when (original) {
        "1", "0" -> "settings put secure user_setup_complete $original"
        "null" -> "settings delete secure user_setup_complete"
        else -> error("invalid original setup value: $original")
    }

    /** 恢复设置 + RefreshSetup；helperRemote 是本次激活随机生成的临时 jar 全路径。 */
    fun restoreCommand(original: String, helperRemote: String): String =
        "echo BAMBI_STEP=RESTORE_SETUP; " +
            "${restoreSettingCommand(original)}; echo BAMBI_RC_SETUP1=\$?; " +
            "CLASSPATH=$helperRemote app_process /system/bin RefreshSetup 0; " +
            "echo BAMBI_RC_REFRESH1=\$?"

    /** 两个恢复步骤都明确返回 0 才算恢复完成。 */
    fun restoreVerified(output: String): Boolean {
        val setupOk = Regex("(?m)(?:^|\\s)BAMBI_RC_SETUP1=0(?=\\s|$)").containsMatchIn(output)
        val refreshOk = Regex("(?m)(?:^|\\s)BAMBI_RC_REFRESH1=0(?=\\s|$)").containsMatchIn(output)
        return setupOk && refreshOk
    }

    /** 每次激活用独立的随机临时路径，避免并发/重复激活互相覆盖固定文件名的助手。 */
    fun newHelperRemotePath(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(12)
        random.nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "/data/local/tmp/bambi-owner-$token.jar"
    }

    /** 给界面「手动恢复」提示用的电脑 ADB 命令。 */
    fun manualAdbCommands(original: String): String = when (original) {
        "1", "0" -> "adb shell settings put secure user_setup_complete $original\nadb reboot"
        else -> "adb shell settings delete secure user_setup_complete\nadb reboot"
    }

    /**
     * 手动恢复已生效：当前系统值已回到保存的原值（null 用 "null" 表示）。
     * App 启动时据此清掉 pending，否则用户按提示执行 ADB 恢复并重启后，弹窗仍会每次启动重复出现。
     */
    fun manualRestoreVerified(original: String?, currentRaw: String?): Boolean {
        val saved = original?.let { normalizeOriginal(it) } ?: return false
        val current = normalizeOriginal(currentRaw ?: "null") ?: return false
        return saved == current
    }

    /** 读取失败（异常）与“设置项不存在（成功读到 null）”必须区分；异常时绝不清恢复标记。 */
    fun manualRestoreVerifiedAfterRead(original: String?, currentRead: Result<String?>): Boolean =
        currentRead.isSuccess && manualRestoreVerified(original, currentRead.getOrNull())

    /** 重试激活时优先沿用上次已保存的原值，避免中断后系统值变成 0 时把原值覆盖成 0。 */
    fun originalForRetry(currentRaw: String, pendingOriginal: String?): String? {
        // 已有 pending 但内容损坏时返回 null（中止重试），不能退回读取已被改坏的当前值。
        if (pendingOriginal != null) return normalizeOriginal(pendingOriginal)
        return normalizeOriginal(currentRaw)
    }
}

/** 磁盘上的恢复标记（SharedPreferences.commit 同步落盘，进程被杀/重启后仍能提示）。 */
internal object SetupRecoveryStore {
    private const val PREFS = "bambi_setup_recovery"
    private const val KEY_PENDING = "pending"
    private const val KEY_ORIGINAL = "original"
    private const val KEY_SINCE = "since"

    private fun sp(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun markPending(ctx: Context, original: String, now: Long = System.currentTimeMillis()): Boolean {
        if (SetupRecoveryPolicy.normalizeOriginal(original) == null) return false
        return sp(ctx).edit()
            .putBoolean(KEY_PENDING, true)
            .putString(KEY_ORIGINAL, original)
            .putLong(KEY_SINCE, now)
            .commit()
    }

    fun isPending(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_PENDING, false)

    /** 只返回合法原值；损坏内容按 null 处理（界面会用通用 delete 提示）。 */
    fun original(ctx: Context): String? =
        sp(ctx).getString(KEY_ORIGINAL, null)?.let { SetupRecoveryPolicy.normalizeOriginal(it) }

    /**
     * 启动时核对：若 pending 的原始值与系统当前值一致，说明要么从未真正改坏、要么用户已手动恢复成功，
     * 清除标记不再重复提示。自动恢复路径仍由 WirelessAdb.restoreOriginalSetup 在双 RC=0 后清除。
     */
    fun reconcileManualRestore(ctx: Context): Boolean {
        if (!isPending(ctx)) return false
        val original = original(ctx) ?: return false
        val app = ctx.applicationContext
        val currentRead = runCatching {
            Settings.Secure.getString(app.contentResolver, "user_setup_complete")
        }
        if (!SetupRecoveryPolicy.manualRestoreVerifiedAfterRead(original, currentRead)) return false
        return clear(app)
    }

    fun since(ctx: Context): Long = sp(ctx).getLong(KEY_SINCE, 0L)

    /** 仅在恢复设置与 RefreshSetup 都验证成功后调用。 */
    fun clear(ctx: Context): Boolean = sp(ctx).edit().clear().commit()
}
