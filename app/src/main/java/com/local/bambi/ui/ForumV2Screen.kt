package com.local.bambi.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.R
import com.local.bambi.data.TaskStore
import com.local.bambi.forum.ForumAdvanceResult
import com.local.bambi.forum.ForumBlockRecord
import com.local.bambi.forum.ForumContentPackLoader
import com.local.bambi.forum.ForumHotness
import com.local.bambi.forum.ForumKind
import com.local.bambi.map.TaskTargetStore
import com.local.bambi.forum.TaskTrackPoint
import com.local.bambi.map.GeoPoint
import com.local.bambi.map.SpatialMath
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.window.Dialog
import kotlin.math.roundToInt
import com.local.bambi.forum.ForumPostRecord
import com.local.bambi.forum.ForumRepository
import com.local.bambi.forum.ForumSnapshot
import com.local.bambi.net.ApiPrefs
import com.local.bambi.net.ApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/*
 * 论坛 v2 的 Android UI 原型。
 *
 * 这版只落实已确认的视觉与交互语言：X 式单列时间线、自然的四类帖子、
 * 轻量悬赏附件、底部留言条、收藏和悬赏接取。帖子、角色和回复当前是
 * 设计样张数据（仅用于验收 UI）；真正的本地/API 世界生成与持久化后续接入。
 * 静态文案走 string 资源；样张内容是可丢弃的示例数据，不是产品固定角色。
 */

private enum class V2Kind(val labelRes: Int) {
    DISCUSSION(R.string.fv2_type_discussion),
    EXPERIENCE(R.string.fv2_type_experience),
    TASK_LOG(R.string.fv2_type_record),
    BOUNTY(R.string.fv2_type_bounty),
}

private data class V2Comment(
    val id: String,
    val author: String,
    val handle: String,
    val time: String,
    val text: String,
    val seed: Int,
    val role: String? = null,
    val mine: Boolean = false,
    val replyToLine: String? = null,
    /** 角色 id（自己的留言为 null），回复某条留言时用它做"指定回复人" */
    val authorId: String? = null,
)

private data class V2Post(
    val id: String,
    val kind: V2Kind,
    val author: String,
    val handle: String,
    val time: String,
    val role: String? = null,
    val title: String,
    val body: String,
    val tag: String? = null,
    val tags: List<String> = emptyList(),
    val likes: Int,
    val liked: Boolean,
    val bookmarked: Boolean,
    val seed: Int,
    val detailTime: String,
    val bountyTitle: String? = null,
    val bountyAccepted: Boolean = false,
    val bountyCompleted: Boolean = false,
    val bountyAbandoned: Boolean = false,
    val proofKind: String = "none",
    val comments: List<V2Comment> = emptyList(),
    val authorId: String = "",
    val directionId: String? = null,
    val directionName: String? = null,
    val createdAt: Long = 0L,
    val hidden: Boolean = false,
)

private enum class ForumV2Page { HOME, DETAIL, BOUNTY, BOOKMARKS, SEARCH, PREFS, MANAGE }

/** 论坛页面层级：首页 0，搜索/收藏 1，帖子详情与设置子页 2。用于滑动方向。 */
private fun forumPageDepth(p: ForumV2Page): Int = when (p) {
    ForumV2Page.HOME -> 0
    ForumV2Page.SEARCH, ForumV2Page.BOOKMARKS -> 1
    ForumV2Page.DETAIL, ForumV2Page.BOUNTY, ForumV2Page.PREFS, ForumV2Page.MANAGE -> 2
}

private enum class TaskFilter { ALL, BOUNTY, LOG, ACCEPTED, SETTLED }

private fun sampleForumPosts(): List<V2Post> = listOf(
    V2Post(
        id = "p1",
        kind = V2Kind.DISCUSSION,
        author = "林舟",
        handle = "@lin_zhou_04",
        time = "14m",
        role = "管理员",
        title = "第一次逛这里，先别急着把目标排得太满",
        body = "挑一件今天做起来不太费劲的小事开始就好，做完回来留两句感受。有不确定怎么开始的直接在这里问。",
        tag = "#入门提问",
        likes = 12,
        liked = true,
        bookmarked = false,
        seed = 0,
        detailTime = "21:26 · 今天",
        comments = listOf(
            V2Comment("c11", "闻笛", "@wendi.m", "9m", "我也刚从半小时压到更短，反而更容易开始。今晚试着读两页。", 2),
            V2Comment("c12", "你", "@local_you", "6m", "先把手机放到另一张桌子上了，感觉清净不少。", 9, mine = true),
            V2Comment("c13", "林舟", "@lin_zhou_04", "3m", "顺手放下手机这步挺管用的，回来想到什么就随手记一句。", 0, role = "管理员"),
        ),
    ),
    V2Post(
        id = "p2",
        kind = V2Kind.BOUNTY,
        author = "栖木",
        handle = "@qimu_91",
        time = "42m",
        title = "今晚腾出半小时，好好读完搁置的那几页",
        body = "最近晚上总在刷碎片内容，干脆发个悬赏督促一下自己也邀请大家一起。不用打卡截图，读完回来写两句就好。",
        likes = 9,
        liked = false,
        bookmarked = true,
        seed = 1,
        detailTime = "21:18 · 今天",
        bountyTitle = "晚间安静阅读半小时，回来写两句感受",
        comments = listOf(
            V2Comment("c21", "迟灯", "@chideng", "24m", "这个很适合睡前收尾，我先把书签夹好。", 3),
            V2Comment("c22", "闻笛", "@wendi.m", "11m", "读完了半篇短篇，心里比刷手机踏实多了。", 2),
        ),
    ),
    V2Post(
        id = "p3",
        kind = V2Kind.EXPERIENCE,
        author = "闻笛",
        handle = "@wendi.m",
        time = "2h",
        title = "状态散的时候，怎么避免越拖越烦",
        body = "后来发现把「开始」压小到三分钟反而更容易接住自己。只要先坐到椅子上，后面往往顺一点。",
        tag = "#节奏复盘",
        likes = 21,
        liked = false,
        bookmarked = false,
        seed = 2,
        detailTime = "19:40 · 今天",
        comments = listOf(
            V2Comment("c31", "枕书", "@zhenshu_7", "1h", "三分钟起步真的有用，先把门槛降下来就不那么抗拒了。", 5),
        ),
    ),
    V2Post(
        id = "p4",
        kind = V2Kind.TASK_LOG,
        author = "迟灯",
        handle = "@chideng",
        time = "5h",
        title = "记一下昨晚那次出门绕了一圈",
        body = "本来觉得天有点凉不太想动，真走下楼吹了两分钟风反而清醒不少。回来顺手把明天要带的东西收好了。",
        likes = 6,
        liked = false,
        bookmarked = false,
        seed = 3,
        detailTime = "16:32 · 今天",
        comments = listOf(
            V2Comment("c41", "阿栖", "@qimu_91", "4h", "读完这段我也想下楼透口气了。", 6),
        ),
    ),
)

private fun v2Kind(kind: ForumKind): V2Kind = when (kind) {
    ForumKind.DISCUSSION -> V2Kind.DISCUSSION
    ForumKind.EXPERIENCE -> V2Kind.EXPERIENCE
    ForumKind.TASK_LOG -> V2Kind.TASK_LOG
    ForumKind.BOUNTY -> V2Kind.BOUNTY
}

private fun relativeShort(now: Long, at: Long, justNow: String): String {
    if (at <= 0L) return justNow
    val diff = (now - at).coerceAtLeast(0L)
    return when {
        diff < 60_000L -> justNow
        diff < 3_600_000L -> "${diff / 60_000L}m"
        diff < 86_400_000L -> "${diff / 3_600_000L}h"
        else -> "${diff / 86_400_000L}d"
    }
}

private fun formatDetailTime(now: Long, at: Long): String {
    val hm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
    val n = Calendar.getInstance().apply { timeInMillis = now }
    val a = Calendar.getInstance().apply { timeInMillis = at }
    val day = when {
        n.get(Calendar.YEAR) == a.get(Calendar.YEAR) && n.get(Calendar.DAY_OF_YEAR) == a.get(Calendar.DAY_OF_YEAR) -> "今天"
        n.get(Calendar.YEAR) == a.get(Calendar.YEAR) && n.get(Calendar.DAY_OF_YEAR) - a.get(Calendar.DAY_OF_YEAR) == 1 -> "昨天"
        n.get(Calendar.YEAR) == a.get(Calendar.YEAR) -> "${a.get(Calendar.MONTH) + 1}月${a.get(Calendar.DAY_OF_MONTH)}日"
        else -> SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(at))
    }
    return "$hm · $day"
}

