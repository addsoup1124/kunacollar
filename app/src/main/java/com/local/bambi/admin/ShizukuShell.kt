package com.local.bambi.admin

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import rikka.shizuku.Shizuku

/**
 * Shizuku 可选备用通道（只在用户手动选择时使用）。
 *
 * - 不捆绑 Shizuku、不自动启动它；用户需自行安装并启动 Shizuku，并给本应用授权。
 * - 绑定 Shizuku 的 UserService（在 Shizuku 的 shell/root 身份下运行），只通过结构化白名单 AIDL
 *   执行与 `WirelessAdb.activate` 相同的高层激活步骤；不传任意 shell 命令。
 * - 若 Shizuku 没运行 / 无权限 / 绑定失败：返回明确错误阶段，不自动回退去碰其他设置。
 */
object ShizukuShell {
    const val REQUEST_CODE = 4178

    @Volatile
    private var service: IShizukuShell? = null
    private var args: Shizuku.UserServiceArgs? = null

    fun isBinderAlive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean = runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** UI 用：Shizuku 在跑且本应用已授权（不需要绑定 UserService）。 */
    fun isReadyForUi(): Boolean = isBinderAlive() && hasPermission()

    /** 用户点「授权」时调用；结果需用户再次点击/返回后由 hasPermission 重新读取。 */
    fun requestPermission() {
        runCatching { Shizuku.requestPermission(REQUEST_CODE) }
    }

    /** 在后台线程调用：返回只走结构化 AIDL 白名单的激活执行器；不要在 UI 主线程调用。 */
    fun activationShell(ctx: Context): ActivationShell = AidlActivationShell(ctx.applicationContext)

    private class AidlActivationShell(private val ctx: Context) : ActivationShell {
        private fun svc(): IShizukuShell = ensureService(ctx)
            ?: throw ActivationFailure(
                ActivationStage.SHIZUKU_SHELL_FAILED,
                "SHIZUKU_NOT_READY 无法连接 Shizuku UserService（未运行/未授权/绑定失败）",
            )

        private fun <T> guard(block: (IShizukuShell) -> T): T = try {
            block(svc())
        } catch (e: ActivationFailure) {
            throw e
        } catch (t: Throwable) {
            throw ActivationFailure(
                ActivationStage.SHIZUKU_SHELL_FAILED,
                "SHIZUKU_SHELL_FAILED ${t.javaClass.simpleName}: ${t.message ?: ""}",
            )
        }

        override fun getIdentity(): String = guard { it.getIdentity() }
        override fun hasPrivateSpace(): Boolean = guard { it.hasPrivateSpace() }
        override fun getSetupComplete(): String = guard { it.getSetupComplete() }
        override fun installHelper(data: ByteArray): String? =
            guard { it.installHelper(data) }.takeIf { it.isNotBlank() }
        override fun setSetupComplete(value: Int): Boolean = guard { it.setSetupComplete(value) }
        override fun deleteSetupComplete(): Boolean = guard { it.deleteSetupComplete() }
        override fun refreshSetup(helperPath: String): Boolean = guard { it.refreshSetup(helperPath) }
        override fun setOwner(mode: DeviceOwner.AdminMode): String =
            guard { it.setOwner(if (mode == DeviceOwner.AdminMode.DO) 0 else 1) }
        override fun grantActivationPermissions(packageName: String): String =
            guard { it.grantActivationPermissions(packageName) }
        override fun disableWirelessAdb(): Boolean = guard { it.disableWirelessAdb() }
        override fun deleteHelper(helperPath: String) {
            guard { it.deleteHelper(helperPath) }
        }
    }

    @Synchronized
    private fun ensureService(ctx: Context): IShizukuShell? {
        service?.let { s ->
            if (runCatching { s.asBinder().pingBinder() }.getOrDefault(false)) return s
            service = null
        }
        if (!isBinderAlive() || !hasPermission()) return null
        val app = ctx.applicationContext
        val a = args ?: Shizuku.UserServiceArgs(
            ComponentName(app.packageName, ShizukuShellService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix("shizuku")
            .debuggable(false)
            .version(com.local.bambi.BuildConfig.VERSION_CODE)
            .also { args = it }
        val latch = CountDownLatch(1)
        val got = arrayOfNulls<IShizukuShell>(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val s = if (binder == null) null else IShizukuShell.Stub.asInterface(binder)
                got[0] = s
                service = s
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
                latch.countDown()
            }
        }
        if (runCatching { Shizuku.bindUserService(a, conn) }.isFailure) return null
        if (!latch.await(10, TimeUnit.SECONDS)) return null
        return got[0]
    }
}
