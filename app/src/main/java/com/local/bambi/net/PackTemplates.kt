package com.local.bambi.net

/**
 * 资源包模板自动识别（纯逻辑，JVM 可测）。
 * 从 PackImporter.kt 搬出：按包内结构猜模板，规则自上而下、命中即止。
 */
internal object PackTemplates {

    private const val MAX_WRAPPER_STRIP = 8

    /**
     * 规则：
     *  1. 有 `pack.json` → MANIFEST（唯一确定的结构）
     *  2. 剥掉「所有人共用的外层包装目录」后，音频还带子目录 → MULTI_DAY（顶层目录 = 一天）
     *  3. 平铺，且多数名字带集数标记、首数 ≥ 3 → ONE_AUDIO_PER_DAY
     *  4. 其余 → SINGLE_DAY（全放一天，最保守）
     */
    fun inferTemplate(audioNames: List<String>, hasManifest: Boolean): PackImporter.Template {
        if (hasManifest) return PackImporter.Template.MANIFEST
        val stripped = peelWrapper(audioNames)
        if (stripped.any { it.contains('/') }) return PackImporter.Template.MULTI_DAY
        val episodeLike = stripped.count { looksLikeEpisode(it) }
        return if (stripped.size >= 3 && episodeLike * 2 >= stripped.size) {
            PackImporter.Template.ONE_AUDIO_PER_DAY
        } else {
            PackImporter.Template.SINGLE_DAY
        }
    }

    /** 所有人同属一个目录时剥掉那一层（最多 8 层）；剥完只剩文件名就停。 */
    private fun peelWrapper(names: List<String>): List<String> {
        var cur = names
        var guard = 0
        while (guard++ < MAX_WRAPPER_STRIP) {
            val tops = cur.map { PackNaming.topUnitOf(it) }.distinct()
            if (tops.size != 1) break
            val only = tops.first()
            if (only.isBlank() || !cur.all { it.startsWith("$only/") }) break
            val next = cur.map { it.removePrefix("$only/") }
            if (next.none { it.contains('/') }) break   // 已经到「天」这一层
            cur = next
        }
        return cur
    }

    /** 「第 3 集」「EP03」「S01E02」「03 - 标题」这类集数标记。 */
    private val EPISODE_PATTERNS = listOf(
        Regex("第\\s*\\d+\\s*[集话回期节]"),
        Regex("(?i)(?:^|[^a-z])(?:ep|e)\\s*\\d{1,3}(?:[^0-9]|$)"),
        Regex("(?i)s\\d{1,2}\\s*e\\d{1,3}"),
        Regex("^\\d{1,3}(?:[\\s._-]|$)"),
    )

    private fun looksLikeEpisode(path: String): Boolean {
        val name = PackNaming.stNameOf(path)
        return EPISODE_PATTERNS.any { it.containsMatchIn(name) }
    }
}
