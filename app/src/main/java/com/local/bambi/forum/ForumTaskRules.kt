package com.local.bambi.forum

import com.local.bambi.map.PoiCategory

/**
 * 悬赏任务的硬规则：
 * - 任务文字必须是具体的性/身体动作或道具，不能只写“出门待五分钟”“记录感受”；
 * - 地图用的 outdoor 与分钟数，要么来自文本库的 taskSpecs，要么从文字里推断（API 生成档）。
 */
object ForumTaskRules {

    /** 至少命中一个明确的性/身体/道具词，才算“说得具体”。不包含地点词、时间词和“写/记录”这类空话。 */
    private val CONCRETE = listOf(
        "内裤", "真空", "跳蛋", "阳具", "口球", "乳夹", "项圈", "牵绳", "绳", "蜡", "电击", "鞭",
        "夹", "跪", "锁", "贞操", "爬", "穴", "阴", "乳头", "乳尖", "乳环", "高潮", "寸止", "边缘", "临界",
        "潮吹", "失禁", "灌", "摸", "舔", "含", "咬", "抽插", "插", "露", "胸", "丝袜", "女仆",
        "自慰", "拍打", "报数", "幻想", "触手", "史莱姆", "产卵", "亲", "抱", "喂", "食盆", "笼",
        "臀", "屁股", "脚", "自述", "羞辱", "称呼", "主人", "脱", "裸", "淫", "射", "精", "硬",
        "湿", "羞耻", "口交", "骚", "逼", "鸡巴", "阴蒂", "性", "吻", "腿",
        "绑", "狗", "训", "用我", "骂", "纹身", "穿孔", "穿刺", "针", "三个人",
        "蒙眼", "蒙着", "蒙上", "碰", "操", "尿", "罚站", "调教", "站着", "晾",
    )

    /** 明确的外出地点词：不能被 “椅子/里面/外面” 这类泛词误伤。 */
    private val OUTDOOR_VENUE = listOf(
        "公园", "长椅", "便利店", "超市", "商场", "试衣间", "地铁", "公交", "货架", "门口",
        "park", "supermarket", "convenience", "mall", "subway", "station", "cafe", "restaurant", "store",
        "Supermarkt", "Bahnhof", "Straße", "Kaufhaus", "Restaurant", "Café",
        "parque", "supermercado", "mercado", "metrô", "estação", "café", "restaurante", "loja",
        "公園", "コンビニ", "スーパー", "駅", "カフェ", "レストラン", "店",
    )

    private val OUTDOOR = listOf(
        "出门", "户外", "楼下", "街上", "路边", "公共场合", "在外面", "试衣间", "货架",
    )

    private val INDOOR = listOf(
        "在家", "家里", "房间", "卧室", "客厅", "浴室", "床上", "床边", "椅子上", "镜子前",
        "地毯", "硬地", "餐桌", "厨房", "沙发", "出门前", "回家后", "屋里",
        "at home", "in my room", "in the bedroom", "in the bathroom", "in bed",
        "zu Hause", "im Zimmer", "im Badezimmer", "im Schlafzimmer",
        "em casa", "no quarto", "no banheiro", "na cama",
        "家で", "部屋で", "ベッドの上", "お風呂",
    )

    fun isConcrete(text: String): Boolean {
        if (text.isBlank()) return false
        if (CONCRETE.any { text.contains(it) }) return true
        // API 生成跟随界面语言时（English / Deutsch / Português / 日本語）没有中文关键词可匹配：
        // 日文按假名识别，其他按拉丁文本长度做最低限度判断；中文仍严格走上面的关键词表。
        val kana = text.any { it.code in 0x3040..0x30FF }
        if (kana) return text.trim().length >= 10
        val hasCjk = text.any { it.code in 0x4E00..0x9FFF }
        return !hasCjk && text.trim().length >= 12
    }

    fun inferOutdoor(text: String, directionId: String): Boolean {
        if (INDOOR.any { text.contains(it) }) return false
        // “公园长椅上”不能被“椅上/椅子上”判成室内；“只听外面的声音”也不该算户外任务。
        if (OUTDOOR_VENUE.any { text.contains(it) }) return true
        if (OUTDOOR.any { text.contains(it) }) return true
        return directionId == "public_exposure"
    }

    /**
     * 任务的凭证方式。DeepSeek 这类对话模型只能看图片、看不了视频，
     * 所以现在所有任务统一只收照片：不管文字里写的是拍照片、录视频还是写下来，凭证都按 photo 走。
     */
    fun inferProofKind(instruction: String, directionId: String): String {
        return "photo"
    }

