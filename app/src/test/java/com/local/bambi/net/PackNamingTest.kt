package com.local.bambi.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PackImporter 纯命名/路径工具（JVM）：planId、路径规范化、垃圾条目、自然排序。 */
class PackNamingTest {

    @Test
    fun planIdFor_asciiName_isDeterministicSlug() {
        assertEquals("imp-sleep-course", PackNaming.planIdFor("Sleep Course"))
        assertEquals("imp-sleep-course", PackNaming.planIdFor("Sleep Course"))
        assertEquals("imp-a-b", PackNaming.planIdFor("  A---B  "))
        assertEquals("imp-ab", PackNaming.planIdFor("ab"))
    }

    @Test
    fun planIdFor_chineseOrSingleCharName_usesShortSha1() {
        val id = PackNaming.planIdFor("课程")
        assertTrue(id.startsWith("imp-"))
        assertEquals("imp-" + PackNaming.shortHash("课程"), id)
        assertEquals(4 + 8, id.length)
        // 单字符做不出 >=2 的 slug，同样走哈希
        assertEquals("imp-" + PackNaming.shortHash("a"), PackNaming.planIdFor("a"))
        assertEquals(8, PackNaming.shortHash("课程").length)
    }

    @Test
    fun planIdFor_avoidsBuiltinIdsAndExistingIds() {
        val builtin = PackNaming.planIdFor("20day")
        assertEquals("imp-20day", builtin)
        // 与内置 id 冲突时直接追加序号（内置 id 本身不以 imp- 开头，此处分支出于覆盖）
        val existing = setOf("imp-sleep")
        assertEquals("imp-sleep-2", PackNaming.planIdFor("sleep", existing))
        // 2 也被占用时得到 3
        assertEquals("imp-sleep-3", PackNaming.planIdFor("sleep", setOf("imp-sleep", "imp-sleep-2")))
    }

    @Test
    fun planIdFor_slugTruncatedTo24Chars() {
        val id = PackNaming.planIdFor("abcdefghijklmnopqrstuvwxyz0123456789")
        assertEquals("imp-" + "abcdefghijklmnopqrstuvwx", id)
    }

    @Test
    fun normalizeName_stripsPrefixesAndRejectsTraversal() {
        assertEquals("a/b/c.mp3", PackNaming.normalizeName("./a\\b/c.mp3"))
        assertEquals("a/b", PackNaming.normalizeName("///a/b"))
        assertNull(PackNaming.normalizeName(""))
        assertNull(PackNaming.normalizeName("   "))
        assertNull(PackNaming.normalizeName("../escape"))
        assertNull(PackNaming.normalizeName("a/../b"))
    }

    @Test
    fun junkEntries_areRecognized() {
        assertTrue(PackNaming.isJunk("__MACOSX/._x.mp3"))
        assertTrue(PackNaming.isJunk("a/.DS_Store"))
        assertTrue(PackNaming.isJunk("a/Thumbs.db"))
        assertTrue(PackNaming.isJunk("a/desktop.ini"))
        assertFalse(PackNaming.isJunk("day1/01 intro.mp3"))
        assertFalse(PackNaming.isJunk("a/b/notes.txt"))
    }

    @Test
    fun pathHelpers_extractNamesAndExtensions() {
        assertEquals("day1", PackNaming.topUnitOf("day1/02.mp3"))
        assertEquals("single.mp3", PackNaming.topUnitOf("single.mp3"))
        assertEquals("02.mp3", PackNaming.fileNameOf("day1/02.mp3"))
        assertEquals("mp3", PackNaming.extOf("day1/02.MP3"))
        assertEquals("", PackNaming.extOf("day1/noext"))
        assertEquals("02", PackNaming.stNameOf("day1/02.mp3"))
        assertEquals("02", PackNaming.stNameOf("day1/02"))
    }

    @Test
    fun naturalCompare_ordersNumbersNumericallyAndLettersCaseInsensitively() {
        val items = listOf("10.mp3", "2.mp3", "1.mp3", "a.mp3", "B.mp3")
        assertEquals(listOf("1.mp3", "2.mp3", "10.mp3", "a.mp3", "B.mp3"), items.sortedWith { a, b -> PackNaming.naturalCompare(a, b) })
        assertTrue(PackNaming.naturalCompare("track 2", "track 10") < 0)
        assertEquals(0, PackNaming.naturalCompare("Track", "track"))
        // 前导零等价
        assertEquals(0, PackNaming.naturalCompare("02", "2"))
        assertTrue(PackNaming.naturalCompare("01", "02") < 0)
    }
}
