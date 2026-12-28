package com.local.bambi.forum

/**
 * 新论坛（v2）的数据模型。
 *
 * 与旧 ForumPost/ForumStore 完全分开：旧版停用，数据迁移只做一次性导入可选。
 * 这里不依赖 Android，方便把纯逻辑（热度、偏好、时钟、搜索）放进 JVM 单测。
 */
enum class ForumKind(val key: String) {
    DISCUSSION("discussion"),
    EXPERIENCE("experience"),
    TASK_LOG("task_log"),
    BOUNTY("bounty");

    companion object {
        fun fromKey(key: String): ForumKind =
            entries.firstOrNull { it.key == key } ?: DISCUSSION
    }
}

data class ForumWorldRecord(
    val id: String,
    val createdAt: Long,
    val seededAt: Long?,
    val nextPostAt: Long,
    val lastAdvanceAt: Long,
)

data class ForumCharacter(
    val id: String,
    val name: String,
    val handle: String,
    val avatarSeed: Int,
    /** admin / regular / visitor */
    val slot: String,
    /** 口吻键，给本地/API 生成用 */
    val voice: String,
    val createdAt: Long,
) {
    val roleLabel: String? get() = if (slot == "admin") "管理员" else null
}

data class ForumTaskSpec(
    val instruction: String,
    /** none / home / outdoor / anywhere；本机地图匹配用，不在帖子正文强制展示 */
    val placeMode: String = "none",
    val minutes: Int? = null,
    val indoor: Boolean = true,
    val intensity: Int = 2,
    val requiresProof: Boolean = false,
    /** photo / video / text / none：任务完成后要交什么凭证 */
    val proofKind: String = "none",
    /** none / point（点位：到达后待在原地）/ area（范围：圈内可走动） */
    val placeType: String = "none",
    /** 到达判定半径（米）：点位默认 60，范围默认 200 */
    val radiusM: Int = 0,
    /** 本机地图匹配用的 POI 类别 id 列表（PoiCategory.id）；空 = 由地图层用默认户外候选类别兜底 */
    val poiCategories: List<String> = emptyList(),
)

/** 文本库里与 tasks 一一对应的地点/时长信息；没有时由方向默认推。 */
data class ForumTaskMeta(
    val outdoor: Boolean = false,
    val minutes: Int? = null,
    val intensity: Int? = null,
    val proof: String? = null,
    val placeType: String? = null,
    val radiusM: Int? = null,
)

/** 到达范围计时（持久化）：累计毫秒、本次进入范围的时刻、最后一次看到在范围内的时刻。 */
data class ForumTaskTimer(
    val accumMs: Long = 0L,
    val since: Long = 0L,
    val lastSeen: Long = 0L,
)

/** 任务过程/回顾数据：接取时间、完成时间、范围内累计时长与凭证。 */
data class TaskHistory(
    val acceptedAt: Long = 0L,
    val completedAt: Long = 0L,
    val abandonedAt: Long = 0L,
    val timerAccumMs: Long = 0L,
    val proofKind: String? = null,
    val proofPath: String? = null,
    val proofAt: Long = 0L,
)

/** 任务移动轨迹点：只在地图页前台、任务进行中时记录（不后台定位）。 */
data class TaskTrackPoint(val lat: Double, val lon: Double, val ts: Long)

data class ForumPostRecord(
    val id: String,
    val authorId: String,
    val kind: ForumKind,
    val directionId: String?,
    val elementIds: List<String>,
    val title: String,
    val body: String,
    /** 空格分隔的多个话题标签，例如 "#露出 #放置" */
    val tag: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val likeCount: Int,
    val replyCount: Int,
    val nextReplyAt: Long?,
    val lastReplyAt: Long?,
    val bountyTitle: String?,
    val task: ForumTaskSpec?,
    val liked: Boolean,
    val bookmarked: Boolean,
    val bountyAccepted: Boolean,
    /** 接取后由用户手动标记完成；已完成的任务不再显示在地图进行中列表 */
    val bountyCompleted: Boolean = false,
    /** 用户放弃任务（失败结局）：不再出现在地图进行中列表，但过程/地点/轨迹保留供回顾 */
    val bountyAbandoned: Boolean = false,
    /** 被隐藏、被屏蔽作者/方向后的展示过滤标记；不删除数据 */
    val hidden: Boolean,
)

data class ForumCommentRecord(
    val id: String,
    val postId: String,
    /** null = 本机用户 */
    val authorId: String?,
    val isSelf: Boolean,
    val text: String,
    val createdAt: Long,
    /** 这条回复针对的那条留言（用户留言）；null = 普通回帖 */
    val replyToCommentId: String? = null,
    /** pending / ready / failed */
    val state: String = "ready",
)

data class ForumBlockRecord(
    val kind: String,
    val targetId: String,
    val createdAt: Long,
) {
    companion object {
        const val KIND_POST = "post"
        const val KIND_CHARACTER = "character"
        const val KIND_DIRECTION = "direction"
    }
}

data class ForumSnapshot(
    val world: ForumWorldRecord?,
    val characters: Map<String, ForumCharacter>,
    /** 全部帖子（含 hidden；由 UI/搜索按 hidden 过滤） */
    val posts: List<ForumPostRecord>,
    /** 全部评论（按帖子分组；含 blocked 作者，由展示层过滤） */
    val commentsByPost: Map<String, List<ForumCommentRecord>>,
    val blocks: List<ForumBlockRecord>,
    val loadTime: Long,
)

data class ForumAdvanceResult(
    val newPosts: Int,
    val newReplies: Int,
    val skippedPosts: Int = 0,
    val skippedReplies: Int = 0,
)

/** 地图页用的"已接取论坛悬赏"视图，数据完全来自 SQLite 的悬赏帖与接取记录。 */
data class AcceptedForumTask(
    val postId: String,
    val title: String,
    val body: String,
    val bountyTitle: String?,
    val tags: List<String>,
    val directionId: String?,
    val directionName: String?,
    val task: ForumTaskSpec?,
    val createdAt: Long,
    val acceptedAt: Long,
)

fun ForumSnapshot.isBlocked(kind: String, targetId: String): Boolean =
    blocks.any { it.kind == kind && it.targetId == targetId }

fun ForumSnapshot.blockedPostIds(): Set<String> =
    blocks.filter { it.kind == ForumBlockRecord.KIND_POST }.map { it.targetId }.toSet()

fun ForumSnapshot.blockedCharacterIds(): Set<String> =
    blocks.filter { it.kind == ForumBlockRecord.KIND_CHARACTER }.map { it.targetId }.toSet()

fun ForumSnapshot.blockedDirectionIds(): Set<String> =
    blocks.filter { it.kind == ForumBlockRecord.KIND_DIRECTION }.map { it.targetId }.toSet()

/** 发帖是否应被屏蔽（帖子本身、作者、主方向/次元素方向）。 */
fun ForumPostRecord.isHiddenBy(blocks: ForumSnapshot): Boolean {
    if (hidden) return true
    if (blocks.isBlocked(ForumBlockRecord.KIND_POST, id)) return true
    if (blocks.isBlocked(ForumBlockRecord.KIND_CHARACTER, authorId)) return true
    if (directionId != null && blocks.isBlocked(ForumBlockRecord.KIND_DIRECTION, directionId)) return true
    return elementIds.any { blocks.isBlocked(ForumBlockRecord.KIND_DIRECTION, it) }
}
