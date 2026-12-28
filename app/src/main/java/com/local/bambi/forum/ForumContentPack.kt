package com.local.bambi.forum

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地生成的方向包 + 片段库。
 *
 * JSON 放 assets/forum/forum_pack.json，不写进 UI 代码；API 档也用同一份方向包拼提示词。
 * 结构故意分三层：方向（metadata）、写法、片段（hook/detail/after/…）。
 * 本地档只做组合，不调用大模型。
 */
data class ForumDirection(
    val id: String,
    val name: String,
    val level: String,
    /** real = 现实里能发生；fantasy = 只能作为性幻想/梦境/角色扮演/写文设定出现 */
    val reality: String,
    val weight: Float,
    val intensity: Int,
    val postTypes: List<ForumKind>,
    val tags: List<String>,
    val elements: List<String>,
    val core: String,
    val howTo: List<String>,
    val avoid: List<String>,
    val titles: List<String>,
    val hooks: List<String>,
    val details: List<String>,
    val afters: List<String>,
    val questions: List<String>,
    val advices: List<String>,
    val tasks: List<String>,
    val replies: List<String>,
    /** 成套帖子（同一场景的标题+开头+细节+事后）；没有也可回退旧的片段拼接 */
    val threads: List<ForumThread> = emptyList(),
    /** 与 tasks 一一对应的 outdoor / 预计分钟数；缺省时退回旧逻辑 */
    val taskSpecs: List<ForumTaskMeta> = emptyList(),
)

data class ForumContentPack(
    val version: Int,
    val directions: List<ForumDirection>,
    val genericReplies: List<String>,
) {
    val byId: Map<String, ForumDirection> = directions.associateBy { it.id }
}

/**
 * 成套的一条帖子：标题、开头、若干细节、事后都来自同一个场景，
 * 本地生成从同一套里取，不会再出现“标题写电梯、正文写售货机”。
 */
data class ForumThread(
    val title: String,
    val hook: String,
    val details: List<String> = emptyList(),
    val after: String = "",
    /** normal / third（第三人称小作文，我→她）/ list（清单式）/ terse（极简一句话） */
    val style: String = "normal",
)

object ForumContentPackLoader {
    fun load(ctx: Context): ForumContentPack =
        parse(ctx.applicationContext.assets.open("forum/forum_pack.json").bufferedReader(Charsets.UTF_8).use { it.readText() })

    fun parse(text: String): ForumContentPack {
        val root = JSONObject(text)
        val arr = root.optJSONArray("directions") ?: JSONArray()
        val dirs = ArrayList<ForumDirection>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val kinds = ArrayList<ForumKind>()
            val pt = o.optJSONArray("postTypes") ?: JSONArray()
            for (j in 0 until pt.length()) {
                kinds.add(ForumKind.fromKey(pt.optString(j)))
            }
            if (kinds.isEmpty()) kinds.addAll(ForumKind.entries)
            dirs.add(
                ForumDirection(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    level = o.optString("level", "standard"),
                    reality = if (o.optString("reality", "real") == "fantasy") "fantasy" else "real",
                    weight = o.optDouble("weight", 1.0).toFloat().coerceAtLeast(0.01f),
                    intensity = o.optInt("intensity", 2),
                    postTypes = kinds.distinct(),
                    tags = strList(o, "tags"),
                    elements = strList(o, "elements"),
                    core = o.optString("core", ""),
                    howTo = strList(o, "howTo"),
                    avoid = strList(o, "avoid"),
                    titles = strList(o, "titles"),
                    hooks = strList(o, "hooks"),
                    details = strList(o, "details"),
                    afters = strList(o, "afters"),
                    questions = strList(o, "questions"),
                    advices = strList(o, "advices"),
                    tasks = strList(o, "tasks"),
                    replies = strList(o, "replies"),
                    threads = threadList(o),
                    taskSpecs = taskSpecList(o),
                )
            )
        }
        return ForumContentPack(
            version = root.optInt("version", 1),
            directions = dirs,
            genericReplies = strList(root, "genericReplies"),
        )
    }

    private fun strList(o: JSONObject, key: String): List<String> {
        val a = o.optJSONArray(key) ?: return emptyList()
        val out = ArrayList<String>(a.length())
        for (i in 0 until a.length()) {
            val s = a.optString(i).trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    private fun threadList(o: JSONObject): List<ForumThread> {
        val a = o.optJSONArray("threads") ?: return emptyList()
        val out = ArrayList<ForumThread>(a.length())
        for (i in 0 until a.length()) {
            val t = a.optJSONObject(i) ?: continue
            val title = t.optString("title").trim()
            val hook = t.optString("hook").trim()
            if (title.isBlank() || hook.isBlank()) continue
            val details = ArrayList<String>()
            val da = t.optJSONArray("details")
            if (da != null) {
                for (j in 0 until da.length()) {
                    val s = da.optString(j).trim()
                    if (s.isNotEmpty()) details.add(s)
                }
            }
            out.add(
                ForumThread(
                    title = title, hook = hook, details = details, after = t.optString("after").trim(),
                    style = t.optString("style").trim().ifBlank { "normal" },
                )
            )
        }
        return out
    }

    private fun taskSpecList(o: JSONObject): List<ForumTaskMeta> {
        val a = o.optJSONArray("taskSpecs") ?: return emptyList()
        val out = ArrayList<ForumTaskMeta>(a.length())
        for (i in 0 until a.length()) {
            val t = a.optJSONObject(i) ?: continue
            out.add(
                ForumTaskMeta(
                    outdoor = t.optBoolean("outdoor", false),
                    minutes = if (t.isNull("minutes")) null else t.optInt("minutes", 0).takeIf { it > 0 },
                    intensity = t.optInt("intensity", 0).takeIf { it in 1..5 },
                    proof = t.optString("proof").takeIf { it in listOf("photo", "video", "text", "none") },
                    placeType = t.optString("placeType").takeIf { it in listOf("point", "area", "none") },
                    radiusM = t.optInt("radiusM", 0).takeIf { it > 0 },
                )
            )
        }
        return out
    }
}
