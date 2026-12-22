package com.local.bambi.admin

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.local.bambi.R

/**
 * 「防卸载」开关的后端：设备所有者 + setUninstallBlocked。
 *
 * 为什么需要设备所有者：普通设备管理员只能提示「先取消管理员再卸载」，用户自己点两下就绕过了；
 * 设备所有者身份下，系统设置里没有「取消激活」入口，并且 `setUninstallBlocked` 会真的挡住卸载。
 *
 * 激活方式见 [WirelessAdb]（本机无线 ADB，Android 12+ 免清账号）。
 */
object DeviceOwner {

    private const val PREFS = "bambi_device_owner"
    private const val KEY_BLOCKED = "uninstall_blocked"
    private const val KEY_MODE = "admin_mode"
    private const val KEY_MODE_CHOSEN = "admin_mode_chosen"

    /** 两种项圈身份：DO = 整机设备所有者，PO = 主用户 Profile Owner（保留私密空间）。 */
    enum class AdminMode { DO, PO }

    /** 三态 Owner 查询：系统查询异常必须是 UNKNOWN，不能当成「没有 Owner」。 */
    enum class OwnerState { NONE, DO, PO, UNKNOWN }

    /** 三态卸载拦截查询。 */
    enum class BlockedState { YES, NO, UNKNOWN }

    /** dpm 命令与 Manifest 里注册的组件名完全一致。 */
    const val COMPONENT = "com.local.bambi/com.local.bambi.admin.BambiDeviceAdminReceiver"

    fun admin(ctx: Context): ComponentName =
        ComponentName(ctx.applicationContext, BambiDeviceAdminReceiver::class.java)

    private fun dpm(ctx: Context): DevicePolicyManager =
        ctx.applicationContext.getSystemService(DevicePolicyManager::class.java)

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 用户选择的模式；未选择过时默认 PO（私密模式）。
     *
     * 7.2.4 起默认改为 PO：DO（标准模式）激活时系统会自动设置
     * `no_add_private_profile`（移除 Android 15+ 私密空间）和 `no_add_clone_profile`
     * （应用分身 / 应用双开无法新建），默认 DO 会让用户在不了解的情况下被系统砍掉功能。
     * 已佩戴 DO 的用户不受影响（界面 refresh 会按实际身份回写 DO）。
     */
    fun modePref(ctx: Context): AdminMode =
        runCatching { AdminMode.valueOf(prefs(ctx).getString(KEY_MODE, AdminMode.PO.name)!!) }
            .getOrDefault(AdminMode.PO)

    fun setModePref(ctx: Context, mode: AdminMode) {
        prefs(ctx).edit()
            .putString(KEY_MODE, mode.name)
            .putBoolean(KEY_MODE_CHOSEN, true)
            .apply()
    }

    fun hasModeChoice(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_MODE_CHOSEN, false)

    /**
     * 严格三态：两次系统查询都成功且为 false 才返回 [OwnerState.NONE]；
     * 任何查询抛异常 → [OwnerState.UNKNOWN]（不能当成已摘下）。
     */
    fun ownerState(ctx: Context): OwnerState {
        val app = ctx.applicationContext
        return try {
            val d = dpm(app)
            if (d.isDeviceOwnerApp(app.packageName)) OwnerState.DO
            else if (d.isProfileOwnerApp(app.packageName)) OwnerState.PO
            else OwnerState.NONE
        } catch (t: Throwable) {
            Log.w("DeviceOwner", "ownerState failed: ${t.javaClass.simpleName}: ${t.message}")
            OwnerState.UNKNOWN
        }
    }

    /** 严格三态：卸载拦截是否开启；查询异常 → UNKNOWN。 */
    fun uninstallBlockedState(ctx: Context): BlockedState {
        val app = ctx.applicationContext
        return try {
            if (dpm(app).isUninstallBlocked(admin(app), app.packageName)) BlockedState.YES
            else BlockedState.NO
        } catch (t: Throwable) {
            Log.w("DeviceOwner", "uninstallBlockedState failed: ${t.javaClass.simpleName}: ${t.message}")
            BlockedState.UNKNOWN
        }
    }

    /**
     * 严格版 isWearing：true=确认佩戴，false=确认未佩戴，null=状态未知。
     * 激活流程的最终核验用它，避免查询异常被当成成功/失败。
     */
    fun isWearingVerified(ctx: Context): Boolean? = when (ownerState(ctx)) {
        OwnerState.NONE -> false
        OwnerState.UNKNOWN -> null
        OwnerState.DO, OwnerState.PO -> when (uninstallBlockedState(ctx)) {
            BlockedState.YES -> true
            BlockedState.NO -> false
            BlockedState.UNKNOWN -> null
        }
    }

