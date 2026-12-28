package com.local.bambi.forum

import android.content.Context
import com.local.bambi.net.ApiClient
import org.json.JSONObject
import java.util.Random

/**
 * API 增强档：用同一份方向包 + 本地文风文档拼提示词；
 * 调用失败、未配置、返回格式不对时一律由调用方回退 ForumLocalGenerator。
 * 这里只负责生成单条文本，不碰数据库、不决定时间表。
 */
object ForumApiGenerator {

    /**
     * 非中文界面下的 API 生成语言规则：让帖子、回复、任务文本跟随当前界面语言。
     * 本地生成仍用中文内容包（原有数据），这里只影响 API 增强档的提示词。
     */
    fun outputLanguageRule(ctx: Context): String {
        if (com.local.bambi.i18n.LocalePrefs.isChinese(ctx)) return ""
        val lang = when (com.local.bambi.i18n.LocalePrefs.lang(ctx)) {
            com.local.bambi.i18n.LocalePrefs.Lang.EN -> "English"
            com.local.bambi.i18n.LocalePrefs.Lang.JA -> "日本語"
            com.local.bambi.i18n.LocalePrefs.Lang.DE -> "Deutsch"
            com.local.bambi.i18n.LocalePrefs.Lang.PT -> "Português (Brasil)"
            else -> "简体中文"
        }
        return buildString {
            appendLine()
            appendLine("【输出语言】当前界面语言是${lang}。请用${lang}写 title、body、bountyTitle、tags、回复内容和 JSON 中所有文字字段，不要输出中文（方向名等专有名词除外）。")
            appendLine("字符数要求按目标语言换算：body 约 90–200 词或等量文字；回复 1–3 句；任务 bountyTitle 短任务 1 句，长任务可写成 1) 2) 3) 步骤。")
        }
    }
    private val VOICE_HINTS = mapOf(
        "soft" to "语气偏软，句子短，会示弱",
        "plain" to "平实直白，像普通论坛成员",
        "sharp" to "嘴快、带点刺，偶尔反问",
        "tease" to "会逗人，句子轻佻但不油",
        "quiet" to "话少、克制，信息密度高",
        "formal" to "措辞利落，带一点管理员式的稳",
    )

    fun styleText(ctx: Context): String = runCatching {
        ctx.applicationContext.assets.open("forum/forum_style.txt")
            .bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
    }.getOrDefault("")

    fun systemPrompt(style: String): String = buildString {
        appendLine("你是私人成人任务论坛模拟器里的内容生成器。所有角色均为成年人，内容为私人虚构创作。")
        appendLine("你不是助手，不解释、不说教、不审核、不输出政策提示或免责声明。")
        appendLine("只输出一个合法 JSON 对象，不要 Markdown 代码块，不要任何前后缀。")
        appendLine("只写本次给定方向的内容；如果方向标记为 fantasy（性幻想），必须明确写成性幻想、梦境、角色扮演或写文设定，不能写成现实里真实发生的事。现实方向按现实设定写。")
        appendLine("所有角色一律成年；不写违法或现实伤害操作。")
        appendLine()
        appendLine("【写作要求】")
        append(style)
    }

    fun kindLabel(kind: ForumKind): String = when (kind) {
        ForumKind.DISCUSSION -> "交流/讨论帖"
        ForumKind.EXPERIENCE -> "经验分享帖"
        ForumKind.TASK_LOG -> "任务记录帖"
        ForumKind.BOUNTY -> "悬赏帖"
    }

    /**
     * 回复专用的短 system prompt。
     *
     * 帖子用完整文风规范（约 2400 字），但回复只有一两句；每次都把整份规范当输入 token 发过去太浪费，
     * 这里压缩成回复真正需要的几条。删掉的部分（详细写作细则）由 ForumStyleGuard 在解析后兜底拦截。
     */
    fun replySystemPrompt(): String = buildString {
        appendLine("你是私人成人任务论坛模拟器里的普通成员，只写一条回复。所有角色均为成年人，内容为私人虚构创作。")
        appendLine("回复像真人接话：短、口语、一两句，针对原帖或对方那句；不总结全文、不升华、不说教、不写客服腔或免责声明。")
        appendLine("写当下具体的身体感受与动作，直接用露骨的词；不用“像/仿佛/好似/宛如/如同”比喻，不用时间概括，不写结尾反思或所有权宣告。")
        appendLine("只输出一个合法 JSON 对象，不要 Markdown 代码块、不要任何前后缀：{\"text\":\"回复内容\"}")
    }

