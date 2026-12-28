package com.local.bambi.forum

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * 文本库体检：
 * - 方向包要有足够的变体（避免“复读机”）；
 * - 每条片段都不能命中 ForumStyleGuard 的禁写规则（时间概括、比喻模板、结尾反思等）；
 * - 用扩充后的包真实跑一遍本地生成，产出样本到 build/forum_samples.txt 供人工检查。
 */
class ForumPackContentTest {

    private fun packFile(): File {
        val candidates = listOf(
            File("src/main/assets/forum/forum_pack.json"),
            File("app/src/main/assets/forum/forum_pack.json"),
            File("../app/src/main/assets/forum/forum_pack.json"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("forum_pack.json not found; cwd=${File(".").absolutePath}")
    }

    private fun pack() = ForumContentPackLoader.parse(packFile().readText(Charsets.UTF_8))

    private val fields = listOf("titles", "hooks", "details", "afters", "questions", "advices", "tasks", "replies")

    @Test
    fun expandedPackHasEnoughVariety() {
        val p = pack()
        assertTrue("directions", p.directions.size >= 15)
        for (d in p.directions) {
            assertTrue("${d.id}.titles", d.titles.size >= 8)
            assertTrue("${d.id}.hooks", d.hooks.size >= 8)
            assertTrue("${d.id}.details", d.details.size >= 8)
            assertTrue("${d.id}.afters", d.afters.size >= 6)
            assertTrue("${d.id}.questions", d.questions.size >= 6)
            assertTrue("${d.id}.advices", d.advices.size >= 6)
            assertTrue("${d.id}.tasks", d.tasks.size >= 6)
            assertTrue("${d.id}.replies", d.replies.size >= 13)
        }
        assertTrue("genericReplies", p.genericReplies.size >= 30)
        for (d in p.directions) {
            assertTrue("${d.id}.threads >= 6 but was ${d.threads.size}", d.threads.size >= 6)
            assertTrue("${d.id} 带细节的成套帖子太少", d.threads.count { it.details.isNotEmpty() } >= 4)
            assertTrue("${d.id} 任务太少", d.tasks.size >= 12)
            assertEquals("${d.id} taskSpecs 与 tasks 数量不一致", d.tasks.size, d.taskSpecs.size)
            assertTrue("${d.id} 任务强度要有区分", d.taskSpecs.mapNotNull { it.intensity }.toSet().size >= 3)
            for (t in d.tasks) {
                assertTrue("${d.id} 任务不具体: $t", ForumTaskRules.isConcrete(t))
            }
            for (spec in d.taskSpecs) {
                // 凭证统一只收照片（视频对话模型看不了）。
                assertEquals("${d.id} 任务凭证必须为照片", "photo", spec.proof)
                assertTrue("${d.id} placeType 非法: ${spec.placeType}", spec.placeType in listOf("none", "point", "area"))
                if (spec.placeType == "point") assertEquals(60, spec.radiusM)
                if (spec.placeType == "area") assertEquals(200, spec.radiusM)
            }
            assertTrue("${d.id} 长任务不足 2 条（带 1）2）3）步骤）", d.tasks.count { it.contains("①") } >= 2)
            for (t in d.threads) {
                assertTrue("${d.id} thread title/hook 为空", t.title.isNotBlank() && t.hook.isNotBlank())
            }
        }
        val all = p.directions.flatMap { d -> fields.flatMap { f -> snippetList(d, f) } } + p.genericReplies
        assertTrue("total snippets >= 900 but was ${all.size}", all.size >= 900)
        assertTrue(
            "要有范围型任务（能逛）",
            p.directions.sumOf { d -> d.taskSpecs.count { it.placeType == "area" } } >= 3,
        )
    }

    private fun snippetList(d: ForumDirection, field: String): List<String> = when (field) {
        "titles" -> d.titles
        "hooks" -> d.hooks
        "details" -> d.details
        "afters" -> d.afters
        "questions" -> d.questions
        "advices" -> d.advices
        "tasks" -> d.tasks
        else -> d.replies
    }

    @Test
    fun everySnippetIsFreeOfBannedPatterns() {
        val p = pack()
        val all = ArrayList<Pair<String, String>>()
        for (d in p.directions) for (f in fields) for (s in snippetList(d, f)) all.add("${d.id}.$f" to s)
        for (s in p.genericReplies) all.add("genericReplies" to s)
        for ((where, s) in all) {
            val cleaned = ForumStyleGuard.sanitize(s, minChars = 1)
            assertTrue("$where 命中禁写规则: 「$s」 -> 「$cleaned」", cleaned == s)
        }
    }

    @Test
    fun localGeneratorProducesCleanSamples() {
        val p = pack()
        val kinds = listOf(ForumKind.DISCUSSION, ForumKind.EXPERIENCE, ForumKind.TASK_LOG, ForumKind.BOUNTY)
        val titles = HashSet<String>()
        var blankTitles = 0
        val out = StringBuilder()
        var generated = 0
        for (dir in p.directions) {
            for (kind in kinds) {
                val g = ForumLocalGenerator.post(p, dir, kind, Random((dir.id + kind.name).hashCode().toLong()))
                assertTrue("${dir.id} ${kind.name} 空正文", g.body.isNotBlank())
                assertTrue("${dir.id} ${kind.name} 标签为空", g.tags.isNotEmpty())
                if (kind == ForumKind.BOUNTY) {
                    assertTrue("${dir.id} 悬赏没有任务说明", !g.bountyTitle.isNullOrBlank())
                    assertTrue("${dir.id} 悬赏任务不具体: ${g.bountyTitle}", ForumTaskRules.isConcrete(g.bountyTitle!!))
                    assertEquals("${dir.id} 悬赏任务说明没同步", g.bountyTitle, g.task?.instruction)
                    assertTrue("${dir.id} 悬赏任务不在任务池里", g.bountyTitle in dir.tasks)
                    assertTrue("${dir.id} 任务强度缺失", g.task != null && g.task!!.intensity in 1..5)
                    assertEquals("${dir.id} 任务凭证必须为照片", "photo", g.task!!.proofKind)
                    assertTrue("${dir.id} 任务地点类型非法", g.task!!.placeType in listOf("none", "point", "area"))
                }
                val cleaned = ForumStyleGuard.sanitize(g.body, minChars = 1)
                // 清单式的 "1. …\n2. …" 会被 guard 重新按段拼成空行，这里只比较文字内容
                val sameText = cleaned != null && cleaned.replace("\n", "") == g.body.replace("\n", "")
                assertTrue("${dir.id} ${kind.name} 生成正文命中禁写规则:\n${g.body}\n->\n$cleaned", sameText)
                if (g.title.isBlank()) blankTitles++ else titles.add(g.title)
                generated++
            }
        }
        // 固定挑几条有代表性的方向 + 类型，写出样本供人工检查
        val sampleSpecs = listOf(
            "chastity_control" to ForumKind.DISCUSSION,
            "pain_sp" to ForumKind.TASK_LOG,
            "public_exposure" to ForumKind.BOUNTY,
            "fantasy_tentacle" to ForumKind.EXPERIENCE,
            "community_life" to ForumKind.DISCUSSION,
            "daily_romance" to ForumKind.EXPERIENCE,
        )
        for ((id, kind) in sampleSpecs) {
            val dir = p.byId[id] ?: continue
            val g = ForumLocalGenerator.post(p, dir, kind, Random((id + kind.name).hashCode().toLong()))
            out.appendLine("【${kind.name} · ${dir.name}】")
            out.appendLine("标题：${g.title}")
            out.appendLine("标签：${g.tags.joinToString(" ")}")
            out.appendLine("正文：")
            out.appendLine(g.body)
            out.appendLine()
        }
        // 回复样本
        val replyDir = p.byId["chastity_control"]
        val replyText = ForumLocalGenerator.replyToUserComment(p, replyDir, "题", Random(42L), "我也在第 11 天")
        assertTrue("回复为空", replyText.isNotBlank())
        assertTrue("回复命中禁写规则: $replyText", ForumStyleGuard.sanitize(replyText, minChars = 1) == replyText)
        out.appendLine("【回复样本 · 贞操控制】")
        out.appendLine(replyText)
        out.appendLine()
        // 再补三篇不同口吻/体裁的样本：第三人称、清单式、极简
        val stylePicks = LinkedHashMap<String, Triple<ForumDirection, ForumKind, GeneratedForumPost>>()
        for (dir in p.directions) {
            for (kind in kinds) {
                val g = ForumLocalGenerator.post(p, dir, kind, Random((dir.id + kind.name).hashCode().toLong()))
                val th = detectThread(dir, g) ?: continue
                if (th.style in listOf("third", "list", "terse") && th.style !in stylePicks) {
                    stylePicks[th.style] = Triple(dir, kind, g)
                }
            }
            if (stylePicks.size >= 3) break
        }
        for ((style, pick) in stylePicks) {
            val (dir, kind, g) = pick
            out.appendLine("【${kind.name} · ${dir.name} · 口吻=$style】")
            out.appendLine("标题：${g.title}")
            out.appendLine("正文：")
            out.appendLine(g.body)
            out.appendLine()
        }
        // 有些帖子有标题、有些没有；有标题的也要够多不同
        assertTrue("variety too low: ${titles.size}", titles.size >= 20)
        assertTrue("titleless posts too few: $blankTitles", blankTitles >= 10)
        val replies = HashSet<String>()
        for (i in 0 until 200) {
            val dir = p.directions[Random(i.toLong()).nextInt(p.directions.size)]
            replies.add(ForumLocalGenerator.reply(p, dir, Random(i.toLong() * 31 + 7)))
        }
        assertTrue("reply variety too low: ${replies.size}", replies.size >= 30)
        val file = File("build/forum_samples.txt")
        file.parentFile?.mkdirs()
        file.writeText(out.toString(), Charsets.UTF_8)
        println(out.toString())
    }

    @Test
    fun localPostsAreCoherentAndVaryInLength() {
        val p = pack()
        var minLen = Int.MAX_VALUE
        var maxLen = 0
        var drafts = 0
        val stylesSeen = HashSet<String>()
        for (dir in p.directions) {
            for (i in 0 until 24) {
                val kind = ForumKind.entries[i % ForumKind.entries.size]
                val g = ForumLocalGenerator.post(p, dir, kind, Random(4000L + i * 97L + dir.id.hashCode()))
                val rawTitle = g.title.removePrefix("【性幻想】")
                val bodyLines = g.body.split("\n").map { it.trim().replace(Regex("^\\d+\\.\\s*"), "") }
                    .filter { it.isNotBlank() && !it.startsWith("先说清楚，这只是幻想") && !it.startsWith("这只是性幻想") }
                val candidates = dir.threads.filter { th ->
                    val titleOk = g.title.isBlank() || th.title == rawTitle || th.title.replace("我", "她") == rawTitle
                    if (!titleOk) return@filter false
                    fun conv(s: String): String = if (th.style == "third") s.replace("我", "她") else s
                    val allowed = (th.details + listOfNotNull(th.hook, th.after.takeIf { it.isNotBlank() }) +
                        dir.questions + dir.advices + dir.afters + listOf("这次想认真做一次，做完回来写感受。"))
                        .map { conv(it) }.toSet()
                    val startsOk = g.body.startsWith(conv(th.hook)) ||
                        th.details.any { g.body.startsWith(conv(it)) } ||
                        (th.style == "list" && th.details.isNotEmpty() && g.body.startsWith("1. " + conv(th.details[0])))
                    val allOk = bodyLines.all { it in allowed }
                    val terseOk = th.style != "terse" || g.body == conv(th.hook)
                    val thirdOk = th.style != "third" || !g.body.contains("我")
                    startsOk && allOk && terseOk && thirdOk
                }
                assertTrue("${dir.id} 找不到与正文匹配的成套帖子: ${g.body}", candidates.isNotEmpty())
                val t = candidates.first()
                stylesSeen.add(t.style)
                val len = g.body.length
                minLen = minOf(minLen, len)
                maxLen = maxOf(maxLen, len)
                drafts++
            }
        }
        assertTrue("生成次数太少", drafts >= 300)
        assertTrue("篇幅要有长短差别: min=$minLen max=$maxLen", maxLen - minLen >= 60)
        assertTrue("要有很短的帖子: min=$minLen", minLen <= 90)
        assertTrue("要有长帖: max=$maxLen", maxLen >= 130)
        assertTrue("要覆盖多种口吻/体裁: $stylesSeen", stylesSeen.containsAll(listOf("normal", "third", "list", "terse")))
    }

    private fun detectThread(dir: ForumDirection, g: GeneratedForumPost): ForumThread? {
        val raw = g.title.removePrefix("【性幻想】")
        if (g.title.isNotBlank()) {
            dir.threads.firstOrNull { it.title == raw || it.title.replace("我", "她") == raw }?.let { return it }
        }
        val first = g.body.lineSequence().firstOrNull()?.trim()?.replace(Regex("^\\d+\\.\\s*"), "") ?: return null
        return dir.threads.firstOrNull { th ->
            fun conv(s: String) = if (th.style == "third") s.replace("我", "她") else s
            conv(th.hook) == first || th.details.any { conv(it) == first }
        }
    }
}
