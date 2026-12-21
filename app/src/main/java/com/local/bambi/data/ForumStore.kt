package com.local.bambi.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Random

/** 一条评论。[mine] 为 true 表示是本机用户自己发的。 */
data class ForumComment(
    val who: String,
    val text: String,
    val atMs: Long,
    val mine: Boolean = false,
)

data class ForumPost(
    val id: String,
    val poster: String,
    val title: String,
    val body: String,
    val tag: String,
    val likes: Int,
    val replies: List<ForumComment>,
    val atMs: Long,
) {
    /** 热度分。热门排序用：赞 + 评论加权。 */
    val heat: Int get() = likes + replies.size * 12
}

/**
 * 论坛数据。**真持久化 + 真随机生成**。
 *
 * 上一版把帖子做成"时间槽的纯函数"，好处是 id 稳定，坏处很致命：
 *   * 语料只有十几套，循环用 → 刷新一次就看见熟脸，用户一眼看出是固定内容
 *   * 只显示最近 N 个槽，时间一过老帖就没了 → 重启之后"之前的帖子不见了"
 *
 * 现在改成：生成的时候随机挑片段组合，结果**写进本地**。
 * 所以：
 *   * 每次生成的内容都不一样（真随机，不是查表）
 *   * 重启之后帖子还在（存 SharedPreferences）
 *   * 点赞、评论直接改在那条帖子上，一起存
 *
 * 关闭 App 期间的时间也会补：如果三天没打开，回来会看到论坛
 * "这三天一直在活动"，而不是从当前时刻重新开始。
 */
object ForumStore {

    private const val KEY = "forum/posts"
    /** 最多留这么多条，避免 SharedPreferences 无限膨胀 */
    private const val MAX_KEEP = 240
    /** 补历史时一次最多生成多少条，防止关了半年回来卡半天 */
    private const val MAX_CATCHUP = 60

    private const val GAP_MIN_MS = 3 * 60_000L
    private const val GAP_SPAN_MS = 42 * 60_000L

    /** 首次打开时往前铺多久 */
    private const val SEED_WINDOW_MS = 5 * 60 * 60_000L

    /** 进程内缓存。SharedPreferences 读一次解析 JSON 不便宜，别每帧都读。 */
    private var cache: MutableList<ForumPost>? = null

    private fun rnd() = Random(System.nanoTime() xor System.currentTimeMillis())

    private fun gap(r: Random): Long = GAP_MIN_MS + r.nextInt(GAP_SPAN_MS.toInt())

    // ---------------- 读写 ----------------