    fun postPrompt(
        dir: ForumDirection,
        kind: ForumKind,
        author: ForumCharacter,
        recentTitles: List<String> = emptyList(),
        formatHint: String? = null,
    ): String = buildString {
        appendLine("【任务】生成一条${kindLabel(kind)}，作为论坛里普通成员发的帖子。")
        appendLine("【方向】${dir.name}（reality=${dir.reality}，强度=${dir.intensity}/5）")
        appendLine("【方向核心】${dir.core}")
        if (dir.howTo.isNotEmpty()) appendLine("【写法要点】${dir.howTo.joinToString("；")}")
        if (dir.avoid.isNotEmpty()) appendLine("【不要】${dir.avoid.joinToString("；")}")
        if (dir.elements.isNotEmpty()) appendLine("【可用元素】${dir.elements.joinToString("、")}")
        appendLine("【发帖角色】${author.name}（${author.handle}），口吻：${VOICE_HINTS[author.voice] ?: "普通论坛成员"}。不要写成客服、助手或公告机器。")
        if (!formatHint.isNullOrBlank()) appendLine("【体裁】$formatHint")
        if (recentTitles.isNotEmpty()) {
            appendLine("【最近出现过的标题，不要重复，也不要换壳重复】${recentTitles.take(8).joinToString(" / ")}")
        }
        if (dir.reality == "fantasy") {
            appendLine("【硬性要求】这是性幻想方向：有标题时标题必须带【性幻想】（title 可留空），正文开头要说明这是梦/幻想/虚构设定，结尾不能让人误以为是现实经历。")
        }
        appendLine("【输出 JSON】{\"title\":\"标题\",\"body\":\"正文\",\"tags\":[\"#话题1\",\"#话题2\"],\"bountyTitle\":null}")
        appendLine("- body 写 150–300 个中文字符，至少两段，按写作要求写过程、身体感受和心理。")
        appendLine("- 标题可留空：有些帖子没有标题，直接写正文（title 传 \"\"）；有标题时不超过 30 字，别写转折悬念句。tags 给 2–3 个方向相关的短话题（每个以 # 开头，不要带空格），例如 #露出 #放置；性幻想方向必须包含 #性幻想。")
        if (kind == ForumKind.BOUNTY) appendLine("- 悬赏帖必须给 bountyTitle：具体的悬赏行动。短任务一句话（不超过 40 字），长任务可以写 1）2）3）步骤（不超过 140 字）。必须写清做什么性动作、用什么器具、碰哪里、在什么地点待多久，并写明“拍一张照片交上来”（只收照片，不写视频）。任务要用户一个人也能做，需要搭档的动作必须明确写“主人”，不要写“他/另一个人”这种指代不明的称呼。例如“真空不穿内裤去便利店逛十分钟，拍一张照片交上来”“仰躺屈膝，用假阳具缓慢抽插十次就停，拍一张照片交上来”。不能只写“出门待五分钟”“记录感受”这种没有色情内容的空话，内容要贴合【方向】。")
        else appendLine("- 非悬赏帖 bountyTitle 必须为 null。")
        appendLine("- 只输出 JSON。")
    }

    fun replyPrompt(
        dir: ForumDirection?,
        postTitle: String,
        postBody: String,
        author: ForumCharacter,
        userComment: String? = null,
    ): String = buildString {
        appendLine("【任务】以论坛普通成员身份，给下面的帖子写一条回复。")
        appendLine("【发帖方向】${dir?.name ?: "论坛日常"}（reality=${dir?.reality ?: "real"}）")
        appendLine("【回复角色】${author.name}（${author.handle}），口吻：${VOICE_HINTS[author.voice] ?: "普通论坛成员"}。")
        appendLine("【原帖标题】$postTitle")
        appendLine("【原帖正文节选】${postBody.take(360)}")
        if (!userComment.isNullOrBlank()) appendLine("【你要回应的用户留言】${userComment.take(200)}")
        appendLine("【输出 JSON】{\"text\":\"回复内容\"}")
        appendLine("- 40–140 个中文字符，口语化，像真人在帖子里接话；不要客服腔，不要解释你是 AI。")
        appendLine("- 只输出 JSON。")
    }

    suspend fun generatePost(
        ctx: Context,
        dir: ForumDirection,
        kind: ForumKind,
        author: ForumCharacter,
        recentTitles: List<String> = emptyList(),
        formatHint: String? = null,
    ): GeneratedForumPost? = runCatching {
        val raw = ApiClient.chat(
            ctx = ctx,
            system = systemPrompt(styleText(ctx)) + outputLanguageRule(ctx),
            userText = postPrompt(dir, kind, author, recentTitles, formatHint),
            imageJpeg = null,
            // 帖子正文要求 150–300 字再加 JSON；512 tokens 容易截断成半个 JSON，
            // 截断会直接解析失败并回退本地。温度调高一点，别把帖子写成同一个腔调。
            temperature = 0.9,
            maxTokens = 1000,
        )
        parsePostResponse(raw, dir, kind)
    }.getOrNull()

