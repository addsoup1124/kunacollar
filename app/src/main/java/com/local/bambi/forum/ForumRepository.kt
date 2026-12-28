package com.local.bambi.forum

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.local.bambi.data.LocalDay
import com.local.bambi.map.TaskTargetStore
import com.local.bambi.net.ApiPrefs
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import java.io.File
import java.util.Random

/**
 * 论坛唯一数据入口：SQLite 持久化、世界时钟、生成、互动、屏蔽、删除、搜索。
 *
 * 规则：
 * - 旧帖不裁剪、不重抽；只有用户显式隐藏/屏蔽/删除才不再展示（隐藏/屏蔽保留数据）。
 * - 打开/下拉都调用 advanceWorldTo(now)：按真实时间补上到期的新帖/新回复；
 *   不覆盖旧内容。单次有上限，超出游标快进。
 * - 新帖时间表（world.next_post_at）与每个帖子的回复时间表（posts.next_reply_at）独立。
 * - 本地生成先用方向包/片段库；API 生成后续走同一接口。
 */
object ForumRepository {

    private const val MAX_CATCHUP_POSTS = 30
    private const val MAX_CATCHUP_REPLIES = 60
    private const val MAX_REPLIES_PER_POST = 12
    private const val REPLY_ACTIVE_MS = 14L * 24 * 3600_000
    private const val POST_GAP_MIN_MS = 3 * 60_000L
    private const val POST_GAP_SPAN_MS = 42 * 60_000L
    private const val SEED_POSTS = 10
    private const val KEY_PREF_RESET = "preference_reset_at"
    private const val KEY_PERSONALIZATION = "personalization_enabled"
private const val KEY_API_MODE = "forum_api_mode"
private const val KEY_API_STATUS = "forum_api_status"

/** API 档也轮换体裁，别每篇都是同一种“开头+细节+收尾”的腔调。 */
private val API_FORMATS = listOf(
    "流水账：短句、分行，像随手记下来的",
    "清单式：用 1. 2. 3. 分条写清楚细节",
    "第三人称小作文：写她的事，像一小段文",
    "长一点的第一人称经历，分段写清过程",
)
    /**
     * API 调用预算（省钱）：
     * - 每次 advance（进论坛 / 下拉刷新）：新帖最多 2 次、回复（含留言回复）最多 2 次；
     * - 每天总量最多 30 次（按设备本地日，跨天清零）。超出预算的部分全部用本地模板生成。
     */
    private const val MAX_API_POST_CALLS = 2
    private const val MAX_API_REPLY_CALLS = 2
    private const val MAX_API_CALLS_PER_DAY = 30
    private const val KEY_API_DAY = "forum_api_day"
    private const val KEY_API_DAY_COUNT = "forum_api_day_count"

    @Volatile
    private var helper: ForumDbHelper? = null

    @Synchronized
    private fun helper(ctx: Context): ForumDbHelper =
        helper ?: ForumDbHelper(ctx.applicationContext).also { helper = it }

    @Synchronized
    fun invalidate() {
        helper = null
    }

    // ---------------- 读取 ----------------

    @Synchronized
    fun snapshot(ctx: Context): ForumSnapshot {
        val db = helper(ctx).readableDatabase
        return loadSnapshot(db)
    }

    /** 打开/进入论坛：先补算再读快照（缓存内容在补算失败时仍可被 UI 读取）。 */
    suspend fun open(ctx: Context, now: Long = System.currentTimeMillis()): ForumSnapshot {
        advanceWorldTo(ctx, now)
        return snapshot(ctx)
    }

    private val advanceLock = Mutex()

    /**
     * 推进论坛世界。远程 API 调用绝不能发生在 SQLite 写事务里：
     * 只把「初始化世界 / 刷新旧悬赏」放进一个短事务，后续每条写操作各自自动提交，
     * 这样 API 慢请求不会长时间占着数据库写锁；用独立锁串行化多次 advance，
     * 不阻塞 snapshot / 点赞 / 接取任务等其它仓库调用。API 生成直接 suspend 调用（不再 runBlocking）。
     */
    suspend fun advanceWorldTo(ctx: Context, now: Long = System.currentTimeMillis()): ForumAdvanceResult =
        advanceLock.withLock { advanceWorldToLocked(ctx, now) }

