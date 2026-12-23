package com.local.bambi.admin

import android.os.Build

/**
 * 厂商已知问题提示（只做提示，不是硬判定/不支持结论）。
 * 参考 Shizuku 公开排查项 + KunaCollar 已有真机样本；未验证机型不要写成“支持”。
 */
object CompatibilityHints {

    fun forDevice(manufacturer: String?, brand: String?): String {
        val s = "${manufacturer.orEmpty()} ${brand.orEmpty()}".lowercase()
        return when {
            listOf("xiaomi", "redmi", "poco").any { it in s } ->
                "小米/Redmi/POCO：检查 开发者选项→USB调试（安全设置）；自动激活失败时试手动配对/电脑 ADB。"
            listOf("oppo", "oneplus", "realme").any { it in s } ->
                "OPPO/一加/realme（ColorOS/OxygenOS）：系统可能拒绝 DO；建议先保持私密模式 PO。7.2.45+ 切换失败会回滚旧 owner，但 ColorOS 上仍需实测。"
            listOf("huawei", "honor").any { it in s } ->
                "华为/荣耀：检查特定 USB 模式与 ADB 调试选项；自动激活/DO 支持未验证。"
            "meizu" in s ->
                "魅族（Flyme）：支付保护/权限监控可能影响 ADB；未验证。"
            listOf("vivo", "iqoo").any { it in s } ->
                "vivo/iQOO：权限监控或开发者选项可能限制 ADB；未验证。"
            listOf("nubia", "redmagic").any { it in s } ->
                "努比亚/红魔：目前只有一条 Android 16 报告（DO 已激活）；自动流程是否成功未确认，以诊断的 failureStage 为准。"
            "samsung" in s ->
                "三星：未验证；Knox/企业策略可能影响 DO，以诊断为准。"
            else -> "该厂商/机型尚未验证；请以诊断里的 failureStage / lastFailureRaw 为准。"
        }
    }

    fun forThisDevice(): String = forDevice(Build.MANUFACTURER, Build.BRAND)
}