private fun mapSnapshot(
    snapshot: ForumSnapshot,
    now: Long,
    youText: String,
    justNow: String,
    directionNames: Map<String, String>,
): List<V2Post> {
    val nowAt = if (now > 0L) now else System.currentTimeMillis()
    return snapshot.posts.map { p ->
        val author = snapshot.characters[p.authorId]
        val rawComments = snapshot.commentsByPost[p.id] ?: emptyList()
        val rawById = rawComments.associateBy { it.id }
        val comments = rawComments.mapNotNull { c ->
            val replyLine = c.replyToCommentId?.let { rawById[it] }?.let { ref ->
                val who = if (ref.isSelf) "你" else snapshot.characters[ref.authorId]?.name ?: "成员"
                "回复 $who：${ref.text.replace('\n', ' ').take(36)}"
            }
            if (c.isSelf) {
                V2Comment(
                    id = c.id, author = youText, handle = "@local_you",
                    time = relativeShort(nowAt, c.createdAt, justNow), text = c.text, seed = 9, mine = true,
                    replyToLine = replyLine,
                )
            } else {
                val ch = c.authorId?.let { snapshot.characters[it] } ?: return@mapNotNull null
                V2Comment(
                    id = c.id, author = ch.name, handle = ch.handle,
                    time = relativeShort(nowAt, c.createdAt, justNow), text = c.text,
                    seed = ch.avatarSeed, role = ch.roleLabel, mine = false, replyToLine = replyLine,
                    authorId = ch.id,
                )
            }
        }
        val tagList = p.tag?.split(Regex("\\s+"))?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        V2Post(
            id = p.id,
            kind = v2Kind(p.kind),
            author = author?.name ?: "论坛成员",
            handle = author?.handle ?: "@member",
            time = relativeShort(nowAt, p.createdAt, justNow),
            role = author?.roleLabel,
            title = p.title,
            body = p.body,
            tag = tagList.joinToString(" ").takeIf { it.isNotBlank() },
            tags = tagList,
            likes = p.likeCount,
            liked = p.liked,
            bookmarked = p.bookmarked,
            seed = author?.avatarSeed ?: 0,
            detailTime = formatDetailTime(nowAt, p.createdAt),
            bountyTitle = p.bountyTitle,
            bountyAccepted = p.bountyAccepted,
            bountyCompleted = p.bountyCompleted,
            bountyAbandoned = p.bountyAbandoned,
            proofKind = p.task?.proofKind ?: "none",
            comments = comments,
            authorId = p.authorId,
            directionId = p.directionId,
            directionName = p.directionId?.let { directionNames[it] },
            createdAt = p.createdAt,
            hidden = p.hidden,
        )
    }
}

private fun v2Matches(post: V2Post, query: String): Boolean {
    val tokens = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (tokens.isEmpty()) return false
    val hay = buildString {
        append(post.title).append('\n')
        append(post.body).append('\n')
        append(post.tag ?: "").append('\n')
        append(post.author).append('\n')
        append(post.handle).append('\n')
        append(post.directionName ?: "").append('\n')
        append(post.directionId ?: "").append('\n')
    }
    return tokens.all { hay.contains(it, ignoreCase = true) }
}

