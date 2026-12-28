package com.local.bambi.forum

import java.util.Random

/**
 * 世界成员的名字 / ID 池。
 * 不走"姓氏+名字"的虚拟人名套路：昵称混合生活、色情、娱乐、抽象；
 * handle 是论坛式 ID（可中二、可抽象、可带数字），同一个世界内不重复。
 */
object ForumNamePool {
    private val NAMES = listOf(
        // 生活 / 娱乐 / 抽象
        "半夜三点", "锁了三个月", "夜猫子", "楼下有人", "路过", "不敢说话", "记账的人",
        "镜子恐惧症", "老学员", "新来的", "已读不回", "摸鱼中", "今天不营业", "明早再说",
        "熬夜冠军", "电子榨菜", "禁止访问", "404", "用户不存在", "null", "undefined",
        "服务器繁忙", "人类观察", "在逃人员", "精神状态良好", "已退出群聊", "AAA批发部",
        "你猜", "收到", "好的", "不熟", "别问", "匿名用户", "路人甲", "路人乙", "凌晨四点",
        "没有名字", "外卖到了", "早八人", "睡不醒", "赛博精神病", "量子叠加态", "发疯文学",
        "摸不着头脑", "我超凶", "拒绝内耗", "别看了", "装死中", "未命名", "猫猫观察员",
        "电子宠物", "被窝常驻", "今天也很困", "明天再说", "已下线", "沉默用户", "收到请回答",
        // 色情 / 圈内
        "今天也想被用", "绳子不够紧", "口球很乖", "小骚狗", "母狗一号", "主人的狗", "欠管教",
        "要坏了", "湿答答", "想被牵着", "锁着的人", "钥匙在哪", "震动棒没电了", "不准高潮",
        "刚被放出来", "还想要", "被训服了", "项圈有点紧", "狗笼常驻", "欠主人一次", "骚得刚好",
        "小穴还在跳", "又被罚跪", "今天没被允许", "主人的小母狗", "憋得难受", "想被检查",
    )

    private val HANDLE_BASES = listOf(
        "locked_4_days", "night_owl", "no_more_dm", "whoami", "not_found", "404", "deleted",
        "user_null", "uwu_404", "sweet_pup", "owned_pup", "collar_lover", "dry_dream", "wet_dream",
        "key_in_hand", "rope_burn", "just_lurking", "r00t", "guest", "anon", "ghost", "sleepy",
        "lazy_bean", "error_500", "not_your_dog", "ownerless", "caged", "lewd_cat", "bad_dog",
        "no_idea", "zzz", "waiting", "in_the_dark", "lol", "ok", "fine", "unsaved", "offline",
        "online", "muted", "momo", "pupu", "x_x", "ovo", "uwu", "o_o", "no_signal",
        "lost_in_rain", "a_little_lost", "sugar_free", "not_ok", "too_much", "empty", "wired",
        "cute_pup", "knot_ok", "leash_life", "bad_bitch", "good_pet", "locked_in", "key_lost",
    )

    private val HANDLE_SUFFIXES = listOf("", "_", "_2", "_0", "_404", "_x", "_uwu", "_nya", "_ovo", "_zzz")

    fun newName(rng: Random, used: MutableSet<String>): String {
        repeat(40) {
            val base = NAMES[rng.nextInt(NAMES.size)]
            val candidate = if (used.contains(base)) "$base·${rng.nextInt(90) + 10}" else base
            if (used.add(candidate)) return candidate
        }
        var n = rng.nextInt(900) + 100
        while (!used.add("路人$n")) n = rng.nextInt(900) + 100
        return "路人$n"
    }

    fun newHandle(rng: Random, used: MutableSet<String>): String {
        repeat(60) {
            val base = HANDLE_BASES[rng.nextInt(HANDLE_BASES.size)]
            val suffix = HANDLE_SUFFIXES[rng.nextInt(HANDLE_SUFFIXES.size)]
            val num = if (rng.nextBoolean()) rng.nextInt(90 + 10).toString() else ""
            val candidate = "@$base$suffix$num"
            if (used.add(candidate)) return candidate
        }
        var n = rng.nextInt(9000) + 1000
        while (!used.add("@user_$n")) n = rng.nextInt(9000) + 1000
        return "@user_$n"
    }
}
