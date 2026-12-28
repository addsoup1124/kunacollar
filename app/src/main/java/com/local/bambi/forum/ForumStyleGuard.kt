package com.local.bambi.forum

/**
 * API 生成文本的“去 AI 味”守卫：按 forum_style.txt 的禁写清单做最低限度清理。
 * - 任何位置命中“时间概括 / 过程概括 / 比喻模板句”的句子直接删掉；
 * - 结尾命中“反思 / 所有权宣告 / 预兆 / 升华 / 不是…而是…”的句子从末尾逐句删掉，
 *   直到停在具体的动作、对话或事件上；
 * - 清完太短就返回 null，调用方回退本地生成（宁可不生成，也不放行 AI 腔）。
 * 纯函数，不依赖 Android，可直接单测。
 */
object ForumStyleGuard {

    /** 任何位置出现都该删掉的整句（时间概括、过程概括、解释性总结、比喻模板）。 */
    private val BANNED_ANYWHERE = listOf(
        Regex("不知过了(多久|多长时间)"),
        Regex("不知(道)?过了多久"),
        Regex("不知不觉"),
        Regex("接下来的(时间|日子|一段)"),
        Regex("第[一二三四五六七八九十0-9]+个小时"),
        Regex("连续接待了"),
        Regex("过了(多久|多长时间)"),
        Regex("只记得"),
        Regex("过程像流水"),
        Regex("计时开始了"),
        Regex("身体进入(了)?某种状态"),
        Regex("疼痛与快感混在一起"),
        // 比喻/模板修辞（文风文档里本来就明令禁止）
        Regex("仿佛|好似|宛如|如同|像是|像被点燃|像在诉说"),
        Regex("空气(都)?(仿佛)?(凝固|安静得)"),
        Regex("时间(都)?(仿佛)?(静止|凝固)"),
        Regex("一股暖流|心中涌起|不由自主|情不自禁"),
        // 转折腔 / 强调腔：给情况加戏，却没有身体感受
        Regex("直到.{0,12}才"),
        Regex("等.{0,10}才"),
        Regex("(差点|差一点).{0,10}才"),
        Regex("在.{0,12}之前.{0,8}(连|就|都)"),
        Regex("连.{0,6}都(不|没|不敢|说不|站不|动不|抬不)"),
    )

    /** 只检查结尾的句子；从末尾逐句删到不命中为止。 */
    private val BANNED_ENDING = listOf(
        Regex("从这一刻"),
        Regex("从今天开始|从今天起"),
        Regex("(事情|一切)(都)?开始(变得)?不一样"),
        Regex("忽然明白|突然明白|懂了|看清了"),
        Regex("那不是梦"),
        Regex("不是.{0,14}而是"),
        Regex("(人的轮廓|最后一点人性|存在的证明|身份的象征|作为人的)"),
        Regex("彻底改变|再也回不去"),
        Regex("隐约感觉"),
        Regex("还会发生什么"),
        Regex("什么都没有|空无一物"),
        Regex("即将出现|马上就会(有|出现)"),
        Regex("命运的齿轮|救赎|灵魂深处"),
        Regex("占有|宣告|归属|属于我|不再属于|不再是你自己|完全属于"),
        Regex("(她|我|他)(知道|意识到)"),
    )

    private val SENTENCE = Regex("[^。！？!?…\\n]+[。！？!?…]*")

    private fun splitSentences(paragraph: String): List<String> =
        SENTENCE.findAll(paragraph).map { it.value.trim() }.filter { it.isNotEmpty() }.toList()

    private fun hitsAnywhere(sentence: String): Boolean =
        BANNED_ANYWHERE.any { it.containsMatchIn(sentence) }

    private fun hitsEnding(sentence: String): Boolean =
        BANNED_ENDING.any { it.containsMatchIn(sentence) }

    /**
     * 清理一段文本；删完为空或只剩太短的内容时返回 null。
     * @param minChars 清理后至少保留多少个非空白字符，低于此值视为这次生成作废。
     */
    fun sanitize(text: String, minChars: Int = 1): String? {
        val paragraphs = text.trim().split(Regex("\\n+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (paragraphs.isEmpty()) return null

        // 1) 删掉命中总结 / 比喻 / 模板的句子
        val cleaned = paragraphs.map { p ->
            joinSentences(splitSentences(p).filter { !hitsAnywhere(it) })
        }.filter { it.isNotBlank() }.toMutableList()
        if (cleaned.isEmpty()) return null

        // 2) 从结尾逐句删掉禁写结尾；删空了就再往前一段看
        var guard = 0
        while (cleaned.isNotEmpty() && guard++ < 40) {
            val lastIdx = cleaned.lastIndex
            val sents = splitSentences(cleaned[lastIdx]).toMutableList()
            var changed = false
            while (sents.isNotEmpty() && hitsEnding(sents.last())) {
                sents.removeAt(sents.lastIndex)
                changed = true
            }
            if (sents.isEmpty()) {
                cleaned.removeAt(lastIdx)
                changed = true
            } else if (changed) {
                cleaned[lastIdx] = joinSentences(sents)
            }
            if (!changed) break
        }
        if (cleaned.isEmpty()) return null

        val out = cleaned.joinToString("\n\n")
        return if (out.count { !it.isWhitespace() } >= minChars) out else null
    }

    private fun joinSentences(sentences: List<String>): String = sentences.joinToString("")
}