@Composable
fun ForumV2Screen(
    onSubpageChange: (Boolean) -> Unit = {},
    /** 首次进入时停在哪个首页页签：0 动态 / 1 任务。用来在切走再切回论坛时保留上次停留。 */
    initialHomeTab: Int = 0,
    onHomeTabChange: (Int) -> Unit = {},
    /** 主级 Tab 左右滑：+1 下一个主页面，-1 上一个主页面（首页的动态/任务已经到头时）。 */
    onSwitchTab: (Int) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val youText = stringResource(R.string.fv2_you)
    val justNow = stringResource(R.string.fv2_just_now)
    var posts by remember { mutableStateOf<List<V2Post>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(ForumV2Page.HOME) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var menuPostId by remember { mutableStateOf<String?>(null) }
    var deletePostId by remember { mutableStateOf<String?>(null) }
    var homeTab by rememberSaveable { mutableIntStateOf(initialHomeTab) }
    var sortHot by remember { mutableStateOf(false) }
    var taskFilter by remember { mutableStateOf(TaskFilter.ALL) }
    val homeListState = rememberLazyListState()
    val taskListState = rememberLazyListState()
    val bookmarksListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    // 切换 最新/热门、动态/任务、任务筛选 时把首页滚回顶部。
    // 注意：列表按 key 锚定第一个可见帖子，排序一变原来置顶的帖子会跑到最下面，
    // 列表就会跟着它滚到底；所以切换后必须主动回到 index 0。
    // 用 token + 已消费标记，保证从详情返回时不会重新触发（保留滚动位置）。
    var homeScrollToken by remember { mutableIntStateOf(0) }
    var appliedHomeScrollToken by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var searchKind by remember { mutableStateOf<V2Kind?>(null) }
    var detailOrigin by remember { mutableStateOf(ForumV2Page.HOME) }
    val snackbarHostState = remember { SnackbarHostState() }
    val isSubpage = page != ForumV2Page.HOME

    fun applySnapshot(snapshot: ForumSnapshot, now: Long) {
        val names = runCatching {
            ForumContentPackLoader.load(ctx).directions.associate { it.id to it.name }
        }.getOrDefault(emptyMap())
        posts = mapSnapshot(snapshot, now, youText, justNow, names)
        loading = false
    }

    var loadGeneration by remember { mutableIntStateOf(0) }
    fun loadLater(advance: Boolean, announce: Boolean = false) {
        if (announce && refreshing) return
        val generation = ++loadGeneration
        scope.launch {
            if (announce) refreshing = true
            try {
                val loaded = withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val result = if (advance) ForumRepository.advanceWorldTo(ctx, now) else ForumAdvanceResult(0, 0)
                    Triple(result, ForumRepository.snapshot(ctx), now)
                }
                // 并发加载时，旧请求的快照可能后到；只接受最新一次请求的结果，避免把新状态覆盖回旧内容。
                if (generation != loadGeneration) return@launch
                applySnapshot(loaded.second, loaded.third)
                if (announce) {
                    val msg = if (loaded.first.newPosts > 0 || loaded.first.newReplies > 0) {
                        ctx.getString(R.string.fv2_refresh_new, loaded.first.newPosts, loaded.first.newReplies)
                    } else ctx.getString(R.string.fv2_refresh_none)
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                // 首次加载失败也要退出“加载中”，否则页面永远卡在转圈、整页横滑还被禁用。
                if (generation == loadGeneration) loading = false
                if (announce && generation == loadGeneration) {
                    Toast.makeText(ctx, R.string.fv2_refresh_failed, Toast.LENGTH_SHORT).show()
                }
            } finally {
                if (announce) refreshing = false
            }
        }
    }

    fun closeDetail() {
        if (page == ForumV2Page.DETAIL || page == ForumV2Page.BOUNTY) {
            page = detailOrigin
        }
    }

    fun switchHomeTab(target: Int) {
        if (homeTab != target) {
            homeTab = target
            onHomeTabChange(target)
            homeScrollToken++
        }
    }

    /** 论坛内部的“返回上一级”和系统返回键共用同一套层级规则。 */
    fun goBackInForum() {
        if (page == ForumV2Page.PREFS || page == ForumV2Page.MANAGE) {
            page = ForumV2Page.SEARCH
        } else if (page == ForumV2Page.DETAIL || page == ForumV2Page.BOUNTY) {
            page = detailOrigin
        } else {
            page = ForumV2Page.HOME
        }
    }

    fun showUndo(message: String, kind: String, targetId: String) {
        scope.launch {
            val r = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = ctx.getString(R.string.fv2_undo),
                withDismissAction = true,
            )
            if (r == SnackbarResult.ActionPerformed) {
                withContext(Dispatchers.IO) { ForumRepository.removeBlock(ctx, kind, targetId) }
                loadLater(false)
            }
        }
    }

    fun hidePostAction(id: String) {
        scope.launch {
            withContext(Dispatchers.IO) { ForumRepository.addBlock(ctx, ForumBlockRecord.KIND_POST, id) }
            if (selectedId == id) closeDetail()
            loadLater(false)
            showUndo(ctx.getString(R.string.fv2_hidden_done), ForumBlockRecord.KIND_POST, id)
        }
    }

    fun blockAuthorAction(authorId: String) {
        val sel = selectedId?.let { sid -> posts.firstOrNull { it.id == sid } }
        scope.launch {
            withContext(Dispatchers.IO) { ForumRepository.addBlock(ctx, ForumBlockRecord.KIND_CHARACTER, authorId) }
            if (page == ForumV2Page.DETAIL || page == ForumV2Page.BOUNTY) {
                if (sel == null || sel.authorId == authorId || sel.hidden) closeDetail()
            }
            loadLater(false)
            showUndo(ctx.getString(R.string.fv2_blocked_author_done), ForumBlockRecord.KIND_CHARACTER, authorId)
        }
    }

    fun blockDirectionAction(directionId: String) {
        val sel = selectedId?.let { sid -> posts.firstOrNull { it.id == sid } }
        scope.launch {
            withContext(Dispatchers.IO) { ForumRepository.addBlock(ctx, ForumBlockRecord.KIND_DIRECTION, directionId) }
            if (page == ForumV2Page.DETAIL || page == ForumV2Page.BOUNTY) {
                if (sel == null || sel.directionId == directionId) closeDetail()
            }
            loadLater(false)
            showUndo(ctx.getString(R.string.fv2_blocked_direction_done), ForumBlockRecord.KIND_DIRECTION, directionId)
        }
    }

    fun deletePostNow(id: String) {
        if (selectedId == id) closeDetail()
        scope.launch {
            withContext(Dispatchers.IO) { ForumRepository.deletePost(ctx, id) }
            loadLater(false)
        }
    }

    val toggleLike: (String) -> Unit = { id ->
        scope.launch {
            withContext(Dispatchers.IO) { ForumRepository.toggleLike(ctx, id) }
            loadLater(false)
        }
    }
    val toggleBookmark: (String) -> Unit = { id ->
        scope.launch {
            withContext(Dispatchers.IO) { ForumRepository.toggleBookmark(ctx, id) }
            loadLater(false)
        }
    }
    val acceptBounty: (String) -> Unit = { id ->
        scope.launch {
            withContext(Dispatchers.IO) { ForumRepository.acceptBounty(ctx, id) }
            loadLater(false)
        }
    }
    val completeBounty: (String) -> Unit = { id ->
        scope.launch {
            val ok = withContext(Dispatchers.IO) { ForumRepository.completeBounty(ctx, id) }
            if (ok) Toast.makeText(ctx, R.string.fv2_complete_done, Toast.LENGTH_SHORT).show()
            loadLater(false)
        }
    }
    val abandonBounty: (String) -> Unit = { id ->
        scope.launch {
            val ok = withContext(Dispatchers.IO) { ForumRepository.abandonBounty(ctx, id) }
            if (ok) Toast.makeText(ctx, R.string.fv2_abandon_done, Toast.LENGTH_SHORT).show()
            loadLater(false)
        }
    }
    val addComment: (String, String, String?, String?) -> Unit = { id, text, targetId, replyToCommentId ->
        scope.launch {
            withContext(Dispatchers.IO) {
                ForumRepository.addUserComment(
                    ctx, id, text, targetAuthorId = targetId, replyToCommentId = replyToCommentId,
                )
            }
            loadLater(false)
        }
    }
    val deleteComment: (String, String) -> Unit = { _, commentId ->
        scope.launch {
            withContext(Dispatchers.IO) { ForumRepository.deleteComment(ctx, commentId) }
            loadLater(false)
        }
    }
    val openPost: (V2Post) -> Unit = { post ->
        detailOrigin = if (page == ForumV2Page.SEARCH || page == ForumV2Page.BOOKMARKS) page else ForumV2Page.HOME
        selectedId = post.id
        page = if (post.kind == V2Kind.BOUNTY) ForumV2Page.BOUNTY else ForumV2Page.DETAIL
    }
    val openBounty: (V2Post) -> Unit = { post ->
        detailOrigin = if (page == ForumV2Page.SEARCH || page == ForumV2Page.BOOKMARKS) page else ForumV2Page.HOME
        selectedId = post.id
        page = ForumV2Page.BOUNTY
    }

    BackHandler(enabled = isSubpage) { goBackInForum() }
    BackHandler(enabled = page == ForumV2Page.HOME && homeTab == 1) {
        switchHomeTab(0)
    }
    LaunchedEffect(isSubpage) { onSubpageChange(isSubpage) }
    DisposableEffect(Unit) {
        onDispose { onSubpageChange(false) }
    }
    LaunchedEffect(Unit) { loadLater(advance = true) }
    LaunchedEffect(homeScrollToken) {
        if (homeScrollToken != appliedHomeScrollToken) {
            appliedHomeScrollToken = homeScrollToken
            homeListState.scrollToItem(0, 0)
            taskListState.scrollToItem(0, 0)
        }
    }

    val selectedPost = selectedId?.let { id -> posts.firstOrNull { it.id == id && !it.hidden } }
    val menuPost = menuPostId?.let { id -> posts.firstOrNull { it.id == id } }
    // 输入法弹出时（评论框/搜索框正在输入）不要让整页横滑接管：横滑会退回页面并把评论草稿丢掉。
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    Box(
        Modifier.fillMaxSize().background(cs.background)
            .horizontalPageSwipe(enabled = !loading && !imeVisible) { dir ->
                when {
                    page != ForumV2Page.HOME -> {
                        // 二级页右滑返回；左滑不出页（不误回主级 Tab）。
                        if (dir < 0) goBackInForum()
                    }
                    dir > 0 && homeTab == 0 -> switchHomeTab(1)
                    dir < 0 && homeTab == 1 -> switchHomeTab(0)
                    else -> onSwitchTab(dir)
                }
            }
    ) {
        if (loading && posts.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.fv2_loading), color = cs.onSurfaceVariant)
            }
        } else {
            AnimatedContent(
                targetState = page,
                transitionSpec = {
                    val fromDepth = forumPageDepth(initialState)
                    val toDepth = forumPageDepth(targetState)
                    if (fromDepth == toDepth) {
                        fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                    } else {
                        // 进详情/设置子页：新页从右滑入；返回：新页从左滑入。
                        val dir = if (toDepth > fromDepth) 1 else -1
                        (slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { full ->
                            full * dir / 5
                        } + fadeIn(tween(200))) togetherWith
                            (slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { full ->
                                -full * dir / 5
                            } + fadeOut(tween(160)))
                    }
                },
                label = "forumPages",
                modifier = Modifier.fillMaxSize(),
            ) { currentPage ->
            when {
                currentPage == ForumV2Page.HOME -> ForumHomeV2(
                    posts = posts,
                    homeTab = homeTab,
                    sortHot = sortHot,
                    taskFilter = taskFilter,
                    listState = homeListState,
                    taskListState = taskListState,
                    refreshing = refreshing,
                    onRefresh = { loadLater(advance = true, announce = true) },
                    onTab = { switchHomeTab(it) },
                    onSortHot = {
                        if (sortHot != it) {
                            sortHot = it
                            homeScrollToken++
                        }
                    },
                    onTaskFilter = {
                        if (taskFilter != it) {
                            taskFilter = it
                            homeScrollToken++
                        }
                    },
                    onLike = toggleLike,
                    onBookmark = toggleBookmark,
                    onOpenPost = openPost,
                    onOpenBounty = openBounty,
                    onOpenBookmarks = { page = ForumV2Page.BOOKMARKS },
                    onOpenSearch = { page = ForumV2Page.SEARCH },
                    onMore = { id -> menuPostId = id },
                )
                currentPage == ForumV2Page.SEARCH -> ForumSearchV2(
                    posts = posts.filter { !it.hidden },
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    kind = searchKind,
                    onKindChange = { searchKind = it },
                    listState = searchListState,
                    onBack = { page = ForumV2Page.HOME },
                    onOpenPost = openPost,
                    onOpenBounty = openBounty,
                    onLike = toggleLike,
                    onBookmark = toggleBookmark,
                    onMore = { id -> menuPostId = id },
                    onOpenPrefs = { page = ForumV2Page.PREFS },
                    onOpenManage = { page = ForumV2Page.MANAGE },
                )
                currentPage == ForumV2Page.PREFS -> ForumPrefsV2(onBack = { page = ForumV2Page.SEARCH })
                currentPage == ForumV2Page.MANAGE -> ForumManageV2(
                    posts = posts,
                    onBack = { page = ForumV2Page.SEARCH },
                    onDeleteSelected = { ids ->
                        scope.launch {
                            withContext(Dispatchers.IO) { ForumRepository.deletePosts(ctx, ids) }
                            page = ForumV2Page.SEARCH
                            loadLater(false)
                        }
                    },
                )
                currentPage == ForumV2Page.BOOKMARKS -> ForumBookmarksV2(
                    posts = posts,
                    listState = bookmarksListState,
                    onBack = { page = ForumV2Page.HOME },
                    onOpen = openPost,
                    onLike = toggleLike,
                    onBookmark = toggleBookmark,
                    onOpenBounty = openBounty,
                    onMore = { id -> menuPostId = id },
                )
                selectedPost != null -> ForumPostV2Screen(
                    post = selectedPost,
                    isBounty = currentPage == ForumV2Page.BOUNTY,
                    onBack = {
                        page = detailOrigin
                    },
                    onLike = { toggleLike(selectedPost.id) },
                    onBookmark = { toggleBookmark(selectedPost.id) },
                    onSend = { text, targetId, replyToCommentId ->
                        addComment(selectedPost.id, text, targetId, replyToCommentId)
                    },
                    onDeleteComment = { commentId -> deleteComment(selectedPost.id, commentId) },
                    onAccept = { acceptBounty(selectedPost.id) },
                    onComplete = { completeBounty(selectedPost.id) },
                    onAbandon = { abandonBounty(selectedPost.id) },
                    onMore = { menuPostId = selectedPost.id },
                )
            }
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp, vertical = 92.dp),
        )
    }

    if (menuPost != null) {
        ForumPostMenuSheet(
            post = menuPost,
            onDismiss = { menuPostId = null },
            onHide = { menuPostId = null; hidePostAction(menuPost.id) },
            onBlockAuthor = { menuPostId = null; blockAuthorAction(menuPost.authorId) },
            onBlockDirection = {
                menuPostId = null
                menuPost.directionId?.let { blockDirectionAction(it) }
            },
            onDelete = { deletePostId = menuPost.id; menuPostId = null },
        )
    }
    deletePostId?.let { id ->
        BambiDialog(
            title = stringResource(R.string.fv2_delete_post_title),
            onDismissRequest = { deletePostId = null },
            content = {
                Text(
                    stringResource(R.string.fv2_delete_post_body),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 23.sp),
                    color = cs.onSurfaceVariant,
                )
            },
            actions = {
                BambiDialogPrimaryButton(
                    text = stringResource(R.string.fv2_delete),
                    destructive = true,
                    onClick = {
                        deletePostId = null
                        deletePostNow(id)
                    },
                )
                Spacer(Modifier.height(4.dp))
                BambiDialogSecondaryButton(
                    text = stringResource(R.string.fv2_cancel),
                    onClick = { deletePostId = null },
                )
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ForumHomeV2(
    posts: List<V2Post>,
    homeTab: Int,
    sortHot: Boolean,
    taskFilter: TaskFilter,
    listState: LazyListState,
    taskListState: LazyListState,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onTab: (Int) -> Unit,
    onSortHot: (Boolean) -> Unit,
    onTaskFilter: (TaskFilter) -> Unit,
    onLike: (String) -> Unit,
    onBookmark: (String) -> Unit,
    onOpenPost: (V2Post) -> Unit,
    onOpenBounty: (V2Post) -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenSearch: () -> Unit,
    onMore: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val visible = posts.filter { !it.hidden }

    fun feedFor(tab: Int): List<V2Post> = if (tab == 0) {
        if (sortHot) {
            val now = System.currentTimeMillis()
            visible.sortedWith(
                compareByDescending<V2Post> {
                    ForumHotness.score(
                        likes = it.likes,
                        replyCount = it.comments.size,
                        acceptedBountyCount = if (it.bountyAccepted) 1 else 0,
                        createdAt = it.createdAt,
                        now = now,
                    )
                }.thenByDescending { it.createdAt },
            )
        } else visible.sortedByDescending { it.createdAt }
    } else {
        val base = visible.filter { it.kind == V2Kind.BOUNTY || it.kind == V2Kind.TASK_LOG }
        when (taskFilter) {
            TaskFilter.ALL -> base
            TaskFilter.BOUNTY -> base.filter { it.kind == V2Kind.BOUNTY }
            TaskFilter.LOG -> base.filter { it.kind == V2Kind.TASK_LOG }
            TaskFilter.ACCEPTED -> base.filter { it.kind == V2Kind.BOUNTY && it.bountyAccepted && !it.bountyCompleted && !it.bountyAbandoned }
            TaskFilter.SETTLED -> base.filter { it.kind == V2Kind.BOUNTY && (it.bountyCompleted || it.bountyAbandoned) }
        }
    }

    Column(Modifier.fillMaxSize().background(cs.background)) {
        V2HomeTopBar(onOpenSearch = onOpenSearch, onOpenBookmarks = onOpenBookmarks)
        V2TopTabs(homeTab, onTab)
        // 首页帖子区是通栏白底，不再套一张大圆角白卡；帖与帖之间用发丝线分隔。
        // 顶部栏 / Tab 留在腮红底上，页面进入白色信息流后与 X 式排版衔接。
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .background(cs.surface),
        ) {
            // 动态 ↔ 任务 的切换也带滑动过渡，不再瞬间替换内容。
            AnimatedContent(
                targetState = homeTab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { full -> full * dir / 5 } +
                        fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(240, easing = FastOutSlowInEasing)) { full -> -full * dir / 5 } +
                            fadeOut(tween(140)))
                },
                label = "forumHomeTabs",
                modifier = Modifier.fillMaxSize(),
            ) { tab ->
                val activeListState = if (tab == 0) listState else taskListState
                val feed = feedFor(tab)
                Column(Modifier.fillMaxSize()) {
                    if (tab == 0) {
                        V2SortRow {
                            V2TextOption(stringResource(R.string.fv2_latest), !sortHot) { onSortHot(false) }
                            V2TextOption(stringResource(R.string.fv2_hot), sortHot) { onSortHot(true) }
                        }
                    } else {
                        V2SortRow {
                            V2TextOption(stringResource(R.string.fv2_all), taskFilter == TaskFilter.ALL) { onTaskFilter(TaskFilter.ALL) }
                            V2TextOption(stringResource(R.string.fv2_task_bounty), taskFilter == TaskFilter.BOUNTY) { onTaskFilter(TaskFilter.BOUNTY) }
                            V2TextOption(stringResource(R.string.fv2_task_log), taskFilter == TaskFilter.LOG) { onTaskFilter(TaskFilter.LOG) }
                        V2TextOption(stringResource(R.string.fv2_accepted), taskFilter == TaskFilter.ACCEPTED) { onTaskFilter(TaskFilter.ACCEPTED) }
                        V2TextOption(stringResource(R.string.fv2_settled), taskFilter == TaskFilter.SETTLED) { onTaskFilter(TaskFilter.SETTLED) }
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f))
                    PullToRefreshBox(
                        isRefreshing = refreshing,
                        onRefresh = onRefresh,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    ) {
                        if (feed.isEmpty()) {
                            Box(Modifier.fillMaxSize()) {
                                V2EmptyState(
                                    iconRes = R.drawable.ic_tab_board,
                                    title = stringResource(R.string.fv2_tasks_empty_title),
                                    body = stringResource(R.string.fv2_tasks_empty_body),
                                    actionText = stringResource(R.string.fv2_tasks_empty_action),
                                    onAction = { onTaskFilter(TaskFilter.ALL) },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        } else {
                            LazyColumn(
                                state = activeListState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 20.dp + LocalNavInset.current),
                            ) {
                                items(feed, key = { it.id }) { post ->
                                    V2PostRow(
                                        post = post,
                                        onOpen = { onOpenPost(post) },
                                        onOpenBounty = { onOpenBounty(post) },
                                        onLike = { onLike(post.id) },
                                        onBookmark = { onBookmark(post.id) },
                                        onMore = { onMore(post.id) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun V2HomeTopBar(onOpenSearch: () -> Unit, onOpenBookmarks: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.fv2_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = cs.onSurface,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onOpenSearch, modifier = Modifier.size(48.dp)) {
            Icon(
                painterResource(R.drawable.ic_fv2_search),
                contentDescription = stringResource(R.string.fv2_search_open),
                tint = cs.onSurface,
                modifier = Modifier.size(24.dp),
            )
        }
        IconButton(onClick = onOpenBookmarks, modifier = Modifier.size(48.dp)) {
            Icon(
                painterResource(R.drawable.ic_fv2_bookmark),
                contentDescription = stringResource(R.string.fv2_bookmark_open),
                tint = cs.onSurface,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun V2TopTabs(selected: Int, onSelect: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column {
        Row(Modifier.fillMaxWidth().height(48.dp)) {
            listOf(R.string.fv2_dynamic, R.string.fv2_tasks).forEachIndexed { index, labelRes ->
                val active = selected == index
                val tabColor by animateColorAsState(
                    targetValue = if (active) cs.primary else cs.onSurfaceVariant,
                    animationSpec = tween(180),
                    label = "forumTabText",
                )
                val indicatorAlpha by animateFloatAsState(
                    targetValue = if (active) 1f else 0f,
                    animationSpec = tween(180),
                    label = "forumTabIndicator",
                )
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Tab) { onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(labelRes),
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = tabColor,
                    )
                    Box(
                        Modifier.align(Alignment.BottomCenter)
                            .width(40.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .graphicsLayer { alpha = indicatorAlpha }
                            .background(cs.primary),
                    )
                }
            }
        }
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f))
    }
}

@Composable
private fun V2SortRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
private fun V2TextOption(text: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val textColor by animateColorAsState(
        targetValue = if (selected) cs.primary else cs.onSurfaceVariant,
        animationSpec = tween(180),
        label = "forumFilterText",
    )
    val indicatorAlpha by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(180),
        label = "forumFilterIndicator",
    )
    Column(
        modifier = Modifier.height(48.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = textColor,
            maxLines = 1,
        )
        Spacer(Modifier.height(3.dp))
        Box(
            Modifier.width(16.dp).height(2.dp).clip(RoundedCornerShape(999.dp))
                .graphicsLayer { alpha = indicatorAlpha }
                .background(cs.primary),
        )
    }
}

@Composable
private fun V2PostRow(
    post: V2Post,
    onOpen: () -> Unit,
    onOpenBounty: () -> Unit,
    onLike: () -> Unit,
    onBookmark: () -> Unit,
    onMore: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 6.dp)) {
            ProceduralAvatar(post.seed, 40.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).clickable(onClick = onOpen)) {
                V2IdentityRow(post.author, post.handle, post.time, post.role, onMore = onMore)
                V2MetaTags(post.kind, role = null)
                Spacer(Modifier.height(2.dp))
                if (post.title.isNotBlank()) {
                    Text(
                        post.title,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 16.sp,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = cs.onSurface,
                    )
                    Spacer(Modifier.height(3.dp))
                }
                V2Body(post.body, post.tag, maxLines = 3)
                if (post.bountyTitle != null) {
                    Spacer(Modifier.height(10.dp))
                    V2BountyAttachment(post, onOpenBounty)
                }
                V2PostActions(
                    post = post,
                    onReply = onOpen,
                    onLike = onLike,
                    onBookmark = onBookmark,
                )
            }
        }
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f))
    }
}

@Composable
private fun V2IdentityRow(author: String, handle: String, time: String, role: String?, onMore: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                author,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (role != null) {
                Spacer(Modifier.width(6.dp))
                V2RoleBadge(role)
            }
            Spacer(Modifier.width(6.dp))
            Text(
                handle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                "· $time",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = cs.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(2.dp))
        IconButton(
            onClick = onMore,
            modifier = Modifier.size(40.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_fv2_more),
                contentDescription = stringResource(R.string.fv2_more),
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun V2MetaTags(kind: V2Kind, role: String?) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.padding(top = 2.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (kind == V2Kind.BOUNTY) {
            Box(
                Modifier.clip(RoundedCornerShape(999.dp)).background(cs.primaryContainer)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    stringResource(kind.labelRes),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = cs.onPrimaryContainer,
                )
            }
        } else {
            Text(
                stringResource(kind.labelRes),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.primary,
            )
        }
        if (role != null) V2RoleBadge(role)
    }
}

@Composable
private fun V2RoleBadge(role: String) {
    val cs = MaterialTheme.colorScheme
    Text(
        role,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
        color = cs.onSurfaceVariant,
        modifier = Modifier.border(1.dp, cs.outlineVariant, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

@Composable
private fun V2Body(body: String, tag: String?, maxLines: Int, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val expandable = maxLines < 1000
    var expanded by remember(body, tag) { mutableStateOf(false) }
    var overflows by remember(body, tag) { mutableStateOf(false) }
    val text = buildAnnotatedString {
        append(body)
        if (!tag.isNullOrBlank()) {
            append(" ")
            withStyle(SpanStyle(color = cs.primary)) { append(tag) }
        }
    }
    Column(modifier) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 23.sp),
            color = cs.onSurface,
            maxLines = if (expandable && !expanded) maxLines else Int.MAX_VALUE,
            overflow = if (expandable && !expanded) TextOverflow.Ellipsis else TextOverflow.Clip,
            onTextLayout = { layout ->
                if (expandable && !expanded) overflows = layout.hasVisualOverflow
            },
        )
        if (expandable && overflows) {
            Text(
                stringResource(if (expanded) R.string.fv2_collapse else R.string.fv2_expand),
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.primary,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun V2BountyAttachment(post: V2Post, onOpenBounty: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(cs.surfaceVariant)
            .clickable(role = Role.Button, onClick = onOpenBounty)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(R.drawable.ic_tab_board),
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                stringResource(R.string.fv2_bounty),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.primary,
            )
            Spacer(Modifier.weight(1f))
            if (post.bountyCompleted) {
                Text(
                    stringResource(R.string.fv2_completed),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = cs.onPrimaryContainer,
                )
            } else if (post.bountyAbandoned) {
                Text(
                    stringResource(R.string.fv2_abandoned),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = cs.onSurfaceVariant,
                )
            } else if (post.bountyAccepted) {
                Text(
                    stringResource(R.string.fv2_accepted),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = cs.onPrimaryContainer,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            post.bountyTitle ?: "",
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = cs.onSurface,
        )
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (post.bountyAccepted) R.string.fv2_view_detail else R.string.fv2_view_bounty),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.primary,
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun V2PostActions(post: V2Post, onReply: () -> Unit, onLike: () -> Unit, onBookmark: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        V2Action(
            label = stringResource(R.string.fv2_reply_count_cd),
            count = post.comments.size,
            active = false,
            onClick = onReply,
            icon = {
                Icon(
                    painterResource(R.drawable.ic_fv2_reply),
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
        )
        V2Action(
            label = stringResource(R.string.fv2_like_count_cd),
            count = post.likes,
            active = post.liked,
            onClick = onLike,
            icon = {
                Icon(
                    if (post.liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    contentDescription = null,
                    tint = if (post.liked) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
        )
        V2Action(
            label = stringResource(R.string.fv2_bookmark_count_cd),
            count = null,
            active = post.bookmarked,
            onClick = onBookmark,
            icon = {
                Icon(
                    painterResource(if (post.bookmarked) R.drawable.ic_fv2_bookmark_filled else R.drawable.ic_fv2_bookmark),
                    contentDescription = null,
                    tint = if (post.bookmarked) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
        )
    }
}

@Composable
private fun V2Action(
    label: String,
    count: Int?,
    active: Boolean,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val color = if (active) cs.primary else cs.onSurfaceVariant
    Row(
        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(999.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 7.dp)
            .semantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        icon()
        if (count != null) {
            Text(
                count.toString(),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = color,
            )
        }
    }
}

@Composable
private fun ForumBookmarksV2(
    posts: List<V2Post>,
    listState: LazyListState,
    onBack: () -> Unit,
    onOpen: (V2Post) -> Unit,
    onLike: (String) -> Unit,
    onBookmark: (String) -> Unit,
    onOpenBounty: (V2Post) -> Unit,
    onMore: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val bookmarked = posts.filter { it.bookmarked && !it.hidden }
    Column(Modifier.fillMaxSize().background(cs.background)) {
        V2SubpageTopBar(
            title = stringResource(R.string.fv2_bookmarks_title),
            onBack = onBack,
            showMore = false,
            onMore = {},
        )
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(cs.surface),
        ) {
            if (bookmarked.isEmpty()) {
                V2EmptyState(
                    iconRes = R.drawable.ic_fv2_bookmark,
                    title = stringResource(R.string.fv2_bookmarks_empty_title),
                    body = stringResource(R.string.fv2_bookmarks_empty_body),
                    actionText = null,
                    onAction = null,
                    modifier = Modifier.weight(1f),
                )
            } else {
                LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 20.dp)) {
                    items(bookmarked, key = { it.id }) { post ->
                        V2PostRow(
                            post = post,
                            onOpen = { onOpen(post) },
                            onOpenBounty = { onOpenBounty(post) },
                            onLike = { onLike(post.id) },
                            onBookmark = { onBookmark(post.id) },
                            onMore = { onMore(post.id) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ForumPostV2Screen(
    post: V2Post,
    isBounty: Boolean,
    onBack: () -> Unit,
    onLike: () -> Unit,
    onBookmark: () -> Unit,
    onSend: (String, String?, String?) -> Unit,
    onDeleteComment: (String) -> Unit,
    onAccept: () -> Unit,
    onComplete: () -> Unit,
    onAbandon: () -> Unit = {},
    onMore: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var showSheet by remember { mutableStateOf(false) }
    var replyTo by remember(post.id) { mutableStateOf<V2Comment?>(null) }
    var deleteTarget by remember { mutableStateOf<V2Comment?>(null) }
    val scroll = rememberScrollState()
    val focusRequester = remember { FocusRequester() }
    var lastCount by remember(post.id) { mutableIntStateOf(post.comments.size) }

    LaunchedEffect(post.comments.size) {
        if (post.comments.size > lastCount) {
            withFrameNanos { }
            scroll.animateScrollTo(scroll.maxValue)
        }
        lastCount = post.comments.size
    }

    Column(Modifier.fillMaxSize().background(cs.background).imePadding()) {
        V2SubpageTopBar(
            title = stringResource(R.string.fv2_post_title),
            onBack = onBack,
            showMore = true,
            onMore = onMore,
        )
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(cs.surface),
        ) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                V2DetailPost(
                    post = post,
                    isBounty = isBounty,
                    onOpenSheet = { showSheet = true },
                    onReply = { focusRequester.requestFocus() },
                    onLike = onLike,
                    onBookmark = onBookmark,
                    onComplete = onComplete,
                    onAbandon = onAbandon,
                )
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f))
                Text(
                    stringResource(R.string.fv2_replies_count, post.comments.size),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = cs.onSurface,
                    modifier = Modifier.padding(start = 16.dp, top = 13.dp, bottom = 2.dp),
                )
                post.comments.forEach { comment ->
                    V2CommentRow(
                        comment = comment,
                        onDelete = if (comment.mine) ({ deleteTarget = comment }) else null,
                        onReply = if (!comment.mine) ({
                            replyTo = comment
                            focusRequester.requestFocus()
                        }) else null,
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        replyTo?.let { target ->
            Row(
                Modifier.fillMaxWidth().background(cs.surface).padding(start = 14.dp, end = 6.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(2.dp).height(18.dp).clip(RoundedCornerShape(999.dp)).background(cs.primary))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(
                        R.string.fv2_reply_to_preview,
                        target.author,
                        target.text.replace('\n', ' ').take(30),
                    ),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { replyTo = null },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text(
                        stringResource(R.string.fv2_reply_target_clear),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = cs.primary,
                    )
                }
            }
        }
        V2Composer(
            post,
            onSend = { text ->
                onSend(text, replyTo?.authorId, replyTo?.id)
                replyTo = null
            },
            focusRequester = focusRequester,
            replyName = replyTo?.author,
        )
    }

    if (showSheet) {
        ForumBountySheet(
            post = post,
            onDismiss = { showSheet = false },
            onConfirm = {
                onAccept()
                showSheet = false
            },
        )
    }
    deleteTarget?.let { target ->
        BambiDialog(
            title = stringResource(R.string.fv2_delete_comment_title),
            onDismissRequest = { deleteTarget = null },
            content = {
                Text(
                    stringResource(R.string.fv2_delete_comment_body),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 23.sp),
                    color = cs.onSurfaceVariant,
                )
            },
            actions = {
                BambiDialogPrimaryButton(
                    text = stringResource(R.string.fv2_delete),
                    destructive = true,
                    onClick = {
                        onDeleteComment(target.id)
                        deleteTarget = null
                    },
                )
                Spacer(Modifier.height(4.dp))
                BambiDialogSecondaryButton(
                    text = stringResource(R.string.fv2_cancel),
                    onClick = { deleteTarget = null },
                )
            },
        )
    }
}

@Composable
private fun V2SubpageTopBar(
    title: String,
    onBack: () -> Unit,
    showMore: Boolean,
    onMore: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.fv2_back),
                tint = cs.onSurface,
                modifier = Modifier.size(24.dp),
            )
        }
        Text(
            title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 18.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = cs.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (showMore) {
            IconButton(
                onClick = onMore,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_fv2_more),
                    contentDescription = stringResource(R.string.fv2_more),
                    tint = cs.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun V2DetailPost(
    post: V2Post,
    isBounty: Boolean,
    onOpenSheet: () -> Unit,
    onReply: () -> Unit,
    onLike: () -> Unit,
    onBookmark: () -> Unit,
    onComplete: () -> Unit = {},
    onAbandon: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProceduralAvatar(post.seed, 48.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        post.author,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = cs.onSurface,
                    )
                    if (post.role != null) V2RoleBadge(post.role)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    post.handle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    color = cs.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        V2MetaTags(post.kind, role = null)
        Spacer(Modifier.height(2.dp))
        if (post.title.isNotBlank()) {
            Text(
                post.title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 17.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.onSurface,
            )
        }
        Spacer(Modifier.height(6.dp))
        V2Body(post.body, tag = null, maxLines = Int.MAX_VALUE)
        if (post.tags.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                post.tags.joinToString(" "),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
                color = cs.primary,
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            post.detailTime,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
            color = cs.onSurfaceVariant,
        )
        if (isBounty) {
            Spacer(Modifier.height(16.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(cs.surfaceVariant)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painterResource(R.drawable.ic_tab_board),
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        stringResource(R.string.fv2_bounty),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold,
                        ),
                        color = cs.primary,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    post.bountyTitle ?: post.title.ifBlank { post.body.take(24) },
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold,
                    ),
                    color = cs.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.fv2_bounty_detail_hint),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                    color = cs.onSurfaceVariant,
                )
                // 已接取/已完成的任务：显示本地保存的任务地点，方便完成后回顾（仅本地，不上传）。
                if (post.bountyAccepted || post.bountyCompleted || post.bountyAbandoned) {
                    val savedTarget = remember(post.id) { TaskTargetStore.load(ctx, post.id) }
                    if (savedTarget != null) {
                        Spacer(Modifier.height(6.dp))
                        val targetName = savedTarget.label?.takeIf { it.isNotBlank() }
                        Text(
                            if (targetName != null) {
                                stringResource(R.string.fv2_task_target, targetName)
                            } else {
                                stringResource(
                                    R.string.fv2_task_target_coords,
                                    String.format(java.util.Locale.US, "%.4f", savedTarget.lat),
                                    String.format(java.util.Locale.US, "%.4f", savedTarget.lon),
                                )
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
                // 任务完成后可回顾：过程时间线、凭证照片、移动轨迹（全部只读本地数据）。
                if (post.bountyAccepted || post.bountyCompleted || post.bountyAbandoned) {
                    val history = remember(post.id, post.bountyAccepted, post.bountyCompleted, post.bountyAbandoned) {
                        ForumRepository.taskHistory(ctx, post.id)
                    }
                    if (history != null && (history.acceptedAt > 0L || history.completedAt > 0L)) {
                        Spacer(Modifier.height(8.dp))
                        val timeFmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()) }
                        fun fmtTime(ms: Long): String = timeFmt.format(java.util.Date(ms))
                        if (history.acceptedAt > 0L) {
                            Text(
                                stringResource(R.string.fv2_task_accepted_at, fmtTime(history.acceptedAt)),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                                color = cs.onSurfaceVariant,
                            )
                        }
                        if (history.timerAccumMs > 0L) {
                            val totalSec = history.timerAccumMs / 1000L
                            val dur = if (totalSec >= 60L) "${totalSec / 60L} 分 ${totalSec % 60L} 秒" else "${totalSec} 秒"
                            Text(
                                stringResource(R.string.fv2_task_duration, dur),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                                color = cs.onSurfaceVariant,
                            )
                        }
                        if (history.completedAt > 0L) {
                            Text(
                                stringResource(R.string.fv2_task_completed_at, fmtTime(history.completedAt)),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                                color = cs.onSurfaceVariant,
                            )
                        }
                        if (history.abandonedAt > 0L) {
                            Text(
                                stringResource(R.string.fv2_task_abandoned_at, fmtTime(history.abandonedAt)),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                                color = cs.onSurfaceVariant,
                            )
                        }
                        val proofFile = history.proofPath?.takeIf { it.isNotBlank() }?.let { java.io.File(it) }?.takeIf { it.isFile }
                        if (proofFile != null) {
                            Spacer(Modifier.height(8.dp))
                            val proofAt = if (history.proofAt > 0L) history.proofAt else history.completedAt
                            Text(
                                if (proofAt > 0L) stringResource(R.string.fv2_task_proof_photo, fmtTime(proofAt)) else stringResource(R.string.fv2_task_proof_photo_label),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                                color = cs.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(4.dp))
                            var showProof by remember(post.id) { mutableStateOf(false) }
                            val proofBitmap = remember(proofFile.absolutePath) { BitmapFactory.decodeFile(proofFile.absolutePath)?.asImageBitmap() }
                            if (proofBitmap != null) {
                                Image(
                                    bitmap = proofBitmap,
                                    contentDescription = stringResource(R.string.fv2_task_proof_photo_label),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(12.dp)).clickable { showProof = true },
                                )
                                if (showProof) {
                                    Dialog(onDismissRequest = { showProof = false }) {
                                        Column(Modifier.background(cs.surface, RoundedCornerShape(16.dp)).padding(10.dp)) {
                                            Image(bitmap = proofBitmap, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(420.dp))
                                            TextButton(onClick = { showProof = false }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                                                Text(stringResource(R.string.fv2_task_close), color = cs.primary)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        val track = remember(post.id, post.bountyAccepted, post.bountyCompleted, post.bountyAbandoned) {
                            ForumRepository.taskTrack(ctx, post.id)
                        }
                        if (track.size >= 2) {
                            Spacer(Modifier.height(10.dp))
                            var trackMeters = 0.0
                            for (i in 0 until track.size - 1) {
                                trackMeters += SpatialMath.distanceM(GeoPoint(track[i].lat, track[i].lon), GeoPoint(track[i + 1].lat, track[i + 1].lon))
                            }
                            Text(
                                stringResource(R.string.fv2_task_track, track.size, trackMeters.roundToInt()),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                                color = cs.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(4.dp))
                            Canvas(Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(10.dp)).background(cs.surface)) {
                                val minLat = track.minOf { it.lat }; val maxLat = track.maxOf { it.lat }
                                val minLon = track.minOf { it.lon }; val maxLon = track.maxOf { it.lon }
                                val spanLon = (maxLon - minLon).coerceAtLeast(1e-6)
                                val spanLat = (maxLat - minLat).coerceAtLeast(1e-6)
                                val pad = 14f
                                fun xy(p: TaskTrackPoint): Offset {
                                    val x = pad + ((p.lon - minLon) / spanLon * (size.width - 2 * pad)).toFloat()
                                    val y = size.height - pad - ((p.lat - minLat) / spanLat * (size.height - 2 * pad)).toFloat()
                                    return Offset(x, y)
                                }
                                val path = Path()
                                track.forEachIndexed { i, p ->
                                    val o = xy(p)
                                    if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
                                }
                                drawPath(path, color = cs.primary, style = Stroke(width = 5f))
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                stringResource(R.string.fv2_task_track_note),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (post.bountyCompleted) {
                Row(
                    Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(999.dp))
                        .background(cs.primaryContainer),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.fv2_completed),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = cs.onPrimaryContainer,
                    )
                }
            } else if (post.bountyAbandoned) {
                Row(
                    Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(999.dp))
                        .background(cs.surfaceVariant),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        stringResource(R.string.fv2_abandoned),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = cs.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.fv2_abandon_outcome),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                    color = cs.onSurfaceVariant,
                )
            } else if (post.bountyAccepted) {
                Row(
                    Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(999.dp))
                        .background(cs.primaryContainer),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.fv2_in_progress),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = cs.onPrimaryContainer,
                    )
                }
                Spacer(Modifier.height(6.dp))
                if (post.proofKind == "photo" || post.proofKind == "video") {
                    Text(
                        stringResource(R.string.fv2_bounty_proof_hint),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                        color = cs.onSurfaceVariant,
                    )
                } else {
                    TextButton(
                        onClick = onComplete,
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Text(
                            stringResource(R.string.fv2_mark_complete),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 14.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = cs.primary,
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                var confirmAbandon by remember(post.id) { mutableStateOf(false) }
                TextButton(
                    onClick = { confirmAbandon = true },
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                ) {
                    Text(
                        stringResource(R.string.fv2_abandon_task),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = cs.error,
                    )
                }
                if (confirmAbandon) {
                    BambiDialog(
                        title = stringResource(R.string.fv2_abandon_title),
                        onDismissRequest = { confirmAbandon = false },
                        content = {
                            Text(
                                stringResource(R.string.fv2_abandon_body),
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 23.sp),
                                color = cs.onSurfaceVariant,
                            )
                        },
                        actions = {
                            BambiDialogPrimaryButton(
                                text = stringResource(R.string.fv2_abandon_confirm),
                                destructive = true,
                                onClick = {
                                    confirmAbandon = false
                                    onAbandon()
                                },
                            )
                            Spacer(Modifier.height(4.dp))
                            BambiDialogSecondaryButton(
                                text = stringResource(R.string.fv2_cancel),
                                onClick = { confirmAbandon = false },
                            )
                        },
                    )
                }
            } else {
                Button(
                    onClick = onOpenSheet,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = cs.primary, contentColor = cs.onPrimary),
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text(
                        stringResource(R.string.fv2_accept_bounty),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f))
        V2PostActions(
            post = post,
            onReply = onReply,
            onLike = onLike,
            onBookmark = onBookmark,
        )
    }
}

@Composable
private fun V2CommentRow(
    comment: V2Comment,
    onDelete: (() -> Unit)? = null,
    onReply: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 11.dp, bottom = 11.dp)) {
        if (comment.mine) MineAvatar(34.dp) else ProceduralAvatar(comment.seed, 34.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    comment.author,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (comment.mine) cs.primary else cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (comment.role != null) {
                    Spacer(Modifier.width(6.dp))
                    V2RoleBadge(comment.role)
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    comment.handle,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "· ${comment.time}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                )
                if (onDelete != null) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.fv2_delete_comment),
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(3.dp))
            if (!comment.replyToLine.isNullOrBlank()) {
                Text(
                    comment.replyToLine,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
            }
            Text(
                comment.text,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 23.sp),
                color = cs.onSurface,
            )
            if (onReply != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    stringResource(R.string.fv2_comment_reply_action),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = cs.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(role = Role.Button, onClick = onReply)
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun V2Composer(
    post: V2Post,
    onSend: (String) -> Unit,
    focusRequester: FocusRequester,
    replyName: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    var draft by remember(post.id) { mutableStateOf("") }
    val placeholderRes = when {
        post.bountyAccepted -> R.string.fv2_bounty_done_hint
        post.kind == V2Kind.BOUNTY -> R.string.fv2_bounty_comment_hint
        else -> R.string.fv2_write_comment
    }
    val placeholder = if (replyName != null) {
        stringResource(R.string.fv2_reply_placeholder, replyName)
    } else stringResource(placeholderRes)
    val sendLabel = stringResource(R.string.fv2_send)
    val canSend = draft.isNotBlank()
    Column(Modifier.fillMaxWidth().background(cs.surface)) {
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f))
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            MineAvatar(34.dp)
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp))
                    .background(cs.surfaceVariant).padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (draft.isEmpty()) {
                    Text(
                        placeholder,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp),
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
                        .semantics { contentDescription = placeholder },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp),
                    cursorBrush = SolidColor(cs.primary),
                    maxLines = 4,
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier.size(48.dp).clip(CircleShape)
                    .background(if (canSend) cs.primary else cs.surfaceVariant)
                    .clickable(enabled = canSend, role = Role.Button) {
                        val text = draft.trim()
                        if (text.isNotEmpty()) {
                            onSend(text)
                            draft = ""
                        }
                    }
                    .semantics { contentDescription = sendLabel },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = stringResource(R.string.fv2_send),
                    tint = if (canSend) cs.onPrimary else cs.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ForumBountySheet(post: V2Post, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        dragHandle = {
            Box(
                Modifier.padding(top = 10.dp, bottom = 6.dp).width(38.dp).height(4.dp)
                    .clip(RoundedCornerShape(999.dp)).background(cs.outlineVariant),
            )
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            V2MetaTags(V2Kind.BOUNTY, role = null)
            Spacer(Modifier.height(4.dp))
            Text(
                post.bountyTitle ?: post.title.ifBlank { post.body.take(24) },
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 19.sp,
                    lineHeight = 25.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.fv2_bounty_confirm_body),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 23.sp),
                color = cs.onSurface,
            )
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(cs.surfaceVariant)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    Icons.Filled.Info,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.padding(top = 2.dp).size(17.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.fv2_sheet_note),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                    color = cs.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onConfirm,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(containerColor = cs.primary, contentColor = cs.onPrimary),
                contentPadding = PaddingValues(0.dp),
            ) {
                Text(
                    stringResource(R.string.fv2_confirm_accept),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
            Spacer(Modifier.height(4.dp))
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Text(
                    stringResource(R.string.fv2_think_again),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
                    color = cs.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ForumSearchV2(
    posts: List<V2Post>,
    query: String,
    onQueryChange: (String) -> Unit,
    kind: V2Kind?,
    onKindChange: (V2Kind?) -> Unit,
    listState: LazyListState,
    onBack: () -> Unit,
    onOpenPost: (V2Post) -> Unit,
    onOpenBounty: (V2Post) -> Unit,
    onLike: (String) -> Unit,
    onBookmark: (String) -> Unit,
    onMore: (String) -> Unit,
    onOpenPrefs: () -> Unit,
    onOpenManage: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val results = remember(posts, query, kind) {
        if (query.isBlank()) emptyList()
        else posts.filter { !it.hidden && (kind == null || it.kind == kind) && v2Matches(it, query) }
            .sortedByDescending { it.createdAt }
    }
    Column(Modifier.fillMaxSize().background(cs.background)) {
        V2SubpageTopBar(
            title = stringResource(R.string.fv2_search_title),
            onBack = onBack,
            showMore = false,
            onMore = {},
        )
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(cs.surface),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp),
                placeholder = { Text(stringResource(R.string.fv2_search_hint), style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = {
                    Icon(
                        painterResource(R.drawable.ic_fv2_search),
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(999.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                V2TextOption(stringResource(R.string.fv2_all), kind == null) { onKindChange(null) }
                V2TextOption(stringResource(R.string.fv2_type_discussion), kind == V2Kind.DISCUSSION) { onKindChange(V2Kind.DISCUSSION) }
                V2TextOption(stringResource(R.string.fv2_type_experience), kind == V2Kind.EXPERIENCE) { onKindChange(V2Kind.EXPERIENCE) }
                V2TextOption(stringResource(R.string.fv2_type_record), kind == V2Kind.TASK_LOG) { onKindChange(V2Kind.TASK_LOG) }
                V2TextOption(stringResource(R.string.fv2_type_bounty), kind == V2Kind.BOUNTY) { onKindChange(V2Kind.BOUNTY) }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onOpenManage) {
                    Text(
                        stringResource(R.string.fv2_manage_open),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = cs.primary,
                    )
                }
                TextButton(onClick = onOpenPrefs) {
                    Text(
                        stringResource(R.string.fv2_prefs_open),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = cs.primary,
                    )
                }
            }
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f))
            when {
                query.isBlank() -> Box(Modifier.fillMaxSize()) {
                    V2EmptyState(
                        iconRes = R.drawable.ic_fv2_search,
                        title = stringResource(R.string.fv2_search_empty_title),
                        body = stringResource(R.string.fv2_search_empty_body),
                        actionText = null,
                        onAction = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                results.isEmpty() -> Box(Modifier.fillMaxSize()) {
                    V2EmptyState(
                        iconRes = R.drawable.ic_fv2_search,
                        title = stringResource(R.string.fv2_search_no_result_title),
                        body = stringResource(R.string.fv2_search_no_result_body),
                        actionText = null,
                        onAction = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
                    items(results, key = { it.id }) { post ->
                        V2PostRow(
                            post = post,
                            onOpen = { onOpenPost(post) },
                            onOpenBounty = { onOpenBounty(post) },
                            onLike = { onLike(post.id) },
                            onBookmark = { onBookmark(post.id) },
                            onMore = { onMore(post.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ForumPrefsV2(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    var enabled by remember { mutableStateOf(true) }
    var apiEnabled by remember { mutableStateOf(false) }
    var apiReady by remember { mutableStateOf(false) }
    var apiModel by remember { mutableStateOf("") }
    var apiStatus by remember { mutableStateOf("") }
    var apiUsed by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            Triple(
                ForumRepository.personalizationEnabled(ctx),
                ForumRepository.apiGenerationEnabled(ctx),
                ApiPrefs.ready(ctx),
            )
        }
        enabled = loaded.first
        apiEnabled = loaded.second
        apiReady = loaded.third
        apiModel = withContext(Dispatchers.IO) { ApiPrefs.model(ctx) }
        apiStatus = withContext(Dispatchers.IO) { ForumRepository.apiLastStatus(ctx) }
        apiUsed = withContext(Dispatchers.IO) { ForumRepository.apiUsedToday(ctx) }
    }
    Column(Modifier.fillMaxSize().background(cs.background)) {
        V2SubpageTopBar(
            title = stringResource(R.string.fv2_prefs_title),
            onBack = onBack,
            showMore = false,
            onMore = {},
        )
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(cs.surface)
                .padding(18.dp),
        ) {
            Text(
                stringResource(R.string.fv2_prefs_desc),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 22.sp),
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.fv2_prefs_enabled),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = enabled,
                    onCheckedChange = { v ->
                        enabled = v
                        scope.launch {
                            withContext(Dispatchers.IO) { ForumRepository.setPersonalizationEnabled(ctx, v) }
                            Toast.makeText(ctx, R.string.fv2_prefs_saved, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f))
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.fv2_prefs_api),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = apiEnabled,
                    onCheckedChange = { v ->
                        apiEnabled = v
                        scope.launch {
                            withContext(Dispatchers.IO) { ForumRepository.setApiGenerationEnabled(ctx, v) }
                            Toast.makeText(ctx, R.string.fv2_prefs_saved, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.fv2_prefs_api_note),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                color = cs.onSurfaceVariant,
            )
            if (apiEnabled) {
                Spacer(Modifier.height(4.dp))
                Text(
                    if (apiReady) stringResource(R.string.fv2_api_status_ready, apiModel)
                    else stringResource(R.string.fv2_api_status_not_ready),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                    color = if (apiReady) cs.primary else cs.onSurfaceVariant,
                )
                if (apiReady && apiStatus.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (apiStatus == "ok") stringResource(R.string.fv2_api_last_ok)
                        else stringResource(R.string.fv2_api_last_failed),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = cs.onSurfaceVariant,
                    )
                }
                if (apiReady) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        stringResource(
                            R.string.fv2_api_usage,
                            apiUsed,
                            ForumRepository.API_DAILY_LIMIT,
                        ),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = cs.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(2.dp))
                TextButton(
                    onClick = {
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { ApiClient.test(ctx) } }
                            val msg = r.fold(
                                onSuccess = { ctx.getString(R.string.fv2_api_test_ok) },
                                onFailure = { ctx.getString(R.string.fv2_api_test_fail, it.message?.take(80) ?: "error") },
                            )
                            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                ) {
                    Text(
                        stringResource(R.string.fv2_api_test),
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 18.sp),
                        color = cs.primary,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f))
            Spacer(Modifier.height(8.dp))
            TextButton(
                onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { ForumRepository.resetPreferences(ctx) }
                        Toast.makeText(ctx, R.string.fv2_prefs_reset_done, Toast.LENGTH_SHORT).show()
                    }
                },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
            ) {
                Text(
                    stringResource(R.string.fv2_prefs_reset),
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, lineHeight = 20.sp),
                    color = cs.primary,
                )
            }
        }
    }
}

@Composable
private fun ForumManageV2(
    posts: List<V2Post>,
    onBack: () -> Unit,
    onDeleteSelected: (Set<String>) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val all = remember(posts) { posts.filter { !it.hidden } }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(cs.background)) {
        V2SubpageTopBar(
            title = stringResource(R.string.fv2_manage_title),
            onBack = onBack,
            showMore = false,
            onMore = {},
        )
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(cs.surface),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.fv2_selected_count, selected.size),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { selected = all.map { it.id }.toSet() },
                    enabled = all.isNotEmpty(),
                ) { Text(stringResource(R.string.fv2_select_all)) }
                TextButton(
                    onClick = { confirm = true },
                    enabled = selected.isNotEmpty(),
                ) {
                    Text(stringResource(R.string.fv2_delete_selected), color = if (selected.isNotEmpty()) cs.error else cs.onSurfaceVariant.copy(alpha = 0.5f))
                }
            }
            Text(
                stringResource(R.string.fv2_manage_hint),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f), modifier = Modifier.padding(top = 8.dp))
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
                items(all, key = { it.id }) { p ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable {
                                selected = if (p.id in selected) selected - p.id else selected + p.id
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = p.id in selected,
                            onCheckedChange = { checked ->
                                selected = if (checked) selected + p.id else selected - p.id
                            },
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                p.title.ifBlank { p.body.take(28) },
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
                                color = cs.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "${p.author} · ${p.time}",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f))
                }
            }
        }
    }
    if (confirm) {
        BambiDialog(
            title = stringResource(R.string.fv2_delete_selected_title),
            onDismissRequest = { confirm = false },
            content = {
                Text(
                    stringResource(R.string.fv2_delete_selected_body, selected.size),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 23.sp),
                    color = cs.onSurfaceVariant,
                )
            },
            actions = {
                BambiDialogPrimaryButton(
                    text = stringResource(R.string.fv2_delete),
                    destructive = true,
                    onClick = {
                        val ids = selected
                        confirm = false
                        selected = emptySet()
                        if (ids.isNotEmpty()) onDeleteSelected(ids)
                    },
                )
                Spacer(Modifier.height(4.dp))
                BambiDialogSecondaryButton(
                    text = stringResource(R.string.fv2_cancel),
                    onClick = { confirm = false },
                )
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ForumPostMenuSheet(
    post: V2Post,
    onDismiss: () -> Unit,
    onHide: () -> Unit,
    onBlockAuthor: () -> Unit,
    onBlockDirection: () -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 24.dp)) {
            Text(
                post.title.ifBlank { post.body.take(24) },
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
                color = cs.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            V2MenuRow(stringResource(R.string.fv2_hide_post), onClick = onHide)
            V2MenuRow(stringResource(R.string.fv2_block_author), onClick = onBlockAuthor)
            if (post.directionId != null) {
                V2MenuRow(stringResource(R.string.fv2_block_direction), onClick = onBlockDirection)
            }
            V2MenuRow(stringResource(R.string.fv2_delete_post), destructive = true, onClick = onDelete)
            Spacer(Modifier.height(4.dp))
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Text(stringResource(R.string.fv2_cancel), color = cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun V2MenuRow(text: String, destructive: Boolean = false, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp),
            color = if (destructive) cs.error else cs.onSurface,
        )
    }
}

@Composable
private fun V2EmptyState(
    iconRes: Int,
    title: String,
    body: String,
    actionText: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(cs.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(iconRes),
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(28.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 16.sp,
                    lineHeight = 23.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp),
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            if (actionText != null && onAction != null) {
                Spacer(Modifier.height(14.dp))
                Box(
                    Modifier.height(48.dp).clip(RoundedCornerShape(999.dp))
                        .border(1.dp, cs.outlineVariant, RoundedCornerShape(999.dp))
                        .clickable(role = Role.Button, onClick = onAction)
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        actionText,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, lineHeight = 18.sp),
                        color = cs.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProceduralAvatar(seed: Int, size: Dp) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val pairs = if (dark) {
        listOf(
            Color(0xFF3D2132) to Color(0xFFF7D9E7),
            Color(0xFF4F263B) to Color(0xFFFFD9E8),
            Color(0xFF352432) to Color(0xFFDEC1D0),
            Color(0xFF592039) to Color(0xFFFFE3EF),
        )
    } else {
        listOf(
            Color(0xFFF5DCE7) to Color(0xFF732C4E),
            Color(0xFFFBE4EE) to Color(0xFF8A1F4F),
            Color(0xFFEDE0E7) to Color(0xFF5E3E4E),
            Color(0xFFFFD6E6) to Color(0xFF6A0F36),
        )
    }
    val pair = pairs[Math.floorMod(seed, 4)]
    val bg = pair.first
    val fg = pair.second
    Box(
        Modifier.size(size).clip(CircleShape).background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            when (Math.floorMod(seed, 4)) {
                0 -> {
                    drawCircle(fg.copy(alpha = 0.88f), radius = w * 0.15f, center = Offset(w * 0.5f, h * 0.4f))
                    drawArc(
                        color = fg.copy(alpha = 0.45f),
                        startAngle = 0f,
                        sweepAngle = 180f,
                        useCenter = true,
                        topLeft = Offset(w * 0.22f, h * 0.53f),
                        size = Size(w * 0.56f, h * 0.55f),
                    )
                }
                1 -> {
                    drawCircle(fg.copy(alpha = 0.32f), radius = w * 0.2f, center = Offset(w * 0.35f, h * 0.5f))
                    drawCircle(fg.copy(alpha = 0.86f), radius = w * 0.15f, center = Offset(w * 0.625f, h * 0.45f))
                }
                2 -> {
                    rotate(14f, pivot = Offset(w / 2f, h / 2f)) {
                        drawRoundRect(
                            color = fg.copy(alpha = 0.72f),
                            topLeft = Offset(w * 0.275f, h * 0.275f),
                            size = Size(w * 0.45f, h * 0.45f),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.14f),
                        )
                        drawCircle(bg, radius = w * 0.1f, center = Offset(w / 2f, h / 2f))
                    }
                }
                else -> {
                    drawArc(
                        color = fg.copy(alpha = 0.85f),
                        startAngle = 200f,
                        sweepAngle = 140f,
                        useCenter = false,
                        topLeft = Offset(w * 0.2f, h * 0.36f),
                        size = Size(w * 0.6f, h * 0.58f),
                        style = Stroke(width = w * 0.065f, cap = StrokeCap.Round),
                    )
                    drawCircle(fg, radius = w * 0.085f, center = Offset(w * 0.5f, h * 0.35f))
                }
            }
        }
    }
}

@Composable
private fun MineAvatar(size: Dp) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier.size(size).clip(CircleShape).background(cs.primary),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(R.string.fv2_you),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = if (size >= 40.dp) 14.sp else 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = cs.onPrimary,
        )
    }
}
