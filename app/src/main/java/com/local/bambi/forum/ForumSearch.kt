package com.local.bambi.forum

/**
 * 本地搜索的纯匹配逻辑：
 * 标题 > 正文/标签 > 作者/方向；不区分拉丁大小写；中文按子串匹配。
 * 不传照片、不发网络请求。默认排除 hidden/被屏蔽的帖。
 */
object ForumSearch {
    fun matches(
        post: ForumPostRecord,
        author: ForumCharacter?,
        directionName: String?,
        query: String,
    ): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return false
        val needles = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        val hay = buildString {
            append(post.title).append('\n')
            append(post.body).append('\n')
            append(post.tag ?: "").append('\n')
            append(author?.name ?: "").append('\n')
            append(author?.handle ?: "").append('\n')
            append(directionName ?: "").append('\n')
            append(post.directionId ?: "").append('\n')
            append(post.elementIds.joinToString(" "))
        }
        return needles.all { hay.contains(it, ignoreCase = true) }
    }

    /** 供搜索页/测试共用的过滤；不负责排序。 */
    fun filter(
        snapshot: ForumSnapshot,
        query: String,
        kind: ForumKind? = null,
        directionId: String? = null,
        authorId: String? = null,
        includeHidden: Boolean = false,
        directionNames: Map<String, String> = emptyMap(),
    ): List<ForumPostRecord> {
        val blocks = snapshot
        return snapshot.posts.filter { p ->
            if (!includeHidden && p.isHiddenBy(blocks)) return@filter false
            if (kind != null && p.kind != kind) return@filter false
            if (directionId != null && p.directionId != directionId) return@filter false
            if (authorId != null && p.authorId != authorId) return@filter false
            matches(p, snapshot.characters[p.authorId], p.directionId?.let { directionNames[it] }, query)
        }
    }
}