    /** 点位 = 到达一个具体地点待着；范围 = 在一片区域内走动。 */
    fun inferPlaceType(instruction: String, directionId: String): String {
        if (!inferOutdoor(instruction, directionId)) return "none"
        val venue = listOf("便利店", "超市", "试衣间", "地铁口", "长椅", "厕所", "商场", "公园")
        if (venue.any { instruction.contains(it) }) return "point"
        if (instruction.contains("逛") || instruction.contains("人多的地方") ||
            instruction.contains("楼下") || instruction.contains("走")
        ) return "area"
        return "point"
    }

    fun radiusFor(placeType: String): Int = when (placeType) {
        "area" -> 200
        "point" -> 60
        else -> 0
    }

    /** 任务文字明确提到的户外地点 → 本机地图 POI 类别；地图落点优先使用真实 POI 候选。 */
    private val POI_HINTS: List<Pair<String, List<PoiCategory>>> = listOf(
        "便利店" to listOf(PoiCategory.CONVENIENCE),
        "超市" to listOf(PoiCategory.SUPERMARKET),
        "商场" to listOf(PoiCategory.MALL, PoiCategory.DEPARTMENT_STORE),
        "试衣间" to listOf(PoiCategory.CLOTHING, PoiCategory.MALL),
        "公园" to listOf(PoiCategory.PARK),
        "长椅" to listOf(PoiCategory.PARK),
        "咖啡" to listOf(PoiCategory.CAFE),
        "餐厅" to listOf(PoiCategory.RESTAURANT),
        "饭店" to listOf(PoiCategory.RESTAURANT),
        "地铁" to listOf(PoiCategory.SUBWAY),
        "公交" to listOf(PoiCategory.BUS_STOP),
        "厕所" to listOf(PoiCategory.TOILETS),
        "书店" to listOf(PoiCategory.BOOKS),
        "药店" to listOf(PoiCategory.PHARMACY),
        "医院" to listOf(PoiCategory.HOSPITAL),
        "图书馆" to listOf(PoiCategory.LIBRARY),
        "电影院" to listOf(PoiCategory.CINEMA),
        "健身房" to listOf(PoiCategory.FITNESS_CENTRE),
        "货架" to listOf(PoiCategory.CONVENIENCE, PoiCategory.SUPERMARKET),
    )

    fun inferPoiCategories(instruction: String, directionId: String): List<String> {
        val out = LinkedHashSet<String>()
        for ((word, cats) in POI_HINTS) if (instruction.contains(word)) cats.forEach { out += it.id }
        return out.toList()
    }

    /**
     * 从“十分钟 / 30分钟 / 半小时 / 三分钟”里抠分钟数。
     * 多个时长时取最早出现的那一个（总时长通常写在前面：“憋尿十分钟：…等 30 分钟” → 10），
     * 避免多步骤任务里步骤的小时长把总时长顶掉。
     */
    fun minutesFromText(text: String): Int? {
        val candidates = ArrayList<Pair<Int, Int>>() // (出现位置, 分钟)
        Regex("(\\d{1,3})\\s*分钟").findAll(text).forEach { m ->
            m.groupValues[1].toIntOrNull()?.takeIf { it > 0 }?.let { candidates.add(m.range.first to it) }
        }
        Regex("([一二两三四五六七八九十]{1,3})\\s*分钟").findAll(text).forEach { m ->
            cnNumber(m.groupValues[1])?.takeIf { it > 0 }?.let { candidates.add(m.range.first to it) }
        }
        Regex("半\\s*小时").findAll(text).forEach { m -> candidates.add(m.range.first to 30) }
        Regex("([一二两三四五六七八九十\\d]{1,3})\\s*个?\\s*小时").findAll(text).forEach { m ->
            val raw = m.groupValues[1]
            val h = raw.toIntOrNull() ?: cnNumber(raw)
            if (h != null && h > 0) candidates.add(m.range.first to h * 60)
        }
        // 非中文任务文本（API 生成跟随界面语言）：分钟/分
        Regex("(\\d{1,3})\\s*(?:min|mins|minute|minutes|Minuten|minuto|minutos)\\b", RegexOption.IGNORE_CASE).findAll(text).forEach { m ->
            m.groupValues[1].toIntOrNull()?.takeIf { it > 0 }?.let { candidates.add(m.range.first to it) }
        }
        Regex("(\\d{1,3})\\s*分(?:鐘|钟)?").findAll(text).forEach { m ->
            m.groupValues[1].toIntOrNull()?.takeIf { it > 0 }?.let { candidates.add(m.range.first to it) }
        }
        return candidates.minByOrNull { it.first }?.second
    }

    private fun cnNumber(s: String): Int? {
        val digits = mapOf(
            '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        )
        if (s.isEmpty()) return null
        val ten = s.indexOf('十')
        if (ten < 0) return digits[s[0]]
        val tens = if (ten == 0) 1 else digits[s[0]] ?: return null
        val ones = if (ten == s.length - 1) 0 else digits[s[ten + 1]] ?: return null
        return tens * 10 + ones
    }
}
