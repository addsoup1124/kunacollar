package com.local.bambi.forum

import java.util.Random

data class GeneratedForumPost(
    val title: String,
    val body: String,
    val tags: List<String>,
    val kind: ForumKind,
    val directionId: String,
    val elementIds: List<String>,
    val bountyTitle: String?,
    val task: ForumTaskSpec?,
)

/**
 * 本地档生成：只做"方向包 + 片段库组合"，不调用 API。
 * 片段不足时回退到方向名/通用片段，保证不会生成空文本。
 */
object ForumLocalGenerator {

    fun post(pack: ForumContentPack, dir: ForumDirection, kind: ForumKind, rng: Random): GeneratedForumPost {
        // 有“成套帖子”就整套取：标题/开头/细节/事后同一场景；
        // 没有的话回退旧的独立拼接（兼容旧包与单测里的手写方向）。
        val thread = if (dir.threads.isNotEmpty()) dir.threads[rng.nextInt(dir.threads.size)] else null
        val style = thread?.style ?: "normal"
        val rawTitle = thread?.title ?: pick(dir.titles, rng) ?: "${dir.name}的记录"
        // 不是每条帖子都有标题：约 45% 不带标题，直接正文；有标题时按原规则加幻想前缀
        val title = when {
            rng.nextFloat() < 0.45f -> ""
            dir.reality == "fantasy" && !rawTitle.contains("幻想") -> "【性幻想】$rawTitle"
            else -> rawTitle
        }
        val hook: String
        val details: List<String>
        if (thread != null) {
            hook = thread.hook
            // 同一套里按短/中/长取：hook 和 details 本来就是同一场景的两种写法，
            // 不能同时用（会重复），所以短帖用开头，中帖 1 段细节，长帖把细节写完。
            val roll = rng.nextFloat()
            details = when (style) {
                "terse" -> emptyList()
                "list" -> thread.details
                else -> if (thread.details.isEmpty() || roll < 0.30f) {
                    emptyList()
                } else {
                    val count = if (roll < 0.65f) 1 else thread.details.size
                    thread.details.take(count)
                }
            }
        } else {
            hook = pick(dir.hooks, rng) ?: "${dir.name}相关的事，这两天又被提起。"
            details = listOf(pick(dir.details, rng) ?: dir.core.ifBlank { "过程比结果更难熬。" })
        }
        val after = thread?.after?.takeIf { it.isNotBlank() }
            ?: pick(dir.afters, rng) ?: "写下来的时候还是有点缓不过来。"
        val question = pick(dir.questions, rng) ?: "你们遇到这种情况会怎么处理？"
        val advice = pick(dir.advices, rng) ?: "我自己的办法是先把节奏放慢，别硬撑。"
        var taskMeta: ForumTaskMeta? = null
        val task = if (kind == ForumKind.BOUNTY) {
            if (dir.tasks.isNotEmpty()) {
                val idx = rng.nextInt(dir.tasks.size)
                taskMeta = dir.taskSpecs.getOrNull(idx)
                dir.tasks[idx]
            } else "给自己安排一个和${dir.name}有关的小任务"
        } else null
        // 结构也有长短：不一定每次都凑满“开头+细节+收尾”，收尾也不是每条都带
        val paragraphs = ArrayList<String>()
        if (thread == null) {
            // 旧的独立拼接路径：保留原来的 hook + detail 结构
            paragraphs.add(hook)
            paragraphs.addAll(details)
        } else if (style == "list" && details.isNotEmpty()) {
            // 清单式：把同一场景的几段细节编成 1. 2. 3.
            paragraphs.add(details.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n"))
        } else if (details.isEmpty()) {
            paragraphs.add(hook)
        } else {
            paragraphs.addAll(details)
        }
        if (style != "terse") {
            when (kind) {
                ForumKind.DISCUSSION -> if (rng.nextFloat() < 0.85f) paragraphs.add(question)
                ForumKind.EXPERIENCE -> if (rng.nextFloat() < 0.85f) paragraphs.add(advice)
                ForumKind.TASK_LOG -> paragraphs.add(after)
                ForumKind.BOUNTY -> {
                    paragraphs.add("这次想认真做一次，做完回来写感受。")
                    if (rng.nextFloat() < 0.85f) paragraphs.add(after)
                }
            }
        }
        val baseBody = paragraphs.joinToString("\n\n")
        // 论坛背景是现实：触手/异种等只能作为幻想，不能被读成真实经历。
        val body = if (dir.reality == "fantasy" && !baseBody.contains("幻想") && !baseBody.contains("梦")) {
            "$baseBody\n\n先说清楚，这只是幻想，不是现实里发生的事。"
        } else baseBody
        // 第三人称小作文：把“我”换成“她”，帖子写成一段旁观/转述体
        val displayTitle = if (style == "third") title.replace("我", "她") else title
        val displayBody = if (style == "third") body.replace("我", "她") else body
        val tags = LinkedHashSet<String>()
        if (dir.reality == "fantasy") {
            tags.add("#性幻想")
            (dir.tags + dir.elements).firstOrNull { it.isNotBlank() }?.let { tags.add("#$it") }
        } else {
            dir.tags.randomOrNull(rng)?.let { tags.add("#$it") }
            val pool = (dir.tags + dir.elements).filter { it.isNotBlank() && "#$it" !in tags }
            repeat(2) {
                if (pool.isNotEmpty() && tags.size < 3) {
                    val t = pool[rng.nextInt(pool.size)]
                    tags.add("#$t")
                }
            }
            if (tags.isEmpty()) tags.add("#${dir.name}")
        }
        val elements = ArrayList<String>()
        val pool = dir.elements.filter { it.isNotBlank() }
        if (pool.isNotEmpty()) {
            elements.add(pool[rng.nextInt(pool.size)])
            if (pool.size > 1 && rng.nextBoolean()) {
                val second = pool[rng.nextInt(pool.size)]
                if (second != elements[0]) elements.add(second)
            }
        }
        val fallbackOutdoor = dir.id == "public_exposure" || dir.id == "pet_play"
        val outdoor = taskMeta?.outdoor ?: fallbackOutdoor
        val spec = if (kind == ForumKind.BOUNTY) {
            ForumTaskSpec(
                instruction = task ?: displayTitle,
                placeMode = if (outdoor) "outdoor" else "none",
                // 文本库带 taskSpecs 就按任务自己的地点/时长，避免“任务写十分钟、地图写约 25 分钟”
                minutes = if (taskMeta != null) taskMeta.minutes else 5 + rng.nextInt(36),
                indoor = !outdoor,
                intensity = (taskMeta?.intensity ?: dir.intensity).coerceIn(1, 5),
                // 凭证只收照片：旧包/缺 taskSpecs 时也按 photo 兜底，不能退化成“标记完成”。
                proofKind = taskMeta?.proof ?: "photo",
                placeType = taskMeta?.placeType ?: if (outdoor) "point" else "none",
                radiusM = taskMeta?.radiusM ?: if (outdoor) 60 else 0,
                poiCategories = ForumTaskRules.inferPoiCategories(task ?: displayTitle, dir.id),
            )
        } else null
        return GeneratedForumPost(
            title = displayTitle,
            body = displayBody,
            tags = tags.take(3).toList(),
            kind = kind,
            directionId = dir.id,
            elementIds = elements,
            bountyTitle = task,
            task = spec,
        )
    }

    fun reply(pack: ForumContentPack, dir: ForumDirection?, rng: Random): String {
        val own = dir?.replies ?: emptyList()
        val pool = if (own.isNotEmpty() && rng.nextFloat() < 0.72f) own else pack.genericReplies
        return pick(pool, rng) ?: "你这样写出来，我看着也跟着紧张。"
    }

    fun replyToUserComment(
        pack: ForumContentPack,
        dir: ForumDirection?,
        postTitle: String,
        rng: Random,
        userComment: String? = null,
    ): String {
        // 本地档不伪装成真的读懂长文，用一句承接 + 方向片段；API 档才带完整上下文。
        val base = reply(pack, dir, rng)
        val openers = listOf(
            "你说的这个，我也遇到过。",
            "你这条我看了两遍。",
            "我懂你说的那种感觉。",
            "你写出来了，我就接一句。",
        )
        return openers[rng.nextInt(openers.size)] + base
    }

    private fun pick(pool: List<String>, rng: Random): String? =
        if (pool.isEmpty()) null else pool[rng.nextInt(pool.size)]

    private fun List<String>.randomOrNull(rng: Random): String? =
        if (isEmpty()) null else this[rng.nextInt(size)]
}
