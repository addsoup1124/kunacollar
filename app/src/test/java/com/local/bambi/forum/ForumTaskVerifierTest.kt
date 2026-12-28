package com.local.bambi.forum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 任务照片 AI 判定：只认明确通过，其它情况都不能当成完成。 */
class ForumTaskVerifierTest {

    @Test
    fun passVerdictIsParsed() {
        val v = ForumTaskVerifier.parseVerdict(
            """{"ok":true,"uncertain":false,"reason":"能看到戴着项圈跪在镜子前"}"""
        )
        assertTrue(v.ok)
        assertFalse(v.uncertain)
        assertEquals("能看到戴着项圈跪在镜子前", v.reason)
    }

    @Test
    fun rejectVerdictKeepsReason() {
        val v = ForumTaskVerifier.parseVerdict(
            """{"ok":false,"uncertain":false,"reason":"画面里没有项圈"}"""
        )
        assertFalse(v.ok)
        assertFalse(v.uncertain)
        assertEquals("画面里没有项圈", v.reason)
    }

    @Test
    fun uncertainVerdictNeverPasses() {
        val v = ForumTaskVerifier.parseVerdict(
            """{"ok":false,"uncertain":true,"reason":"照片太暗看不清"}"""
        )
        assertFalse(v.ok)
        assertTrue(v.uncertain)
        assertEquals("照片太暗看不清", v.reason)
    }

    @Test
    fun okTrueTogetherWithUncertainTrueIsNotPassed() {
        val v = ForumTaskVerifier.parseVerdict(
            """{"ok":true,"uncertain":true,"reason":"大概能看出一点"}"""
        )
        assertFalse(v.ok)
        assertTrue(v.uncertain)
    }

    @Test
    fun fencedMarkdownJsonIsParsed() {
        val v = ForumTaskVerifier.parseVerdict(
            "```json\n{\"ok\": true, \"uncertain\": false, \"reason\": \"跳蛋可见\"}\n```"
        )
        assertTrue(v.ok)
        assertEquals("跳蛋可见", v.reason)
    }

    @Test
    fun stringBooleansAreAccepted() {
        val v = ForumTaskVerifier.parseVerdict("""{"ok":"true","uncertain":"false","reason":"符合"}""")
        assertTrue(v.ok)
    }

    @Test
    fun garbageOutputIsUncertainNotPass() {
        val v = ForumTaskVerifier.parseVerdict("我觉得这张照片应该可以吧")
        assertFalse(v.ok)
        assertTrue(v.uncertain)
        assertTrue(v.reason.isNotBlank())
    }

    @Test
    fun missingReasonGetsDefault() {
        val reject = ForumTaskVerifier.parseVerdict("""{"ok":false,"uncertain":false}""")
        assertFalse(reject.ok)
        assertTrue(reject.reason.isNotBlank())
        val unclear = ForumTaskVerifier.parseVerdict("""{"ok":false,"uncertain":true}""")
        assertFalse(unclear.ok)
        assertTrue(unclear.uncertain)
        assertTrue(unclear.reason.isNotBlank())
    }

    @Test
    fun promptsCarryTaskInstructionAndJsonContract() {
        val p = ForumTaskVerifier.userPrompt("把跳蛋塞进小穴，拍一张照片交上来。")
        assertTrue(p.contains("把跳蛋塞进小穴，拍一张照片交上来。"))
        assertTrue(p.contains("JSON"))
        assertTrue(ForumTaskVerifier.SYSTEM_PROMPT.contains("\"ok\""))
        assertTrue(ForumTaskVerifier.SYSTEM_PROMPT.contains("\"uncertain\""))
        assertTrue(ForumTaskVerifier.SYSTEM_PROMPT.contains("\"reason\""))
        assertTrue(ForumTaskVerifier.SYSTEM_PROMPT.contains("只输出一个 JSON 对象"))
    }
}