    private fun load(ctx: Context): MutableList<ForumPost> {
        cache?.let { return it }
        val raw = ctx.getSharedPreferences("bambi", Context.MODE_PRIVATE)
            .getString(KEY, null)
        val list = ArrayList<ForumPost>()
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val cs = ArrayList<ForumComment>()
                    val cArr = o.optJSONArray("c") ?: JSONArray()
                    for (j in 0 until cArr.length()) {
                        val c = cArr.getJSONObject(j)
                        cs.add(
                            ForumComment(
                                who = c.optString("w"),
                                text = c.optString("x"),
                                atMs = c.optLong("at"),
                                mine = c.optBoolean("m", false),
                            )
                        )
                    }
                    list.add(
                        ForumPost(
                            id = o.optString("i"),
                            poster = o.optString("p"),
                            title = o.optString("t"),
                            body = o.optString("b"),
                            tag = o.optString("g"),
                            likes = o.optInt("l"),
                            replies = cs,
                            atMs = o.optLong("at"),
                        )
                    )
                }
            }
        }
        cache = list
        return list
    }

    private fun save(ctx: Context, list: List<ForumPost>) {
        val arr = JSONArray()
        list.takeLast(MAX_KEEP).forEach { p ->
            val cArr = JSONArray()
            p.replies.forEach { c ->
                cArr.put(
                    JSONObject()
                        .put("w", c.who)
                        .put("x", c.text)
                        .put("at", c.atMs)
                        .put("m", c.mine)
                )
            }
            arr.put(
                JSONObject()
                    .put("i", p.id)
                    .put("p", p.poster)
                    .put("t", p.title)
                    .put("b", p.body)
                    .put("g", p.tag)
                    .put("l", p.likes)
                    .put("c", cArr)
                    .put("at", p.atMs)
            )
        }
        val trimmed = list.takeLast(MAX_KEEP)
        cache = trimmed.toMutableList()
        ctx.getSharedPreferences("bambi", Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    /** 全部帖子（按时间倒序，最新在前） */
    fun posts(ctx: Context): List<ForumPost> =
        load(ctx).sortedByDescending { it.atMs }

    // ---------------- 生成 ----------------

    private fun gen(r: Random, atMs: Long): ForumPost {
        val th = ForumLib.THEMES[r.nextInt(ForumLib.THEMES.size)]
        // 三段各随机取一条拼起来 —— 组合数是乘出来的，不是语料条数
        val body = buildString {
            append(th.openings[r.nextInt(th.openings.size)])
            append("\n\n")
            append(th.middles[r.nextInt(th.middles.size)])
            append("\n\n")
            append(th.endings[r.nextInt(th.endings.size)])
        }

        // 热度长尾：大部分帖子没人理，少数才有人气
        val u = r.nextDouble()
        val hot = u * u * u * u
        val likes = if (hot < 0.004) r.nextInt(3) else (hot * 380).toInt() + r.nextInt(3)

        // 评论条数也按长尾来，大半是 0
        val roll = r.nextDouble()
        val n = when {
            roll < 0.54 -> 0
            roll < 0.82 -> 1
            roll < 0.93 -> 2
            hot > 0.15 -> 3 + (hot * 10).toInt()
            else -> 3
        }

        val cs = ArrayList<ForumComment>(n)
        var t = atMs
        repeat(n) {
            t += 40_000L + r.nextInt(9 * 60_000)
            cs.add(
                ForumComment(
                    who = ForumLib.POSTERS[r.nextInt(ForumLib.POSTERS.size)],
                    text = ForumLib.reply(r),
                    atMs = t,
                )
            )
        }

        return ForumPost(
            id = "f" + atMs + "_" + r.nextInt(100000),
            poster = ForumLib.POSTERS[r.nextInt(ForumLib.POSTERS.size)],
            title = th.title,
            body = body,
            tag = th.tag,
            likes = likes,
            replies = cs,
            atMs = atMs,
        )
    }

    /**
     * 把论坛推进到 [nowMs]。
     *
     * 落下的间隔都补上 —— 隔了三天再打开，会看到这三天论坛一直在活动，
     * 而不是从当前时刻凭空开始。
     *
     * @return 新生成了几条（0 表示这次刷新没有新内容）
     */
    fun sync(ctx: Context, nowMs: Long): Int {
        val list = load(ctx)
        val r = rnd()

        if (list.isEmpty()) {
            // 首次：往前铺一批，让论坛看起来本来就有内容
            var cursor = nowMs - SEED_WINDOW_MS
            var made = 0
            while (cursor < nowMs - 60_000L && made < MAX_CATCHUP) {
                cursor += gap(r)
                if (cursor >= nowMs - 60_000L) break
                list.add(gen(r, cursor))
                made++
            }
            if (list.isEmpty()) list.add(gen(r, nowMs - 60_000L))
            save(ctx, list)
            return made
        }

        // 已有内容：从最后一条往后补
        var cursor = list.maxOf { it.atMs }
        var made = 0
        while (made < MAX_CATCHUP) {
            val t = cursor + gap(r)
            if (t > nowMs) break
            list.add(gen(r, t))
            cursor = t
            made++
        }
        if (made > 0) save(ctx, list.sortedBy { it.atMs })
        return made
    }

    // ---------------- 互动 ----------------

    fun toggleLike(ctx: Context, id: String) {
        val list = load(ctx)
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return
        val p = list[i]
        // 用一个负数位标记"我点过了"，重新进也还在
        list[i] = if (liked(ctx, id)) p.copy(likes = p.likes - 1) else p.copy(likes = p.likes + 1)
        save(ctx, list)
        setLiked(ctx, id, !liked(ctx, id))
    }

    private fun likedSet(ctx: Context): MutableSet<String> {
        val raw = ctx.getSharedPreferences("bambi", Context.MODE_PRIVATE)
            .getString("forum/liked", "") ?: ""
        return raw.split(',').filter { it.isNotBlank() }.toMutableSet()
    }

    fun liked(ctx: Context, id: String): Boolean = likedSet(ctx).contains(id)

    private fun setLiked(ctx: Context, id: String, on: Boolean) {
        val s = likedSet(ctx)
        if (on) s.add(id) else s.remove(id)
        ctx.getSharedPreferences("bambi", Context.MODE_PRIVATE)
            .edit().putString("forum/liked", s.joinToString(",")).apply()
    }

    fun addComment(ctx: Context, id: String, text: String, atMs: Long = System.currentTimeMillis()) {
        val list = load(ctx)
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return
        val p = list[i]
        list[i] = p.copy(
            replies = p.replies + ForumComment("我", text, atMs, mine = true)
        )
        save(ctx, list)
    }

    /** 清空本地论坛，下次会重新铺一批 */
    fun clear(ctx: Context) {
        cache = null
        ctx.getSharedPreferences("bambi", Context.MODE_PRIVATE)
            .edit().remove(KEY).remove("forum/liked").apply()
    }
}
