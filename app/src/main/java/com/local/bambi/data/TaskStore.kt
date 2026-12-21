package com.local.bambi.data

import android.content.Context

/**
 * 任务相关的本地状态：玩法模式、首次使用的日子、点赞/评论。
 *
 * 「首次使用的日子」是为了解决之前那个问题：
 * 新装 App 的人一进任务页就看见十几天的历史记录，
 * 可他昨天还没用这个 App —— 那些"历史"是凭空生成的，不成立。
 * 现在只从第一次真正打开那天开始往前铺。
 */
class TaskStore(ctx: Context) {

    private val sp = ctx.getSharedPreferences("tasks", Context.MODE_PRIVATE)

    // ---------------- 玩法模式 ----------------

    var mode: PlayMode
        get() = runCatching { PlayMode.valueOf(sp.getString("mode", "ROOM")!!) }
            .getOrDefault(PlayMode.ROOM)
        set(v) = sp.edit().putString("mode", v.name).apply()

    // ---------------- 首次使用 ----------------

    /** 第一次打开任务页的日子。没有就现在写一个。 */
    fun firstUseDay(today: Long): Long {
        val v = sp.getLong("firstUse", 0L)
        if (v <= 0L) {
            sp.edit().putLong("firstUse", today).apply()
            return today
        }
        return v
    }

    /** 同上，但是毫秒。论坛的帖子是按时段排的，需要更细的粒度。 */
    fun firstUseMs(nowMs: Long): Long {
        val v = sp.getLong("firstUseMs", 0L)
        if (v <= 0L) {
            sp.edit().putLong("firstUseMs", nowMs).apply()
            return nowMs
        }
        return v
    }

    /** 今天有没有打开过任务页（用于"这条是今天新下的"之类） */
    fun markSeen(day: Long) {
        val set = sp.getStringSet("seen", emptySet()) ?: emptySet()
        if (day.toString() in set) return
        sp.edit().putStringSet("seen", set + day.toString()).apply()
    }

    // ---------------- 论坛互动 ----------------

    fun liked(postId: String): Boolean = sp.getBoolean("like:$postId", false)

    fun toggleLike(postId: String): Boolean {
        val v = !liked(postId)
        sp.edit().putBoolean("like:$postId", v).apply()
        return v
    }

    fun likedCount(): Int = sp.all.keys.count { it.startsWith("like:") && sp.getBoolean(it, false) }

    /** 用户自己发的评论。存成 "时间戳\u0002正文"，多条用 \u0001 分隔。 */
    data class MyComment(val atMs: Long, val text: String)

    fun myComments(postId: String): List<MyComment> =
        (sp.getString("cmt:$postId", "") ?: "")
            .split("\u0001")
            .filter { it.isNotBlank() }
            .mapNotNull { entry ->
                val i = entry.indexOf('\u0002')
                if (i <= 0) return@mapNotNull null
                val ts = entry.substring(0, i).toLongOrNull() ?: return@mapNotNull null
                MyComment(ts, entry.substring(i + 1))
            }

    fun addComment(postId: String, text: String, atMs: Long = System.currentTimeMillis()) {
        val cur = sp.getString("cmt:$postId", "") ?: ""
        val entry = "$atMs\u0002$text"
        val next = if (cur.isBlank()) entry else "$cur\u0001$entry"
        sp.edit().putString("cmt:$postId", next).apply()
    }

    fun commentCount(postId: String): Int = myComments(postId).size

    fun clearForum() {
        val e = sp.edit()
        for (k in sp.all.keys) {
            if (k.startsWith("like:") || k.startsWith("cmt:")) e.remove(k)
        }
        e.apply()
    }
}