    /** 本应用是不是设备所有者。 */
    fun isDeviceOwner(ctx: Context): Boolean =
        runCatching { dpm(ctx).isDeviceOwnerApp(ctx.packageName) }.getOrDefault(false)

    /** 本应用是不是主用户的 Profile Owner。 */
    fun isProfileOwner(ctx: Context): Boolean =
        runCatching { dpm(ctx).isProfileOwnerApp(ctx.packageName) }.getOrDefault(false)

    /** 当前实际持有的管理员身份；DO 优先（DO 可能也报告为 profile owner）。 */
    fun currentMode(ctx: Context): AdminMode? = when {
        isDeviceOwner(ctx) -> AdminMode.DO
        isProfileOwner(ctx) -> AdminMode.PO
        else -> null
    }

    /** 本应用是否持有任一管理员身份。 */
    fun isOwner(ctx: Context): Boolean = currentMode(ctx) != null

    /** 当前是否处于「防卸载」状态。从系统读（清应用数据也不会把这个状态清掉）。 */
    fun isUninstallBlocked(ctx: Context): Boolean {
        if (!isOwner(ctx)) return false
        return runCatching {
            dpm(ctx).isUninstallBlocked(admin(ctx), ctx.packageName)
        }.getOrDefault(false)
    }

    /** 真正处于佩戴态：仍有 owner 身份，并且系统里防卸载确实打开。 */
    fun isWearing(ctx: Context): Boolean = isOwner(ctx) && isUninstallBlocked(ctx)

    /** 开启 / 关闭防卸载。仅设备所有者身份下有效，失败返回 false。 */
    fun setUninstallBlocked(ctx: Context, blocked: Boolean): Boolean {
        val ok = runCatching {
            dpm(ctx).setUninstallBlocked(admin(ctx), ctx.packageName, blocked)
            prefs(ctx).edit().putBoolean(KEY_BLOCKED, blocked).apply()
            true
        }.getOrDefault(false)
        if (ok && blocked) {
            // 第三次摘下后的下一次佩戴：防卸载真正打开时立刻把 Counted(3) + 佩戴中落成 Permanent。
            // 失败也不回滚佩戴；Collar.state() 下次读取时会再对账。
            runCatching { Collar.sync(ctx) }
            applyOwnerIdentity(ctx)
        }
        return ok
    }

    /**
     * DO / PO 可以把「组织名称」交给系统显示——部分系统/ROM 会把
     * 「此设备归贵组织所有」显示成「此设备归<org>所有」。这里用带点角色扮演的名字
     * （主人 / Master / ご主人様），只是文字，不改变任何权限或功能。
     *
     * 注意：系统那句“归贵组织所有”本身是系统/ROM 的固定文案，App 无法保证所有位置都替换；
     * 能改的只有organization name。失败静默忽略（没有 owner / ROM 不支持）。
     */
    fun applyOwnerIdentity(ctx: Context) {
        if (!isOwner(ctx)) return
        runCatching {
            dpm(ctx).setOrganizationName(
                admin(ctx),
                com.local.bambi.i18n.L.s(R.string.org_owner_name),
            )
        }.onFailure {
            Log.w("DeviceOwner", "setOrganizationName failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /**
     * 解除设备所有者（关闭「防卸载」时调用）。
     *
     * 只有设备所有者自己可以调 `clearDeviceOwnerApp`；解除后系统设置里就能卸载本应用了。
     * 先 `setUninstallBlocked(false)` 再清空 owner，避免残留卸载拦截状态。
     */
    fun release(ctx: Context): Boolean {
        val app = ctx.applicationContext
        return try {
            val d = dpm(app)
            val a = admin(app)
            if (isDeviceOwner(app)) {
                runCatching { d.setUninstallBlocked(a, app.packageName, false) }
                runCatching { d.clearDeviceOwnerApp(app.packageName) }
            }
            if (isProfileOwner(app)) {
                runCatching { d.setUninstallBlocked(a, app.packageName, false) }
                runCatching { d.clearProfileOwner(a) }
            }
            runCatching { d.removeActiveAdmin(a) }
            prefs(app).edit().putBoolean(KEY_BLOCKED, false).apply()
            // 以系统实际身份为准（严格三态）：只有两次系统查询都成功且确认没有任何 owner
            // 才算真的摘下；查询异常（UNKNOWN）不能当成「没有 Owner」。
            ownerState(app) == OwnerState.NONE
        } catch (t: Throwable) {
            Log.w("DeviceOwner", "release failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }
}
