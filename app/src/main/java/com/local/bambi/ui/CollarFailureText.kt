package com.local.bambi.ui

import android.Manifest
import android.content.Context
import android.os.Build
import com.local.bambi.R

/** 把 AutoPilot 的内部失败原因映射成用户能看懂的一句；未知原因仍显示通用失败。 */
internal fun autoFailureText(ctx: Context, detail: String): String {
    val wifi = com.local.bambi.i18n.L.s(R.string.au_auto_need_wifi)
    val old = com.local.bambi.i18n.L.s(R.string.au_auto_need_android11)
    return when {
        detail == wifi -> wifi
        detail == old -> old
        detail == "accessibility service disconnected" ->
            com.local.bambi.i18n.L.s(R.string.au_auto_need_a11y)
        detail.startsWith("wireless entry not found") || detail.startsWith("bottom reached") ->
            com.local.bambi.i18n.L.s(R.string.au_auto_fail_no_wireless)
        detail.startsWith("pair entry not found") ->
            com.local.bambi.i18n.L.s(R.string.au_auto_fail_no_pair)
        detail == "invalid pairing code" || detail == "BAMBI_PAIR_BAD_CODE" ->
            com.local.bambi.i18n.L.s(R.string.au_code_invalid)
        detail == "BAMBI_PAIR_BAD_ADDRESS" || detail == "BAMBI_CONNECT_BAD_ADDRESS" ->
            com.local.bambi.i18n.L.s(R.string.au_manual_addr_invalid)
        detail.startsWith("BAMBI_PAIR_NO_MDNS") || detail.startsWith("没有发现配对端口") ->
            com.local.bambi.i18n.L.s(R.string.au_manual_fail_mdns)
        detail.startsWith("BAMBI_PAIR_REJECTED") ||
            detail.startsWith("BAMBI_PAIR_ERROR") ||
            detail.startsWith("配对被拒绝") ->
            com.local.bambi.i18n.L.s(R.string.au_manual_fail_pair)
        detail.startsWith("BAMBI_CONNECT_FAILED") || detail.startsWith("连接无线调试失败") ->
            com.local.bambi.i18n.L.s(R.string.au_manual_fail_connect)
        detail == "timeout" -> com.local.bambi.i18n.L.s(R.string.au_auto_fail_timeout)
        detail == "BAMBI_DO_PRIVATE_SPACE" -> com.local.bambi.i18n.L.s(R.string.au_do_private_space_title)
        detail.startsWith("Shizuku 未运行") -> com.local.bambi.i18n.L.s(R.string.au_shizuku_not_running)
        detail.startsWith("Shizuku 未授权") -> com.local.bambi.i18n.L.s(R.string.au_shizuku_no_perm)
        detail.startsWith("SHIZUKU_") || detail.startsWith("Shizuku ") ->
            com.local.bambi.i18n.L.s(R.string.au_shizuku_failed)
        else -> ctx.getString(R.string.au_auto_failed)
    }
}

/** Android 16+ 的本地网络保护：SDK 37 起是 ACCESS_LOCAL_NETWORK，SDK 36 是 NEARBY_WIFI_DEVICES。 */
internal fun requiredLocalNetworkPermission(): String? = when {
    Build.VERSION.SDK_INT >= 37 -> "android.permission.ACCESS_LOCAL_NETWORK"
    Build.VERSION.SDK_INT >= 36 -> Manifest.permission.NEARBY_WIFI_DEVICES
    else -> null
}
