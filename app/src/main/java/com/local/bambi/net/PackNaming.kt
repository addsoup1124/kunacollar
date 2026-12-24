package com.local.bambi.net

import java.security.MessageDigest

/**
 * 资源包导入用的纯命名/路径工具（JVM 可测，不依赖 Android）。
 * 从 PackImporter.kt 原样搬出：planId、包内路径规范化、垃圾条目识别、自然排序等。
 */
internal object PackNaming {

    private val BUILTIN_IDS = setOf("20day", "20day-en", "slavedoll9")

    /**
     * 生成 planId：`imp-<slug>`。
     *
     * 必须有确定性 —— 同一个包再导入要落到同一个 id（覆盖更新、进度保留）。
     * 中文名没法塞进文件名/键名，直接取名字的 SHA-1 前 8 位。
     */
    fun planIdFor(name: String, existing: Set<String> = emptySet()): String {
        val slug = name.lowercase()
            .map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }
            .joinToString("")
            .replace(Regex("-+"), "-")
            .trim('-')
            .take(24)
        val base = if (slug.length >= 2) "imp-$slug" else "imp-" + shortHash(name)
        if (base !in BUILTIN_IDS && base !in existing) return base
        var i = 2
        while ("$base-$i" in existing) i++
        return "$base-$i"
    }

    fun shortHash(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(8)

    /** 规范化包内路径：反斜杠转 /、去掉前导 ./ 与 /；空或含 .. 返回 null。 */
    fun normalizeName(raw: String): String? {
        if (raw.isBlank()) return null
        var n = raw.replace('\\', '/').trim()
        while (n.startsWith("./")) n = n.substring(2)
        n = n.trimStart('/')
        if (n.isBlank()) return null
        if (n.contains("..")) return null
        return n
    }

    /** macOS/Windows 打 zip 时塞进来的垃圾条目，不是用户的内容。 */
    fun isJunk(path: String): Boolean {
        val segs = path.split('/')
        if (segs.firstOrNull()?.equals("__MACOSX", true) == true) return true
        if (segs.any { it.startsWith(".") }) return true
        val f = fileNameOf(path).lowercase()
        return f == "thumbs.db" || f == "desktop.ini"
    }

    fun topUnitOf(path: String): String {
        val i = path.indexOf('/')
        return if (i < 0) path else path.substring(0, i)
    }

    fun fileNameOf(path: String): String = path.substringAfterLast('/')

    fun extOf(path: String): String = path.substringAfterLast('.', "").lowercase()

    fun stNameOf(path: String): String = fileNameOf(path).substringBeforeLast('.', fileNameOf(path))

    /** 自然排序：2 在 10 前面。 */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var x = i
                while (x < a.length && a[x].isDigit()) x++
                var y = j
                while (y < b.length && b[y].isDigit()) y++
                val na = a.substring(i, x).trimStart('0').ifEmpty { "0" }
                val nb = b.substring(j, y).trimStart('0').ifEmpty { "0" }
                val c = if (na.length != nb.length) na.length - nb.length else na.compareTo(nb)
                if (c != 0) return c
                i = x
                j = y
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}