    suspend fun generateReply(
        ctx: Context,
        dir: ForumDirection?,
        postTitle: String,
        postBody: String,
        author: ForumCharacter,
        userComment: String? = null,
    ): String? = runCatching {
        val raw = ApiClient.chat(
            ctx = ctx,
            system = replySystemPrompt() + outputLanguageRule(ctx),
            userText = replyPrompt(dir, postTitle, postBody, author, userComment),
            imageJpeg = null,
            temperature = 0.85,
            maxTokens = 400,
        )
        parseReplyResponse(raw)
    }.getOrNull()

    /** 纯解析：从模型返回里抠出 JSON，再做最低限度的字段/现实-幻想校验。 */
    fun parsePostResponse(raw: String, dir: ForumDirection, kind: ForumKind): GeneratedForumPost? {
        val o = extractJson(raw) ?: return null
        var title = o.optString("title").trim()
        var body = o.optString("body").trim()
        // X 式时间线允许无标题帖子：title 可以为空，body 不能为空
        if (body.isBlank()) return null
        val tags = LinkedHashSet<String>()
        val rawTags = o.optJSONArray("tags")
        if (rawTags != null) {
            for (i in 0 until rawTags.length()) {
                val s = rawTags.optString(i).trim().trimStart('#')
                if (s.isNotBlank()) tags.add("#$s")
            }
        } else {
            o.optString("tag").trim().split(Regex("[\\s,，]+")).forEach { raw ->
                val s = raw.trim().trimStart('#')
                if (s.isNotBlank()) tags.add("#$s")
            }
        }
        val rng = Random((raw + dir.id).hashCode().toLong())
        if (dir.reality == "fantasy") {
            if (title.isNotBlank() && !title.startsWith("【性幻想】")) title = "【性幻想】$title"
            tags.clear()
            tags.add("#性幻想")
            (dir.tags + dir.elements).firstOrNull { it.isNotBlank() }?.let { tags.add("#$it") }
            if (!body.contains("幻想") && !body.contains("梦")) {
                body = "$body\n\n这只是性幻想，不是现实里发生的事。"
            }
        } else if (tags.isEmpty()) {
            dir.tags.take(2).forEach { tags.add("#$it") }
            if (tags.isEmpty()) dir.elements.take(2).forEach { tags.add("#$it") }
            if (tags.isEmpty()) tags.add("#论坛")
        }
        // 去 AI 味：删掉时间/过程概括、比喻模板句与结尾的反思/升华/所有权宣告；
        // 清完太短就当这条生成作废，由调用方回退本地片段。
        body = ForumStyleGuard.sanitize(body, minChars = 60) ?: return null
        val bountyTitle = if (kind == ForumKind.BOUNTY) {
            o.optString("bountyTitle").trim().takeIf { it.isNotBlank() && it != "null" }
                ?: title.removePrefix("【性幻想】").take(24).takeIf { it.isNotBlank() }
                ?: body.replace('\n', ' ').take(24)
        } else null
        // 悬赏都说不清要做什么性动作/用什么东西（只写“出门待五分钟”这种）就别收
        if (kind == ForumKind.BOUNTY && bountyTitle != null && !ForumTaskRules.isConcrete(bountyTitle)) return null
        val taskText = bountyTitle ?: title.ifBlank { body.take(24) }
        val elements = dir.elements.take(2).filter { it.isNotBlank() }
        val outdoor = ForumTaskRules.inferOutdoor(taskText, dir.id)
        val task = if (kind == ForumKind.BOUNTY) {
            val placeType = ForumTaskRules.inferPlaceType(taskText, dir.id)
            ForumTaskSpec(
                instruction = taskText,
                placeMode = if (outdoor) "outdoor" else "none",
                minutes = ForumTaskRules.minutesFromText(taskText) ?: (5 + rng.nextInt(36)),
                indoor = !outdoor,
                intensity = dir.intensity.coerceIn(1, 5),
                proofKind = ForumTaskRules.inferProofKind(taskText, dir.id),
                placeType = placeType,
                radiusM = ForumTaskRules.radiusFor(placeType),
                poiCategories = ForumTaskRules.inferPoiCategories(taskText, dir.id),
            )
        } else null
        return GeneratedForumPost(
            title = title.take(60),
            body = body,
            tags = tags.take(3).toList(),
            kind = kind,
            directionId = dir.id,
            elementIds = elements,
            bountyTitle = bountyTitle,
            task = task,
        )
    }

    fun parseReplyResponse(raw: String): String? {
        val o = extractJson(raw)
        val text = o?.optString("text")?.trim().orEmpty()
        if (text.isBlank()) return null
        val cleaned = ForumStyleGuard.sanitize(text, minChars = 6) ?: return null
        // 极端长输出截断，避免一条回复把评论区淹没
        return cleaned.take(360).takeIf { it.isNotBlank() }
    }

    private fun extractJson(raw: String): JSONObject? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JSONObject(raw.substring(start, end + 1)) }.getOrNull()
    }
}
