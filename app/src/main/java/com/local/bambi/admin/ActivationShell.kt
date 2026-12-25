package com.local.bambi.admin

/**
 * 设备所有者激活所需的高层 shell 操作。
 *
 * 两条实现：本机无线 ADB 会话（客户端拼固定脚本）和 Shizuku UserService（只走结构化 AIDL 白名单）。
 * 激活业务逻辑只依赖这个接口，不把任意命令字符串传给 Shizuku。
 */
interface ActivationShell {
    fun getIdentity(): String
    fun hasPrivateSpace(): Boolean
    fun getSetupComplete(): String
    /** 安装助手并 chmod 600；成功返回远端路径，失败返回 null。 */
    fun installHelper(data: ByteArray): String?
    fun setSetupComplete(value: Int): Boolean
    fun deleteSetupComplete(): Boolean
    fun refreshSetup(helperPath: String): Boolean
    fun setOwner(mode: DeviceOwner.AdminMode): String
    fun grantActivationPermissions(packageName: String): String
    fun disableWirelessAdb(): Boolean
    fun deleteHelper(helperPath: String)
}

/** 私密空间检测（dumpsys user 文本 → 布尔），WirelessAdb 与 Shizuku 服务端共用。 */
internal object PrivateSpacePolicy {
    fun hasPrivateSpace(dump: String): Boolean =
        Regex("(?im)^\\s*Type:\\s*android\\.os\\.usertype\\.profile\\.PRIVATE\\b").containsMatchIn(dump) ||
            dump.lineSequence().any { line ->
                line.trimStart().startsWith("UserInfo{") &&
                    (line.contains("Private Space", ignoreCase = true) || line.contains("私密空间"))
            }
}
