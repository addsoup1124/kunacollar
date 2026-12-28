package com.local.bambi.forum

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 新论坛 SQLite 库。
 *
 * 旧帖不裁剪；只有明确删除/清空才删。偏好不单独存一份画像，而是由互动/评论/屏蔽
 * 事实表按时间衰减实时算出来（见 ForumPreferencePolicy），避免两份数据漂移。
 */
class ForumDbHelper(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, NAME, null, VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE task_track (post_id TEXT NOT NULL, ts INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, PRIMARY KEY (post_id, ts))"
        )
        db.execSQL(
            """
            CREATE TABLE world (
              id TEXT PRIMARY KEY,
              created_at INTEGER NOT NULL,
              seeded_at INTEGER,
              next_post_at INTEGER NOT NULL,
              last_advance_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE characters (
              id TEXT PRIMARY KEY,
              name TEXT NOT NULL,
              handle TEXT NOT NULL,
              avatar_seed INTEGER NOT NULL,
              slot TEXT NOT NULL,
              voice TEXT NOT NULL,
              created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE posts (
              id TEXT PRIMARY KEY,
              author_id TEXT NOT NULL,
              kind TEXT NOT NULL,
              direction_id TEXT,
              element_ids TEXT NOT NULL DEFAULT '[]',
              title TEXT NOT NULL,
              body TEXT NOT NULL,
              tag TEXT,
              created_at INTEGER NOT NULL,
              updated_at INTEGER NOT NULL,
              like_count INTEGER NOT NULL DEFAULT 0,
              reply_count INTEGER NOT NULL DEFAULT 0,
              next_reply_at INTEGER,
              last_reply_at INTEGER,
              bounty_title TEXT,
              task_json TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE comments (
              id TEXT PRIMARY KEY,
              post_id TEXT NOT NULL,
              author_id TEXT,
              is_self INTEGER NOT NULL DEFAULT 0,
              text TEXT NOT NULL,
              created_at INTEGER NOT NULL,
              reply_to_comment_id TEXT,
              state TEXT NOT NULL DEFAULT 'ready'
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE interactions (
              post_id TEXT PRIMARY KEY,
              liked INTEGER NOT NULL DEFAULT 0,
              bookmarked INTEGER NOT NULL DEFAULT 0,
              accepted INTEGER NOT NULL DEFAULT 0,
              accepted_at INTEGER NOT NULL DEFAULT 0,
              completed INTEGER NOT NULL DEFAULT 0,
              completed_at INTEGER NOT NULL DEFAULT 0,
              abandoned INTEGER NOT NULL DEFAULT 0,
              abandoned_at INTEGER NOT NULL DEFAULT 0,
              proof_kind TEXT,
              proof_path TEXT,
              proof_at INTEGER NOT NULL DEFAULT 0,
              timer_accum_ms INTEGER NOT NULL DEFAULT 0,
              timer_since INTEGER NOT NULL DEFAULT 0,
              timer_last_seen INTEGER NOT NULL DEFAULT 0,
              seen_reply_count INTEGER NOT NULL DEFAULT 0,
              updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE blocks (
              kind TEXT NOT NULL,
              target_id TEXT NOT NULL,
              created_at INTEGER NOT NULL,
              PRIMARY KEY (kind, target_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL("CREATE INDEX idx_posts_created ON posts(created_at DESC)")
        db.execSQL("CREATE INDEX idx_posts_next_reply ON posts(next_reply_at)")
        db.execSQL("CREATE INDEX idx_comments_post ON comments(post_id, created_at ASC)")
        db.execSQL("CREATE INDEX idx_comments_author ON comments(author_id)")
        db.execSQL(
            """
            CREATE TABLE reply_jobs (
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              post_id TEXT NOT NULL,
              user_comment_id TEXT NOT NULL,
              target_author_id TEXT,
              due_at INTEGER NOT NULL,
              created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    /** 只在列不存在时才 ALTER；ALTER 失败直接抛出，让 SQLiteOpenHelper 回滚本次升级，不再吞异常后照样升版本号。 */
    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, ddl: String) {
        var exists = false
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0 && c.getString(nameIdx) == column) { exists = true; break }
            }
        }
        if (!exists) db.execSQL("ALTER TABLE $table ADD COLUMN $ddl")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v2: 修掉旧生成器让"原帖作者用自己的名字充当路人回复自己"的历史评论。
        // 只删非本人（is_self=0）且作者等于原帖作者的自动回复，不碰用户的留言。
        if (oldVersion < 2) {
            db.execSQL(
                "DELETE FROM comments WHERE is_self = 0 AND author_id IS NOT NULL " +
                    "AND author_id = (SELECT author_id FROM posts WHERE posts.id = comments.post_id)"
            )
            db.execSQL("UPDATE posts SET reply_count = (SELECT COUNT(*) FROM comments WHERE comments.post_id = posts.id)")
        }
        // v3: 成员昵称/ID 从"虚拟人名"改成生活/色情/娱乐/抽象混合的论坛昵称；保留角色 id 与所有帖子/回复关系。
        if (oldVersion < 3) {
            val ids = ArrayList<String>()
            db.rawQuery("SELECT id FROM characters ORDER BY created_at ASC", null).use { c ->
                while (c.moveToNext()) ids.add(c.getString(0))
            }
            val rng = java.util.Random(20261228L)
            val usedNames = HashSet<String>()
            val usedHandles = HashSet<String>()
            for (id in ids) {
                val name = ForumNamePool.newName(rng, usedNames)
                val handle = ForumNamePool.newHandle(rng, usedHandles)
                db.update(
                    "characters",
                    android.content.ContentValues().apply { put("name", name); put("handle", handle) },
                    "id = ?", arrayOf(id),
                )
            }
        }
        // v4: 记录"接取悬赏"的时间，地图页按最新接取排序。
        if (oldVersion < 4) {
            addColumnIfMissing(db, "interactions", "accepted_at", "accepted_at INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE interactions SET accepted_at = updated_at WHERE accepted = 1")
        }
        // v5: 给某条用户留言安排"稍后回复"的任务（不保证每条都有，可指定回复人）。
        if (oldVersion < 5) {
            addColumnIfMissing(db, "comments", "reply_to_comment_id", "reply_to_comment_id TEXT")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS reply_jobs (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, post_id TEXT NOT NULL, user_comment_id TEXT NOT NULL, " +
                    "target_author_id TEXT, due_at INTEGER NOT NULL, created_at INTEGER NOT NULL)"
            )
        }
        // v6: 任务状态补齐"已完成"：手动标记完成的时间。已接取的历史记录保持未完成。
        if (oldVersion < 6) {
            addColumnIfMissing(db, "interactions", "completed", "completed INTEGER NOT NULL DEFAULT 0")
            addColumnIfMissing(db, "interactions", "completed_at", "completed_at INTEGER NOT NULL DEFAULT 0")
        }
        // v7: 任务完成凭证（拍照/录像）存本地文件路径与类型
        if (oldVersion < 7) {
            addColumnIfMissing(db, "interactions", "proof_kind", "proof_kind TEXT")
            addColumnIfMissing(db, "interactions", "proof_path", "proof_path TEXT")
            addColumnIfMissing(db, "interactions", "proof_at", "proof_at INTEGER NOT NULL DEFAULT 0")
        }
        // v8: 任务到达范围计时持久化：累计毫秒、本次进入范围时刻、最后一次观测在范围内时刻
        if (oldVersion < 8) {
            addColumnIfMissing(db, "interactions", "timer_accum_ms", "timer_accum_ms INTEGER NOT NULL DEFAULT 0")
            addColumnIfMissing(db, "interactions", "timer_since", "timer_since INTEGER NOT NULL DEFAULT 0")
            addColumnIfMissing(db, "interactions", "timer_last_seen", "timer_last_seen INTEGER NOT NULL DEFAULT 0")
        }
        // v9: 任务移动轨迹（仅地图页前台、任务进行中时记录）。
        if (oldVersion < 9) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS task_track (post_id TEXT NOT NULL, ts INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, PRIMARY KEY (post_id, ts))"
            )
        }
        // v10: 任务“失败/放弃”结局：放弃状态与时间。
        if (oldVersion < 10) {
            addColumnIfMissing(db, "interactions", "abandoned", "abandoned INTEGER NOT NULL DEFAULT 0")
            addColumnIfMissing(db, "interactions", "abandoned_at", "abandoned_at INTEGER NOT NULL DEFAULT 0")
        }
        // 更早的版本没有发布过；后续版本按需在这里做增量迁移，不再重建整库。
    }

    companion object {
        const val NAME = "bambi-forum-v2.db"
        const val VERSION = 10
    }
}