    private suspend fun advanceWorldToLocked(ctx: Context, now: Long): ForumAdvanceResult {
        val db = helper(ctx).writableDatabase
        val pack = ForumContentPackLoader.load(ctx)
        val rng = Random(System.nanoTime() xor now)
        var result = ForumAdvanceResult(0, 0)
        val world: ForumWorldRecord = run {
            db.beginTransaction()
            try {
                val w = ensureWorldLocked(db, pack, now, rng)
                // 老版本生成过一些“出门待五分钟”这类不含具体色情动作的悬赏任务：
                // 帖子与回复全部保留，只把它的任务附件换成当前文本库里同方向的具体任务。
                refreshVagueBountyTasks(db, pack, rng)
                db.setTransactionSuccessful()
                w
            } finally {
                db.endTransaction()
            }
        }
            var nextPostAt = world.nextPostAt
            val blocks = loadBlocks(db)
            val blockedChars = blocks.filter { it.kind == ForumBlockRecord.KIND_CHARACTER }.map { it.targetId }.toSet()
            val blockedDirs = blocks.filter { it.kind == ForumBlockRecord.KIND_DIRECTION }.map { it.targetId }.toSet()
            val characters = loadCharacters(db).filter { it.id !in blockedChars }
            val settings = settings(db)
            val personalization = settings[KEY_PERSONALIZATION] != "0"
            val apiMode = settings[KEY_API_MODE] == "1" && runCatching { ApiPrefs.ready(ctx) }.getOrDefault(false)
            val today = LocalDay.today()
            val usedDay = settings[KEY_API_DAY]?.toLongOrNull() ?: -1L
            val usedBefore = if (usedDay == today) (settings[KEY_API_DAY_COUNT]?.toIntOrNull() ?: 0) else 0
            val resetAt = settings[KEY_PREF_RESET]?.toLongOrNull() ?: 0L
            val signals = loadSignals(db, resetAt)
            val recentDirs = loadRecentDirections(db)
            val recentKinds = loadRecentKinds(db)
            var postsMade = 0
            var repliesMade = 0
            var skippedPosts = 0
            var skippedReplies = 0
            var apiPostLeft = MAX_API_POST_CALLS
            var apiReplyLeft = MAX_API_REPLY_CALLS
            var apiDailyLeft = (MAX_API_CALLS_PER_DAY - usedBefore).coerceAtLeast(0)
            var apiUsedNow = 0
            var apiBroken = false
            var apiAttempted = false
            fun apiForPost(): Boolean = apiMode && !apiBroken && apiPostLeft > 0 && apiDailyLeft > 0
            fun apiForReply(): Boolean = apiMode && !apiBroken && apiReplyLeft > 0 && apiDailyLeft > 0
            fun spendPost() { apiPostLeft--; apiDailyLeft--; apiUsedNow++ }
            fun spendReply() { apiReplyLeft--; apiDailyLeft--; apiUsedNow++ }
            val recentTitlesSnapshot = recentTitles(db)

            // A 流：新帖（独立时间表）
            while (nextPostAt <= now && postsMade < MAX_CATCHUP_POSTS) {
                if (characters.isEmpty()) break
                val dir = ForumPreferencePolicy.chooseDirection(
                    pack.directions, signals, recentDirs, blockedDirs, now, rng, resetAt, personalization,
                )
                if (dir == null) break
                val kind = ForumPreferencePolicy.chooseKind(dir, recentKinds, rng)
                val author = characters[rng.nextInt(characters.size)]
                val apiGen = if (apiForPost()) {
                    apiAttempted = true
                    val g = runCatching {
                        ForumApiGenerator.generatePost(
                            ctx, dir, kind, author, recentTitlesSnapshot,
                            formatHint = API_FORMATS[rng.nextInt(API_FORMATS.size)],
                        )
                    }.getOrNull()
                    if (g != null) {
                        spendPost()
                        g
                    } else {
                        apiBroken = true
                        null
                    }
                } else null
                val postId = insertGeneratedPost(db, pack, dir, kind, author, nextPostAt, rng, apiGen)
                if (postId == null) break
                recentDirs.add(0, dir.id)
                recentKinds.add(0, kind)
                postsMade++
                nextPostAt += nextPostGap(rng)
            }
            if (nextPostAt <= now) {
                while (nextPostAt <= now && skippedPosts < 1000) {
                    nextPostAt += nextPostGap(rng)
                    skippedPosts++
                }
            }

            // B 流：旧帖新回复（独立时间表；每个帖子自己的 next_reply_at）
            while (repliesMade < MAX_CATCHUP_REPLIES) {
                val due = dueReplyPosts(db, now)
                if (due.isEmpty()) break
                var progressed = false
                for (p in due) {
                    if (repliesMade >= MAX_CATCHUP_REPLIES) break
                    val t = p.nextReplyAt ?: continue
                    if (isPostBlocked(p, blocks)) {
                        db.update("posts", ContentValues().apply { putNull("next_reply_at") }, "id=?", arrayOf(p.id))
                        progressed = true
                        continue
                    }
                    val chars = characters.filter { it.id !in blockedChars }
                    if (chars.isEmpty()) break
                    val author = ForumReplyPolicy.pickAuthor(chars, p.authorId, lastCommentAuthorId(db, p.id), rng)
                    if (author == null) {
                        db.update("posts", ContentValues().apply { putNull("next_reply_at") }, "id=?", arrayOf(p.id))
                        progressed = true
                        continue
                    }
                    val dir = p.directionId?.let { pack.byId[it] }
                    val apiText = if (apiForReply()) {
                        apiAttempted = true
                        val t = runCatching {
                            ForumApiGenerator.generateReply(ctx, dir, p.title, p.body, author, null)
                        }.getOrNull()
                        if (!t.isNullOrBlank()) {
                            spendReply()
                            t
                        } else {
                            apiBroken = true
                            null
                        }
                    } else null
                    val text = apiText ?: ForumLocalGenerator.reply(pack, dir, rng)
                    insertReply(db, p.id, author.id, false, text, t)
                    val newCount = p.replyCount + 1
                    val nextAt = if (newCount >= MAX_REPLIES_PER_POST || t > p.createdAt + REPLY_ACTIVE_MS) {
                        null
                    } else {
                        t + replyGap(rng, newCount)
                    }
                    db.update(
                        "posts",
                        ContentValues().apply {
                            put("reply_count", newCount)
                            put("last_reply_at", t)
                            if (nextAt == null) putNull("next_reply_at") else put("next_reply_at", nextAt)
                        },
                        "id=?", arrayOf(p.id),
                    )
                    repliesMade++
                    progressed = true
                }
                if (!progressed) break
            }
            // 回复补算预算用完仍有到期事件：快进其时间，避免下次继续堆积
            if (repliesMade >= MAX_CATCHUP_REPLIES) {
                val remaining = dueReplyPosts(db, now)
                for (p in remaining) {
                    val next = now + replyGap(rng, p.replyCount)
                    db.update(
                        "posts",
                        ContentValues().apply { put("next_reply_at", next) },
                        "id=?", arrayOf(p.id),
                    )
                    skippedReplies++
                }
            }

            // 用户留言的延迟回复任务：到期才回复，并明确挂在被回复的那条留言下面。
            var jobsMade = 0
            while (jobsMade < 12) {
                val jobs = dueReplyJobs(db, now)
                if (jobs.isEmpty()) break
                var progressed = false
                for (job in jobs) {
                    if (jobsMade >= 12) break
                    val post = postRow(db, job.postId)
                    val userText = userCommentText(db, job.userCommentId)
                    if (post == null || userText == null || isPostBlocked(post, blocks)) {
                        db.delete("reply_jobs", "id = ?", arrayOf(job.id.toString()))
                        progressed = true
                        continue
                    }
                    val chars = characters.filter { it.id !in blockedChars }
                    val target = job.targetAuthorId?.let { id -> chars.firstOrNull { it.id == id } }
                    val author = target ?: ForumReplyPolicy.pickAuthor(
                        chars, post.authorId, lastCommentAuthorId(db, post.id), rng,
                    )
                    if (author == null) {
                        db.delete("reply_jobs", "id = ?", arrayOf(job.id.toString()))
                        progressed = true
                        continue
                    }
                    val dir = post.directionId?.let { pack.byId[it] }
                    val apiText = if (apiForReply()) {
                        apiAttempted = true
                        val t = runCatching {
                            ForumApiGenerator.generateReply(ctx, dir, post.title, post.body, author, userText)
                        }.getOrNull()
                        if (!t.isNullOrBlank()) {
                            spendReply()
                            t
                        } else {
                            apiBroken = true
                            null
                        }
                    } else null
                    val text = apiText ?: ForumLocalGenerator.replyToUserComment(pack, dir, post.title, rng, userText)
                    val at = job.dueAt
                    insertReply(db, post.id, author.id, false, text, at, replyToCommentId = job.userCommentId)
                    db.execSQL(
                        "UPDATE posts SET reply_count = reply_count + 1, last_reply_at = MAX(COALESCE(last_reply_at, 0), ?) WHERE id = ?",
                        arrayOf<Any>(at, post.id),
                    )
                    db.delete("reply_jobs", "id = ?", arrayOf(job.id.toString()))
                    jobsMade++
                    progressed = true
                }
                if (!progressed) break
            }

            val wv = ContentValues().apply {
                put("next_post_at", nextPostAt)
                put("last_advance_at", now)
            }
            db.update("world", wv, "id=?", arrayOf(world.id))
            if (apiMode && apiAttempted) {
                db.insertWithOnConflict(
                    "settings", null,
                    ContentValues().apply {
                        put("key", KEY_API_STATUS)
                        put("value", if (apiBroken) "failed" else "ok")
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            if (apiUsedNow > 0) {
                db.insertWithOnConflict(
                    "settings", null,
                    ContentValues().apply { put("key", KEY_API_DAY); put("value", today.toString()) },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                db.insertWithOnConflict(
                    "settings", null,
                    ContentValues().apply { put("key", KEY_API_DAY_COUNT); put("value", (usedBefore + apiUsedNow).toString()) },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
        result = ForumAdvanceResult(postsMade, repliesMade, skippedPosts, skippedReplies)
        return result
    }

    private fun ensureWorldLocked(db: SQLiteDatabase, pack: ForumContentPack, now: Long, rng: Random): ForumWorldRecord {
        loadWorld(db)?.let { return it }
        val chars = makeCharacters(rng, now)
        for (c in chars) insertCharacter(db, c)
        val active = chars
        val dirs = pack.directions
        val recentDirs = ArrayList<String>()
        val recentKinds = ArrayList<ForumKind>()
        var cursor = now - 5 * 60_000L
        val newestSeedAt = cursor
        repeat(SEED_POSTS) { i ->
            val dir = ForumPreferencePolicy.chooseDirection(
                dirs, emptyList(), recentDirs, emptySet(), now, rng, 0L, false,
            ) ?: return@repeat
            val kind = ForumPreferencePolicy.chooseKind(dir, recentKinds, rng)
            val author = active[rng.nextInt(active.size)]
            insertGeneratedPost(db, pack, dir, kind, author, cursor, rng)
            recentDirs.add(0, dir.id)
            recentKinds.add(0, kind)
            cursor -= 45 * 60_000L + rng.nextInt(4 * 60) * 60_000L
        }
        // ensureWorld 的插入从新到旧；id 与时间戳不依赖插入顺序
        val world = ForumWorldRecord(
            id = "w_$now",
            createdAt = now,
            seededAt = now,
            nextPostAt = newestSeedAt + nextPostGap(rng),
            lastAdvanceAt = now,
        )
        db.insertOrThrow(
            "world", null,
            ContentValues().apply {
                put("id", world.id)
                put("created_at", world.createdAt)
                put("seeded_at", world.seededAt)
                put("next_post_at", world.nextPostAt)
                put("last_advance_at", world.lastAdvanceAt)
            },
        )
        return world
    }

    private fun refreshVagueBountyTasks(db: SQLiteDatabase, pack: ForumContentPack, rng: Random) {
        val rows = ArrayList<Triple<String, String, String>>()
        db.rawQuery("SELECT id, direction_id, bounty_title FROM posts WHERE kind = 'bounty'", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val dirId = if (c.isNull(1)) "" else c.getString(1)
                val bt = if (c.isNull(2)) "" else c.getString(2)
                rows.add(Triple(id, dirId, bt))
            }
        }
        for ((id, dirId, oldTitle) in rows) {
            val dir = pack.byId[dirId] ?: continue
            if (dir.tasks.isEmpty()) continue
            val matched = dir.tasks.indexOf(oldTitle).takeIf { it >= 0 && ForumTaskRules.isConcrete(oldTitle) }
            if (matched != null) {
                // 命中任务池原文：按 taskSpecs 补齐/刷新元数据。
                val task = dir.tasks[matched]
                val meta = dir.taskSpecs.getOrNull(matched)
                val outdoor = meta?.outdoor ?: (dir.id == "public_exposure")
                val spec = ForumTaskSpec(
                    instruction = task,
                    placeMode = if (outdoor) "outdoor" else "none",
                    minutes = meta?.minutes,
                    indoor = !outdoor,
                    intensity = (meta?.intensity ?: dir.intensity).coerceIn(1, 5),
                    proofKind = meta?.proof ?: "photo",
                    placeType = meta?.placeType ?: if (outdoor) "point" else "none",
                    radiusM = meta?.radiusM ?: if (outdoor) 60 else 0,
                    poiCategories = ForumTaskRules.inferPoiCategories(task, dir.id),
                )
                db.update(
                    "posts",
                    ContentValues().apply {
                        put("bounty_title", task)
                        put("task_json", taskJson(spec))
                    },
                    "id = ?", arrayOf(id),
                )
            } else if (!ForumTaskRules.isConcrete(oldTitle)) {
                // 旧空话任务：随机换一条当前任务池里具体的任务。
                val idx = rng.nextInt(dir.tasks.size)
                val task = dir.tasks[idx]
                val meta = dir.taskSpecs.getOrNull(idx)
                val outdoor = meta?.outdoor ?: (dir.id == "public_exposure")
                val spec = ForumTaskSpec(
                    instruction = task,
                    placeMode = if (outdoor) "outdoor" else "none",
                    minutes = meta?.minutes,
                    indoor = !outdoor,
                    intensity = (meta?.intensity ?: dir.intensity).coerceIn(1, 5),
                    proofKind = meta?.proof ?: "photo",
                    placeType = meta?.placeType ?: if (outdoor) "point" else "none",
                    radiusM = meta?.radiusM ?: if (outdoor) 60 else 0,
                    poiCategories = ForumTaskRules.inferPoiCategories(task, dir.id),
                )
                db.update(
                    "posts",
                    ContentValues().apply {
                        put("bounty_title", task)
                        put("task_json", taskJson(spec))
                    },
                    "id = ?", arrayOf(id),
                )
            } else {
                // 已经具体、但不是任务池原文的（API 生成 / 旧版改过措辞 / 已接取）：
                // 保留任务原文，只按文字补全元数据。不能每次刷新都重掷成另一条任务，
                // 否则已接取任务在地图上的要求、时长、地点会被悄悄改掉。
                val outdoor = ForumTaskRules.inferOutdoor(oldTitle, dir.id)
                val placeType = ForumTaskRules.inferPlaceType(oldTitle, dir.id)
                val spec = ForumTaskSpec(
                    instruction = oldTitle,
                    placeMode = if (outdoor) "outdoor" else "none",
                    minutes = ForumTaskRules.minutesFromText(oldTitle),
                    indoor = !outdoor,
                    intensity = dir.intensity.coerceIn(1, 5),
                    proofKind = "photo",
                    placeType = placeType,
                    radiusM = ForumTaskRules.radiusFor(placeType),
                    poiCategories = ForumTaskRules.inferPoiCategories(oldTitle, dir.id),
                )
                db.update(
                    "posts",
                    ContentValues().apply { put("task_json", taskJson(spec)) },
                    "id = ?", arrayOf(id),
                )
            }
        }
    }

    private fun insertGeneratedPost(
        db: SQLiteDatabase,
        pack: ForumContentPack,
        dir: ForumDirection,
        kind: ForumKind,
        author: ForumCharacter,
        at: Long,
        rng: Random,
        preGen: GeneratedForumPost? = null,
    ): String? {
        val gen = preGen ?: ForumLocalGenerator.post(pack, dir, kind, rng)
        val id = "fp_${at}_${rng.nextInt(1_000_000)}"
        val likeCount = seedLikeCount(rng)
        val replyAt = at + initialReplyGap(rng)
        val cv = ContentValues().apply {
            put("id", id)
            put("author_id", author.id)
            put("kind", kind.key)
            put("direction_id", gen.directionId)
            put("element_ids", JSONArray(gen.elementIds).toString())
            put("title", gen.title)
            put("body", gen.body)
            put("tag", gen.tags.joinToString(" "))
            put("created_at", at)
            put("updated_at", at)
            put("like_count", likeCount)
            put("reply_count", 0)
            put("next_reply_at", replyAt)
            put("bounty_title", gen.bountyTitle)
            put("task_json", gen.task?.let { taskJson(it) })
        }
        return runCatching { db.insertOrThrow("posts", null, cv); id }.getOrNull()
    }

    private fun insertReply(
        db: SQLiteDatabase,
        postId: String,
        authorId: String?,
        isSelf: Boolean,
        text: String,
        at: Long,
        replyToCommentId: String? = null,
    ): String {
        val id = "fc_${at}_${Math.abs((postId + text).hashCode()) % 1_000_000}_${System.nanoTime() % 100000}"
        val cv = ContentValues().apply {
            put("id", id)
            put("post_id", postId)
            if (authorId == null) putNull("author_id") else put("author_id", authorId)
            put("is_self", if (isSelf) 1 else 0)
            put("text", text)
            put("created_at", at)
            if (replyToCommentId == null) putNull("reply_to_comment_id") else put("reply_to_comment_id", replyToCommentId)
            put("state", "ready")
        }
        db.insertOrThrow("comments", null, cv)
        return id
    }

    // ---------------- 互动 ----------------

    @Synchronized
    fun toggleLike(ctx: Context, postId: String, now: Long = System.currentTimeMillis()): Boolean {
        val db = helper(ctx).writableDatabase
        db.beginTransaction()
        try {
            val cur = interaction(db, postId)
            val liked = cur?.first ?: false
            ensureInteractionRow(db, postId, now)
            db.update("interactions", ContentValues().apply { put("liked", if (liked) 0 else 1); put("updated_at", now) }, "post_id=?", arrayOf(postId))
            val delta = if (liked) -1 else 1
            db.execSQL("UPDATE posts SET like_count = MAX(0, like_count + ?) WHERE id = ?", arrayOf<Any>(delta, postId))
            db.setTransactionSuccessful()
            return !liked
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun toggleBookmark(ctx: Context, postId: String, now: Long = System.currentTimeMillis()): Boolean {
        val db = helper(ctx).writableDatabase
        db.beginTransaction()
        try {
            val cur = interaction(db, postId)
            val bookmarked = cur?.second ?: false
            ensureInteractionRow(db, postId, now)
            db.update("interactions", ContentValues().apply { put("bookmarked", if (bookmarked) 0 else 1); put("updated_at", now) }, "post_id=?", arrayOf(postId))
            db.setTransactionSuccessful()
            return !bookmarked
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun acceptBounty(ctx: Context, postId: String, now: Long = System.currentTimeMillis()) {
        val db = helper(ctx).writableDatabase
        ensureInteractionRow(db, postId, now)
        db.update(
            "interactions",
            ContentValues().apply { put("accepted", 1); put("completed", 0); put("completed_at", 0); put("abandoned", 0); put("abandoned_at", 0); put("accepted_at", now); put("updated_at", now) },
            "post_id = ? AND accepted = 0", arrayOf(postId),
        )
        // 重新接取从新的轨迹开始；已完成任务的历史轨迹不受此影响（这里只会在 accepted=0 时运行）。
        db.delete("task_track", "post_id = ?", arrayOf(postId))
        // 接取（或重新接取）时清掉旧的任务落点，下一次打开地图时按当前位置重新匹配。
        TaskTargetStore.clear(ctx, postId)
    }

    /** 手动把已接取的任务标记为完成；未接取的帖子不会被标记，返回是否真的改了状态。 */
    @Synchronized
    fun completeBounty(ctx: Context, postId: String, now: Long = System.currentTimeMillis()): Boolean {
        val db = helper(ctx).writableDatabase
        val n = db.update(
            "interactions",
            ContentValues().apply { put("completed", 1); put("completed_at", now); put("updated_at", now) },
            "post_id = ? AND accepted = 1 AND abandoned = 0", arrayOf(postId),
        )
        return n > 0
    }

    /** 放弃（失败结局）：已接取且未完成/未放弃的任务才能放弃；过程数据保留供回顾，仅不再算进行中。 */
    @Synchronized
    fun abandonBounty(ctx: Context, postId: String, now: Long = System.currentTimeMillis()): Boolean {
        val db = helper(ctx).writableDatabase
        val n = db.update(
            "interactions",
            ContentValues().apply { put("abandoned", 1); put("abandoned_at", now); put("updated_at", now) },
            "post_id = ? AND accepted = 1 AND completed = 0 AND abandoned = 0", arrayOf(postId),
        )
        return n > 0
    }

    /** 地图卡拍照/录像交任务：记录凭证并把任务标记完成。 */
    @Synchronized
    fun submitTaskProof(
        ctx: Context,
        postId: String,
        proofKind: String,
        proofPath: String,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val db = helper(ctx).writableDatabase
        val n = db.update(
            "interactions",
            ContentValues().apply {
                put("proof_kind", proofKind)
                put("proof_path", proofPath)
                put("proof_at", now)
                put("completed", 1)
                put("completed_at", now)
                put("updated_at", now)
            },
            "post_id = ? AND accepted = 1 AND abandoned = 0", arrayOf(postId),
        )
        return n > 0
    }

    @Synchronized
    fun taskTimer(ctx: Context, postId: String): ForumTaskTimer {
        val db = helper(ctx).readableDatabase
        db.rawQuery(
            "SELECT timer_accum_ms, timer_since, timer_last_seen FROM interactions WHERE post_id = ?",
            arrayOf(postId),
        ).use { c ->
            return if (c.moveToFirst()) ForumTaskTimer(c.getLong(0), c.getLong(1), c.getLong(2)) else ForumTaskTimer()
        }
    }

    /** 任务回顾：接取/完成时间、范围内累计时长、凭证照片路径。没有互动记录时返回 null。 */
    @Synchronized
    fun taskHistory(ctx: Context, postId: String): TaskHistory? {
        val db = helper(ctx).readableDatabase
        db.rawQuery(
            "SELECT accepted_at, completed_at, abandoned_at, timer_accum_ms, proof_kind, proof_path, proof_at FROM interactions WHERE post_id = ?",
            arrayOf(postId),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return TaskHistory(
                acceptedAt = c.getLong(0), completedAt = c.getLong(1), abandonedAt = c.getLong(2),
                timerAccumMs = c.getLong(3),
                proofKind = c.getString(4), proofPath = c.getString(5), proofAt = c.getLong(6),
            )
        }
    }

    /** 追加一个任务移动轨迹点（地图页前台采样）；同毫秒冲突时替换。 */
    @Synchronized
    fun appendTaskTrack(ctx: Context, postId: String, lat: Double, lon: Double, ts: Long) {
        runCatching {
            val db = helper(ctx).writableDatabase
            db.insertWithOnConflict(
                "task_track", null,
                ContentValues().apply { put("post_id", postId); put("ts", ts); put("lat", lat); put("lon", lon) },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    /** 某个任务的全部轨迹点（按时间升序）；任务删除/清空论坛时一并删除。 */
    @Synchronized
    fun taskTrack(ctx: Context, postId: String): List<TaskTrackPoint> {
        val out = ArrayList<TaskTrackPoint>()
        runCatching {
            helper(ctx).readableDatabase.rawQuery(
                "SELECT lat, lon, ts FROM task_track WHERE post_id = ? ORDER BY ts ASC", arrayOf(postId),
            ).use { c ->
                while (c.moveToNext()) out.add(TaskTrackPoint(c.getDouble(0), c.getDouble(1), c.getLong(2)))
            }
        }
        return out
    }

    /**
     * 后台计时：只要这次定位看到用户在范围内，就记下进入时刻；离开范围时把
     * [timer_since, timer_last_seen] 累加进累计值。App 被杀/切后台时 timer_since 留在库里，
     * 回来时如果仍在范围内（或定位还没回来），这段时间继续算。
     */
    @Synchronized
    fun syncTaskPresence(ctx: Context, postId: String, inRange: Boolean, now: Long): ForumTaskTimer {
        val db = helper(ctx).writableDatabase
        db.beginTransaction()
        try {
            ensureInteractionRow(db, postId, now)
            var accum = 0L
            var since = 0L
            var lastSeen = 0L
            db.rawQuery(
                "SELECT timer_accum_ms, timer_since, timer_last_seen FROM interactions WHERE post_id = ?",
                arrayOf(postId),
            ).use { c ->
                if (c.moveToFirst()) {
                    accum = c.getLong(0); since = c.getLong(1); lastSeen = c.getLong(2)
                }
            }
            if (inRange) {
                if (since <= 0L) since = now
                lastSeen = now
            } else if (since > 0L) {
                accum += (lastSeen.coerceAtLeast(since) - since).coerceAtLeast(0L)
                since = 0L
            }
            db.update(
                "interactions",
                ContentValues().apply {
                    put("timer_accum_ms", accum)
                    put("timer_since", since)
                    put("timer_last_seen", lastSeen)
                },
                "post_id = ?", arrayOf(postId),
            )
            db.setTransactionSuccessful()
            return ForumTaskTimer(accum, since, lastSeen)
        } finally {
            db.endTransaction()
        }
    }

    /** 地图页：全部已接取且未被屏蔽的悬赏，最新接取的排在前面。 */
    @Synchronized
    fun acceptedTasks(ctx: Context): List<AcceptedForumTask> {
        val db = helper(ctx).readableDatabase
        val snap = loadSnapshot(db)
        val acceptedAt = HashMap<String, Long>()
        db.rawQuery("SELECT post_id, accepted_at FROM interactions WHERE accepted = 1", null).use { c ->
            while (c.moveToNext()) acceptedAt[c.getString(0)] = c.getLong(1)
        }
        // 兜底清理：保留所有仍存在的已接取任务目标（含已完成，供用户回顾地点）；已删除/清空的任务才清掉。
        TaskTargetStore.prune(ctx, acceptedAt.keys)
        val names = runCatching { ForumContentPackLoader.load(ctx).directions.associate { it.id to it.name } }
            .getOrDefault(emptyMap())
        return snap.posts.asSequence()
            .filter { it.kind == ForumKind.BOUNTY && it.bountyAccepted && !it.bountyCompleted && !it.bountyAbandoned && !it.isHiddenBy(snap) }
            .map { p ->
                AcceptedForumTask(
                    postId = p.id, title = p.title, body = p.body,
                    bountyTitle = p.bountyTitle?.takeIf { it.isNotBlank() },
                    tags = p.tag?.split(Regex("\\s+"))?.filter { it.isNotBlank() } ?: emptyList(),
                    directionId = p.directionId,
                    directionName = p.directionId?.let { names[it] },
                    task = p.task, createdAt = p.createdAt,
                    acceptedAt = acceptedAt[p.id] ?: 0L,
                )
            }
            .sortedWith(compareByDescending<AcceptedForumTask> { it.acceptedAt }.thenByDescending { it.createdAt })
            .toList()
    }

    @Synchronized
    fun addUserComment(
        ctx: Context,
        postId: String,
        text: String,
        now: Long = System.currentTimeMillis(),
        targetAuthorId: String? = null,
        replyToCommentId: String? = null,
    ): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val db = helper(ctx).writableDatabase
        db.beginTransaction()
        try {
            postRow(db, postId) ?: return false
            // 如果用户是点某条留言的"回复"，把引用关系也记下来，界面上会显示"回复 某人：…"。
            val userCommentId = insertReply(db, postId, null, true, clean, now, replyToCommentId = replyToCommentId)
            db.execSQL("UPDATE posts SET reply_count = reply_count + 1, last_reply_at = ? WHERE id = ?", arrayOf<Any>(now, postId))
            // 不再"发一条就同步造一条 NPC 留言"：只给部分留言安排一个稍后到期的回复任务。
            // 回复某条留言（点名）时，如果这次有人接话，一定是那个角色；但接不接话仍然看概率。
            val chars = loadCharacters(db).filter { !isBlocked(db, ForumBlockRecord.KIND_CHARACTER, it.id) }
            val target = targetAuthorId?.let { id -> chars.firstOrNull { it.id == id } }
            val rng = Random()
            val due = ForumReplyPolicy.nextUserReplyDelay(target != null, rng)?.let { now + it }
            if (due != null) {
                db.insertOrThrow(
                    "reply_jobs", null,
                    ContentValues().apply {
                        put("post_id", postId)
                        put("user_comment_id", userCommentId)
                        if (target == null) putNull("target_author_id") else put("target_author_id", target.id)
                        put("due_at", due)
                        put("created_at", now)
                    },
                )
            }
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun deleteComment(ctx: Context, commentId: String): Boolean {
        val db = helper(ctx).writableDatabase
        db.beginTransaction()
        try {
            var postId: String? = null
            db.rawQuery("SELECT post_id FROM comments WHERE id = ? AND is_self = 1", arrayOf(commentId)).use { c ->
                if (c.moveToFirst()) postId = c.getString(0)
            }
            val pid = postId ?: return false
            db.delete("comments", "id = ? AND is_self = 1", arrayOf(commentId))
            db.delete("reply_jobs", "user_comment_id = ?", arrayOf(commentId))
            db.execSQL("UPDATE posts SET reply_count = MAX(0, reply_count - 1) WHERE id = ?", arrayOf<Any>(pid))
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    // ---------------- 屏蔽 / 隐藏 / 删除 ----------------

    @Synchronized
    fun addBlock(ctx: Context, kind: String, targetId: String, now: Long = System.currentTimeMillis()) {
        val db = helper(ctx).writableDatabase
        db.insertWithOnConflict(
            "blocks", null,
            ContentValues().apply { put("kind", kind); put("target_id", targetId); put("created_at", now) },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    @Synchronized
    fun removeBlock(ctx: Context, kind: String, targetId: String) {
        helper(ctx).writableDatabase.delete("blocks", "kind = ? AND target_id = ?", arrayOf(kind, targetId))
    }

    @Synchronized
    fun deletePost(ctx: Context, postId: String) {
        val proofs = proofFilePaths(ctx, postId)
        val db = helper(ctx).writableDatabase
        db.beginTransaction()
        try {
            db.delete("comments", "post_id = ?", arrayOf(postId))
            db.delete("reply_jobs", "post_id = ?", arrayOf(postId))
            db.delete("interactions", "post_id = ?", arrayOf(postId))
            db.delete("task_track", "post_id = ?", arrayOf(postId))
            db.delete("blocks", "kind = ? AND target_id = ?", arrayOf(ForumBlockRecord.KIND_POST, postId))
            db.delete("posts", "id = ?", arrayOf(postId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        deleteProofFiles(ctx, proofs)
        TaskTargetStore.clear(ctx, postId)
    }

    @Synchronized
    fun deletePosts(ctx: Context, postIds: Collection<String>) {
        val proofs = postIds.flatMap { proofFilePaths(ctx, it) }
        val db = helper(ctx).writableDatabase
        db.beginTransaction()
        try {
            for (id in postIds) {
                db.delete("comments", "post_id = ?", arrayOf(id))
                db.delete("reply_jobs", "post_id = ?", arrayOf(id))
                db.delete("interactions", "post_id = ?", arrayOf(id))
                db.delete("task_track", "post_id = ?", arrayOf(id))
                db.delete("blocks", "kind = ? AND target_id = ?", arrayOf(ForumBlockRecord.KIND_POST, id))
                db.delete("posts", "id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        deleteProofFiles(ctx, proofs)
        postIds.forEach { TaskTargetStore.clear(ctx, it) }
    }

    @Synchronized
    fun clearForum(ctx: Context) {
        val proofs = allProofFilePaths(ctx)
        val db = helper(ctx).writableDatabase
        db.beginTransaction()
        try {
            db.delete("comments", null, null)
            db.delete("reply_jobs", null, null)
            db.delete("interactions", null, null)
            db.delete("task_track", null, null)
            db.delete("blocks", null, null)
            db.delete("posts", null, null)
            db.delete("characters", null, null)
            db.delete("world", null, null)
            db.delete("settings", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        deleteProofFiles(ctx, proofs)
        TaskTargetStore.clearAll(ctx)
    }

    /** 删帖时一并清掉该帖留存的凭证照片路径（只查路径，不动别的数据）。 */
    private fun proofFilePaths(ctx: Context, postId: String): List<String> {
        val out = ArrayList<String>()
        runCatching {
            helper(ctx).readableDatabase.rawQuery(
                "SELECT proof_path FROM interactions WHERE post_id = ?", arrayOf(postId),
            ).use { c ->
                while (c.moveToNext()) {
                    val p = if (c.isNull(0)) "" else c.getString(0)
                    if (p.isNotBlank()) out.add(p)
                }
            }
        }
        return out
    }

    private fun allProofFilePaths(ctx: Context): List<String> {
        val out = ArrayList<String>()
        runCatching {
            helper(ctx).readableDatabase.rawQuery(
                "SELECT proof_path FROM interactions WHERE proof_path IS NOT NULL AND proof_path != ''", null,
            ).use { c ->
                while (c.moveToNext()) {
                    val p = if (c.isNull(0)) "" else c.getString(0)
                    if (p.isNotBlank()) out.add(p)
                }
            }
        }
        return out
    }

    /** 只删除 forum_proofs 目录内的文件，避免异常路径把别处的文件删掉。 */
    private fun deleteProofFiles(ctx: Context, paths: List<String>) {
        if (paths.isEmpty()) return
        val dir = File(ctx.filesDir, "forum_proofs").absolutePath
        for (p in paths) {
            runCatching {
                val f = File(p)
                if (f.parentFile?.absolutePath == dir) f.delete()
            }
        }
    }

    // ---------------- 偏好 ----------------

    @Synchronized
    fun resetPreferences(ctx: Context, now: Long = System.currentTimeMillis()) {
        helper(ctx).writableDatabase.insertWithOnConflict(
            "settings", null,
            ContentValues().apply { put("key", KEY_PREF_RESET); put("value", now.toString()) },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    @Synchronized
    fun setPersonalizationEnabled(ctx: Context, enabled: Boolean) {
        helper(ctx).writableDatabase.insertWithOnConflict(
            "settings", null,
            ContentValues().apply { put("key", KEY_PERSONALIZATION); put("value", if (enabled) "1" else "0") },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    @Synchronized
    fun personalizationEnabled(ctx: Context): Boolean =
        settings(helper(ctx).readableDatabase)[KEY_PERSONALIZATION] != "0"

    @Synchronized
    fun apiGenerationEnabled(ctx: Context): Boolean =
        settings(helper(ctx).readableDatabase)[KEY_API_MODE] == "1"

    /** 上一次 API 档实际调用生成的结果：ok / failed / 空（还没调用过）。 */
    @Synchronized
    fun apiLastStatus(ctx: Context): String =
        settings(helper(ctx).readableDatabase)[KEY_API_STATUS].orEmpty()

    /** 今天（本地日）已经用掉的 API 调用次数；跨天自动归零。 */
    @Synchronized
    fun apiUsedToday(ctx: Context): Int {
        val s = settings(helper(ctx).readableDatabase)
        val today = LocalDay.today()
        val day = s[KEY_API_DAY]?.toLongOrNull() ?: -1L
        return if (day == today) (s[KEY_API_DAY_COUNT]?.toIntOrNull() ?: 0) else 0
    }

    /** 每日 API 调用上限（界面展示用）。 */
    const val API_DAILY_LIMIT = MAX_API_CALLS_PER_DAY

    @Synchronized
    fun setApiGenerationEnabled(ctx: Context, enabled: Boolean) {
        helper(ctx).writableDatabase.insertWithOnConflict(
            "settings", null,
            ContentValues().apply { put("key", KEY_API_MODE); put("value", if (enabled) "1" else "0") },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    @Synchronized
    fun search(
        ctx: Context,
        query: String,
        kind: ForumKind? = null,
        directionId: String? = null,
        authorId: String? = null,
        includeHidden: Boolean = false,
    ): List<ForumPostRecord> {
        val snap = snapshot(ctx)
        val names = runCatching { ForumContentPackLoader.load(ctx).directions.associate { it.id to it.name } }
            .getOrDefault(emptyMap())
        return ForumSearch.filter(snap, query, kind, directionId, authorId, includeHidden, names)
    }

    // ---------------- 快照装载 ----------------

    private data class RawPost(
        val id: String,
        val authorId: String,
        val kind: ForumKind,
        val directionId: String?,
        val elementIds: List<String>,
        val title: String,
        val body: String,
        val tag: String?,
        val createdAt: Long,
        val updatedAt: Long,
        val likeCount: Int,
        val replyCount: Int,
        val nextReplyAt: Long?,
        val lastReplyAt: Long?,
        val bountyTitle: String?,
        val task: ForumTaskSpec?,
    )

    private data class ReplyJob(
        val id: Long,
        val postId: String,
        val userCommentId: String,
        val targetAuthorId: String?,
        val dueAt: Long,
    )

    private fun loadSnapshot(db: SQLiteDatabase): ForumSnapshot {
        val world = loadWorld(db)
        val chars = loadCharacters(db).associateBy { it.id }
        val blocks = loadBlocks(db)
        val interactions = HashMap<String, InteractionRow>()
        db.rawQuery("SELECT post_id, liked, bookmarked, accepted, completed, abandoned FROM interactions", null).use { c ->
            while (c.moveToNext()) {
                interactions[c.getString(0)] = InteractionRow(
                    liked = c.getInt(1) == 1,
                    bookmarked = c.getInt(2) == 1,
                    accepted = c.getInt(3) == 1,
                    completed = c.getInt(4) == 1,
                    abandoned = c.getInt(5) == 1,
                )
            }
        }
        val blockedChar = blocks.filter { it.kind == ForumBlockRecord.KIND_CHARACTER }.map { it.targetId }.toSet()
        val commentsRaw = HashMap<String, MutableList<ForumCommentRecord>>()
        db.rawQuery("SELECT id, post_id, author_id, is_self, text, created_at, state, reply_to_comment_id FROM comments ORDER BY created_at ASC", null).use { c ->
            while (c.moveToNext()) {
                val rec = ForumCommentRecord(
                    id = c.getString(0),
                    postId = c.getString(1),
                    authorId = if (c.isNull(2)) null else c.getString(2),
                    isSelf = c.getInt(3) == 1,
                    text = c.getString(4),
                    createdAt = c.getLong(5),
                    state = c.getString(6),
                    replyToCommentId = if (c.isNull(7)) null else c.getString(7),
                )
                if (!rec.isSelf && rec.authorId != null && rec.authorId in blockedChar) continue
                commentsRaw.getOrPut(rec.postId) { ArrayList() }.add(rec)
            }
        }
        val posts = ArrayList<ForumPostRecord>()
        db.rawQuery("SELECT ${POST_COLUMNS} FROM posts ORDER BY created_at DESC", null).use { c ->
            while (c.moveToNext()) {
                val p = readPost(c)
                val inter = interactions[p.id]
                val allComments = commentsRaw[p.id] ?: emptyList()
                val visibleCount = allComments.count { it.state == "ready" }
                val hidden = blocks.any {
                    (it.kind == ForumBlockRecord.KIND_POST && it.targetId == p.id) ||
                        (it.kind == ForumBlockRecord.KIND_CHARACTER && it.targetId == p.authorId) ||
                        (it.kind == ForumBlockRecord.KIND_DIRECTION && (it.targetId == p.directionId || it.targetId in p.elementIds))
                }
                posts.add(
                    ForumPostRecord(
                        id = p.id, authorId = p.authorId, kind = p.kind, directionId = p.directionId,
                        elementIds = p.elementIds, title = p.title, body = p.body, tag = p.tag,
                        createdAt = p.createdAt, updatedAt = p.updatedAt, likeCount = p.likeCount,
                        replyCount = visibleCount,
                        nextReplyAt = p.nextReplyAt, lastReplyAt = p.lastReplyAt,
                        bountyTitle = p.bountyTitle, task = p.task,
                        liked = inter?.liked ?: false,
                        bookmarked = inter?.bookmarked ?: false,
            bountyAccepted = inter?.accepted ?: false,
            bountyCompleted = inter?.completed ?: false,
            bountyAbandoned = inter?.abandoned ?: false,
                        hidden = hidden,
                    )
                )
            }
        }
        return ForumSnapshot(world, chars, posts, commentsRaw, blocks, System.currentTimeMillis())
    }

    private const val POST_COLUMNS =
        "id, author_id, kind, direction_id, element_ids, title, body, tag, created_at, updated_at, like_count, reply_count, next_reply_at, last_reply_at, bounty_title, task_json"

    private fun readPost(c: Cursor): RawPost = RawPost(
        id = c.getString(0),
        authorId = c.getString(1),
        kind = ForumKind.fromKey(c.getString(2)),
        directionId = if (c.isNull(3)) null else c.getString(3),
        elementIds = parseStringArray(if (c.isNull(4)) "[]" else c.getString(4)),
        title = c.getString(5),
        body = c.getString(6),
        tag = if (c.isNull(7)) null else c.getString(7),
        createdAt = c.getLong(8),
        updatedAt = c.getLong(9),
        likeCount = c.getInt(10),
        replyCount = c.getInt(11),
        nextReplyAt = if (c.isNull(12)) null else c.getLong(12),
        lastReplyAt = if (c.isNull(13)) null else c.getLong(13),
        bountyTitle = if (c.isNull(14)) null else c.getString(14),
        task = if (c.isNull(15)) null else taskFromJson(c.getString(15)),
    )

    private fun postRow(db: SQLiteDatabase, id: String): RawPost? {
        db.rawQuery("SELECT $POST_COLUMNS FROM posts WHERE id = ?", arrayOf(id)).use { c ->
            return if (c.moveToFirst()) readPost(c) else null
        }
    }

    private fun dueReplyPosts(db: SQLiteDatabase, now: Long): List<RawPost> {
        val out = ArrayList<RawPost>()
        db.rawQuery("SELECT $POST_COLUMNS FROM posts WHERE next_reply_at IS NOT NULL AND next_reply_at <= ? ORDER BY next_reply_at ASC LIMIT 80", arrayOf(now.toString())).use { c ->
            while (c.moveToNext()) out.add(readPost(c))
        }
        return out
    }

    private fun dueReplyJobs(db: SQLiteDatabase, now: Long): List<ReplyJob> {
        val out = ArrayList<ReplyJob>()
        db.rawQuery(
            "SELECT id, post_id, user_comment_id, target_author_id, due_at FROM reply_jobs WHERE due_at <= ? ORDER BY due_at ASC LIMIT 16",
            arrayOf(now.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ReplyJob(
                        id = c.getLong(0),
                        postId = c.getString(1),
                        userCommentId = c.getString(2),
                        targetAuthorId = if (c.isNull(3)) null else c.getString(3),
                        dueAt = c.getLong(4),
                    )
                )
            }
        }
        return out
    }

    private fun userCommentText(db: SQLiteDatabase, commentId: String): String? {
        db.rawQuery("SELECT text FROM comments WHERE id = ? AND is_self = 1", arrayOf(commentId)).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun lastCommentAuthorId(db: SQLiteDatabase, postId: String): String? {
        db.rawQuery(
            "SELECT author_id FROM comments WHERE post_id = ? AND is_self = 0 AND author_id IS NOT NULL ORDER BY created_at DESC LIMIT 1",
            arrayOf(postId),
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun loadWorld(db: SQLiteDatabase): ForumWorldRecord? {
        db.rawQuery("SELECT id, created_at, seeded_at, next_post_at, last_advance_at FROM world LIMIT 1", null).use { c ->
            if (!c.moveToFirst()) return null
            return ForumWorldRecord(c.getString(0), c.getLong(1), if (c.isNull(2)) null else c.getLong(2), c.getLong(3), c.getLong(4))
        }
    }

    private fun loadCharacters(db: SQLiteDatabase): List<ForumCharacter> {
        val out = ArrayList<ForumCharacter>()
        db.rawQuery("SELECT id, name, handle, avatar_seed, slot, voice, created_at FROM characters ORDER BY created_at ASC", null).use { c ->
            while (c.moveToNext()) {
                out.add(ForumCharacter(c.getString(0), c.getString(1), c.getString(2), c.getInt(3), c.getString(4), c.getString(5), c.getLong(6)))
            }
        }
        return out
    }

    private fun loadBlocks(db: SQLiteDatabase): List<ForumBlockRecord> {
        val out = ArrayList<ForumBlockRecord>()
        db.rawQuery("SELECT kind, target_id, created_at FROM blocks", null).use { c ->
            while (c.moveToNext()) out.add(ForumBlockRecord(c.getString(0), c.getString(1), c.getLong(2)))
        }
        return out
    }

    private fun isBlocked(db: SQLiteDatabase, kind: String, target: String): Boolean {
        db.rawQuery("SELECT 1 FROM blocks WHERE kind = ? AND target_id = ? LIMIT 1", arrayOf(kind, target)).use { c ->
            return c.moveToFirst()
        }
    }

    private fun isPostBlocked(p: RawPost, blocks: List<ForumBlockRecord>): Boolean = blocks.any {
        (it.kind == ForumBlockRecord.KIND_POST && it.targetId == p.id) ||
            (it.kind == ForumBlockRecord.KIND_CHARACTER && it.targetId == p.authorId) ||
            (it.kind == ForumBlockRecord.KIND_DIRECTION && (it.targetId == p.directionId || it.targetId in p.elementIds))
    }

    private fun interaction(db: SQLiteDatabase, postId: String): Pair<Boolean, Boolean>? {
        db.rawQuery("SELECT liked, bookmarked FROM interactions WHERE post_id = ?", arrayOf(postId)).use { c ->
            return if (c.moveToFirst()) (c.getInt(0) == 1) to (c.getInt(1) == 1) else null
        }
    }

    private fun ensureInteractionRow(db: SQLiteDatabase, postId: String, now: Long) {
        val cv = ContentValues().apply {
            put("post_id", postId)
            put("liked", 0); put("bookmarked", 0); put("accepted", 0); put("accepted_at", 0)
            put("completed", 0); put("completed_at", 0)
            put("seen_reply_count", 0); put("updated_at", now)
        }
        db.insertWithOnConflict("interactions", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

private data class InteractionRow(
    val liked: Boolean,
    val bookmarked: Boolean,
    val accepted: Boolean,
    val completed: Boolean,
    val abandoned: Boolean,
)

    private fun settings(db: SQLiteDatabase): Map<String, String> {
        val out = HashMap<String, String>()
        db.rawQuery("SELECT key, value FROM settings", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getString(1)
        }
        return out
    }

    private fun loadSignals(db: SQLiteDatabase, resetAt: Long): List<ForumAffinitySignal> {
        val out = ArrayList<ForumAffinitySignal>()
        fun addRows(sql: String, weight: Float) {
            db.rawQuery(sql, null).use { c ->
                while (c.moveToNext()) {
                    val dir = if (c.isNull(0)) null else c.getString(0)
                    val at = c.getLong(1)
                    if (resetAt > 0L && at <= resetAt) continue
                    out.add(ForumAffinitySignal(dir, weight, at))
                }
            }
        }
        addRows("SELECT p.direction_id, i.updated_at FROM interactions i JOIN posts p ON p.id = i.post_id WHERE i.liked = 1", 1.0f)
        addRows("SELECT p.direction_id, i.updated_at FROM interactions i JOIN posts p ON p.id = i.post_id WHERE i.bookmarked = 1", 2.0f)
        addRows("SELECT p.direction_id, i.updated_at FROM interactions i JOIN posts p ON p.id = i.post_id WHERE i.accepted = 1", 2.0f)
        addRows("SELECT p.direction_id, c.created_at FROM comments c JOIN posts p ON p.id = c.post_id WHERE c.is_self = 1", 1.5f)
        addRows("SELECT p.direction_id, b.created_at FROM blocks b JOIN posts p ON p.id = b.target_id WHERE b.kind = 'post'", -4.0f)
        return out
    }

    private fun loadRecentDirections(db: SQLiteDatabase): MutableList<String> {
        val out = ArrayList<String>()
        db.rawQuery("SELECT direction_id FROM posts WHERE direction_id IS NOT NULL ORDER BY created_at DESC LIMIT ${ForumPreferencePolicy.WINDOW}", null).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    private fun loadRecentKinds(db: SQLiteDatabase): MutableList<ForumKind> {
        val out = ArrayList<ForumKind>()
        db.rawQuery("SELECT kind FROM posts ORDER BY created_at DESC LIMIT 8", null).use { c ->
            while (c.moveToNext()) out.add(ForumKind.fromKey(c.getString(0)))
        }
        return out
    }

    private fun recentTitles(db: SQLiteDatabase): List<String> {
        val out = ArrayList<String>()
        db.rawQuery("SELECT title FROM posts ORDER BY created_at DESC LIMIT 8", null).use { c ->
            while (c.moveToNext()) {
                val t = c.getString(0)?.trim().orEmpty()
                if (t.isNotEmpty()) out.add(t)
            }
        }
        return out
    }

    private fun insertCharacter(db: SQLiteDatabase, c: ForumCharacter) {
        db.insertOrThrow("characters", null, ContentValues().apply {
            put("id", c.id); put("name", c.name); put("handle", c.handle); put("avatar_seed", c.avatarSeed)
            put("slot", c.slot); put("voice", c.voice); put("created_at", c.createdAt)
        })
    }

    private fun makeCharacters(rng: Random, now: Long): List<ForumCharacter> {
        val voices = listOf("soft", "plain", "sharp", "tease", "quiet", "formal")
        val usedNames = HashSet<String>()
        val usedHandles = HashSet<String>()
        val out = ArrayList<ForumCharacter>()
        for (i in 0 until 10) {
            val name = ForumNamePool.newName(rng, usedNames)
            val handle = ForumNamePool.newHandle(rng, usedHandles)
            val slot = when (i) { 0 -> "admin"; in 1..3 -> "regular"; else -> "visitor" }
            out.add(ForumCharacter("ch_${now}_$i", name, handle, rng.nextInt(7), slot, voices[rng.nextInt(voices.size)], now + i))
        }
        return out
    }

    private fun nextPostGap(rng: Random): Long = POST_GAP_MIN_MS + rng.nextInt(POST_GAP_SPAN_MS.toInt())
    private fun initialReplyGap(rng: Random): Long = 8 * 60_000L + rng.nextInt(170) * 60_000L
    private fun replyGap(rng: Random, count: Int): Long = (18 + rng.nextInt(160) + count * 4).toLong() * 60_000L
    private fun seedLikeCount(rng: Random): Int {
        val u = rng.nextDouble()
        val hot = u * u * u
        return if (hot < 0.04) rng.nextInt(4) else (hot * 150).toInt() + rng.nextInt(4)
    }

    private fun parseStringArray(s: String): List<String> = runCatching {
        val a = JSONArray(s)
        val out = ArrayList<String>(a.length())
        for (i in 0 until a.length()) out.add(a.optString(i))
        out
    }.getOrDefault(emptyList())

    private fun taskJson(t: ForumTaskSpec): String = org.json.JSONObject().apply {
        put("instruction", t.instruction); put("placeMode", t.placeMode); put("minutes", t.minutes ?: org.json.JSONObject.NULL)
        put("indoor", t.indoor); put("intensity", t.intensity); put("requiresProof", t.requiresProof)
        put("proofKind", t.proofKind)
        put("placeType", t.placeType); put("radiusM", t.radiusM)
        put("poiCategories", org.json.JSONArray(t.poiCategories))
    }.toString()

    private fun taskFromJson(s: String): ForumTaskSpec? = runCatching {
        val o = org.json.JSONObject(s)
        ForumTaskSpec(
            instruction = o.optString("instruction"),
            placeMode = o.optString("placeMode", "none"),
            minutes = if (o.isNull("minutes")) null else o.optInt("minutes"),
            indoor = o.optBoolean("indoor", true),
            intensity = o.optInt("intensity", 2),
            requiresProof = o.optBoolean("requiresProof", false),
            proofKind = o.optString("proofKind", "none"),
            placeType = o.optString("placeType", "none"),
            radiusM = o.optInt("radiusM", 0),
            poiCategories = o.optJSONArray("poiCategories")?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotBlank() } }
            } ?: emptyList(),
        )
    }.getOrNull()
}
