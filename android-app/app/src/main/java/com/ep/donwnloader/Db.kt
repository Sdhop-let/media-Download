package com.ep.donwnloader

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// ---------------- 数据模型 ----------------

data class MediaItem(
    val id: Long, val postRowId: Long, val mediaIndex: Int, val mediaType: String,
    val filePath: String, val thumbPath: String, val ext: String, val fileSize: Long,
    val width: Int, val height: Int, val sourceUrl: String,
    val platform: String, val postId: String, val postUrl: String, val postTime: String,
    val postText: String, val handle: String, val authorName: String,
    val avatarUrl: String, val profileUrl: String,
    val deletedAt: String = "",
    /** 来源：''=本 App 自下载，'edqiu'=从 Edqiu 同步导入。 */
    val origin: String = "",
    /** 文件落盘时刻（UTC ISO）。素材库日期手风琴按此分组（帖子组取组内 MAX）。 */
    val downloadedAt: String = "",
)

data class AuthorItem(
    val id: Long, val platform: String, val handle: String, val name: String,
    val avatarUrl: String, val profileUrl: String, val mediaCount: Int,
    val latestTime: String, val items: List<MediaItem>,
)

/** 作者统计排行行（素材库「作者统计」弹层，2026-09-11 新增）：
 *  按当前筛选聚合每位作者的素材数 / 图片视频拆分 / 帖子数 / 占用容量 / 最近入库时间。 */
data class AuthorStatRow(
    val id: Long, val platform: String, val handle: String, val name: String,
    val avatarUrl: String, val mediaCount: Int, val photoCount: Int,
    val videoCount: Int, val postCount: Int, val bytes: Long, val latestTime: String,
)

data class TaskItem(
    val id: Long, val url: String, val platform: String, val kind: String,
    val status: String, val error: String, val message: String,
    val totalFiles: Int, val doneFiles: Int, val skipped: Int, val bytes: Long,
    val createdAt: String, val finishedAt: String,
)

data class ProxyCand(
    val id: Long, val type: String, val host: String, val port: Int, val source: String,
    var latencyMs: Double?, var speedMbps: Double?, var score: Double, var alive: Boolean,
    var lastTested: String,
    /** "user:pass" 原文（不持久化，仅手动代理带认证时由 detect 现取）；展示时不外泄。 */
    var auth: String = "",
) {
    /** 实际连接用 URL（认证部分 URL 编码）；direct 为 null。 */
    fun url(): String? {
        if (type == "direct") return null
        val creds = if (auth.isBlank()) "" else {
            val i = auth.indexOf(':')
            val u = if (i < 0) auth else auth.substring(0, i)
            val p = if (i < 0) "" else auth.substring(i + 1)
            java.net.URLEncoder.encode(u, "UTF-8").replace("+", "%20") +
                (if (p.isBlank()) "" else ":" + java.net.URLEncoder.encode(p, "UTF-8").replace("+", "%20")) + "@"
        }
        return "$type://$creds${formatProxyHost(host)}:$port"
    }
    /** 对外展示（不含认证）。 */
    fun label(): String = if (type == "direct") "直连" else "$type://${formatProxyHost(host)}:$port"
}

data class ProxyLogItem(val id: Long, val ts: String, val event: String, val detail: String)

data class Stats(val total: Int, val bytes: Long, val authors: Int,
                 val byPlatform: Map<String, Int>, val byType: Map<String, Int> = emptyMap())

/** Edqiu 导入条目（启动巡检的时间戳修正用）。 */
data class ImportedMediaRow(val id: Long, val filePath: String, val downloadedAt: String, val postRowId: Long)

data class InboxItem(
    val id: Long, val url: String, val platform: String, val kind: String,
    val handle: String, val name: String, val avatarUrl: String, val text: String,
    val mediaCount: Int, val status: String, val error: String, val taskId: Long,
    val capturedAt: String, val previewUrl: String,
)

// ---------------- 工具 ----------------

fun nowIso(): String =
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date())

/** 纪元秒 → UTC ISO（非法/非正值返回空串）。 */
private fun epochToIso(sec: Long): String {
    if (sec <= 0L) return ""
    return SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date(sec * 1000))
}

fun toIso(v: String?): String {
    if (v.isNullOrBlank()) return ""
    val s = v.trim()
    return runCatching {
        if (s.all { it.isDigit() }) {
            // 纯数字 = 纪元秒（IG taken_at / fxtwitter created_timestamp）→ UTC ISO
            epochToIso(s.toLong())
        } else {
            val clean = s.replace(" ", "T")
            if (clean.length >= 19 && clean[4] == '-' && clean[7] == '-') {
                // 含 yyyy-MM-dd 的 ISO 变体（带 Z / 毫秒 / 空格分隔）→ 取前 19 位标准化为 UTC ISO
                val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val parsed = sdf.parse(clean.substring(0, 19)) ?: return@runCatching ""
                sdf.format(parsed) + "Z"
            } else {
                // 平台原始格式：Twitter "EEE MMM dd HH:mm:ss +0000 yyyy"
                val sdf = SimpleDateFormat("EEE MMM dd HH:mm:ss Z yyyy", Locale.US)
                epochToIso(sdf.parse(s).time / 1000)
            }
        }
    }.getOrDefault("")
}

// ---------------- SQLite ----------------

class Db(context: Context) : SQLiteOpenHelper(context, "app.db", null, 8) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE authors(
            id INTEGER PRIMARY KEY AUTOINCREMENT, platform TEXT NOT NULL, handle TEXT NOT NULL,
            platform_uid TEXT DEFAULT '',
            name TEXT DEFAULT '', avatar_url TEXT DEFAULT '', profile_url TEXT DEFAULT '',
            UNIQUE(platform, handle))""")
        db.execSQL(
            """CREATE TABLE posts(
            id INTEGER PRIMARY KEY AUTOINCREMENT, platform TEXT NOT NULL, post_id TEXT NOT NULL,
            post_url TEXT DEFAULT '', author_id INTEGER, created_at TEXT DEFAULT '', text TEXT DEFAULT '',
            UNIQUE(platform, post_id))""")
        db.execSQL(
            """CREATE TABLE media(
            id INTEGER PRIMARY KEY AUTOINCREMENT, post_row_id INTEGER NOT NULL,
            media_index INTEGER NOT NULL DEFAULT 0, media_type TEXT DEFAULT 'photo',
            file_path TEXT DEFAULT '', thumb_path TEXT DEFAULT '', ext TEXT DEFAULT '',
            file_size INTEGER DEFAULT 0, width INTEGER DEFAULT 0, height INTEGER DEFAULT 0,
            source_url TEXT DEFAULT '', downloaded_at TEXT DEFAULT '',
            content_hash TEXT DEFAULT '', origin TEXT DEFAULT '', task_id INTEGER DEFAULT 0,
            deleted INTEGER DEFAULT 0, deleted_at TEXT DEFAULT '',
            UNIQUE(post_row_id, media_index))""")
        db.execSQL(
            """CREATE TABLE tasks(
            id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT NOT NULL, platform TEXT DEFAULT '',
            kind TEXT DEFAULT '', status TEXT DEFAULT 'queued', error TEXT DEFAULT '',
            message TEXT DEFAULT '', total_files INTEGER DEFAULT 0, done_files INTEGER DEFAULT 0,
            skipped INTEGER DEFAULT 0, bytes INTEGER DEFAULT 0,
            created_at TEXT DEFAULT '', finished_at TEXT DEFAULT '')""")
        db.execSQL(
            """CREATE TABLE proxy_candidates(
            id INTEGER PRIMARY KEY AUTOINCREMENT, type TEXT NOT NULL, host TEXT NOT NULL,
            port INTEGER NOT NULL, source TEXT DEFAULT '', latency_ms REAL, speed_mbps REAL,
            score REAL DEFAULT 0, alive INTEGER DEFAULT 0, last_tested TEXT DEFAULT '',
            UNIQUE(type, host, port))""")
        db.execSQL(
            """CREATE TABLE proxy_log(
            id INTEGER PRIMARY KEY AUTOINCREMENT, ts TEXT DEFAULT '',
            event TEXT, detail TEXT)""")
        createInbox(db)
        ensureV5(db)  // 幂等：别名表 + 索引（media.content_hash 已在上面建列）
        ensureV6(db)
        ensureV7(db)
        ensureV8(db)
    }

    /** 检查列是否存在。 */
    private fun colExists(db: SQLiteDatabase, table: String, col: String): Boolean =
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            var found = false
            while (c.moveToNext()) if (c.getString(nameIdx) == col) { found = true; break }
            found
        }

    /**
     * v5 结构自愈（幂等，onCreate/onUpgrade/onOpen 三处调用）：
     * authors.platform_uid、media.content_hash、author_aliases 表、两个索引。
     * onOpen 调用是为了救回"版本号已到 5 但 DDL 因故未落盘"的库（2026-09-10 真机实况），
     * 也防未来任何来源的版本/结构错位——缺列才 ALTER，存在则零开销。
     */
    fun ensureV5(db: SQLiteDatabase) {
        if (!colExists(db, "authors", "platform_uid"))
            db.execSQL("ALTER TABLE authors ADD COLUMN platform_uid TEXT DEFAULT ''")
        if (!colExists(db, "media", "content_hash"))
            db.execSQL("ALTER TABLE media ADD COLUMN content_hash TEXT DEFAULT ''")
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS author_aliases(
            id INTEGER PRIMARY KEY AUTOINCREMENT, platform TEXT NOT NULL, handle TEXT NOT NULL,
            author_id INTEGER NOT NULL, UNIQUE(platform, handle))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_hash ON media(content_hash)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_authors_uid ON authors(platform, platform_uid)")
    }

    private fun createInbox(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS inbox(
            id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT NOT NULL UNIQUE,
            platform TEXT DEFAULT '', kind TEXT DEFAULT '',
            handle TEXT DEFAULT '', name TEXT DEFAULT '', avatar_url TEXT DEFAULT '',
            text TEXT DEFAULT '', media_count INTEGER DEFAULT 0,
            status TEXT DEFAULT 'captured', error TEXT DEFAULT '', task_id INTEGER DEFAULT 0,
            captured_at TEXT DEFAULT '', preview_url TEXT DEFAULT '')""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldV: Int, newV: Int) {
        if (oldV < 2) {
            createInbox(db)
            db.execSQL("ALTER TABLE media ADD COLUMN deleted INTEGER DEFAULT 0")
        }
            if (oldV < 3 && !colExists(db, "inbox", "preview_url")) {
                db.execSQL("ALTER TABLE inbox ADD COLUMN preview_url TEXT DEFAULT ''")
            }
        if (oldV < 4) {
            // 回收站删除时间（v4 新装由 onCreate 直接建列；旧库 ALTER 补列）
            db.execSQL("ALTER TABLE media ADD COLUMN deleted_at TEXT DEFAULT ''")
        }
        if (oldV < 5) {
            // v5：作者稳定 UID + 内容 hash + 改名别名表（ensureV5 幂等执行）
            ensureV5(db)
        }
        if (oldV < 6) {
            // v6：media.origin 来源标记（Edqiu 导入识别），ensureV6 幂等执行
            ensureV6(db)
        }
        if (oldV < 7) {
            // v7：posts.task_id（历史归属迁移到 media.task_id）
            ensureV7(db)
        }
        if (oldV < 8) ensureV8(db)
    }

    override fun onOpen(db: SQLiteDatabase) {
        // 结构自愈：版本号与 schema 错位的库（如 v5 号 + v4 结构）打开即修复
        ensureV5(db)
        ensureV6(db)
        ensureV7(db)
        ensureV8(db)
    }

    /** v6 结构自愈（幂等）：media.origin 素材来源标记（''=自下载，'edqiu'=Edqiu 导入）。 */
    fun ensureV6(db: SQLiteDatabase) {
        if (!colExists(db, "media", "origin"))
            db.execSQL("ALTER TABLE media ADD COLUMN origin TEXT DEFAULT ''")
    }

    /** v7 结构自愈（幂等）：posts.task_id 记录任务→帖子归属，删除任务时据此级联软删素材。 */
    fun ensureV7(db: SQLiteDatabase) {
        if (!colExists(db, "posts", "task_id"))
            db.execSQL("ALTER TABLE posts ADD COLUMN task_id INTEGER DEFAULT 0")
    }

    /** v8：素材记录保存实际创建它的任务，避免整帖归属导致删除历史素材。 */
    fun ensureV8(db: SQLiteDatabase) {
        if (!colExists(db, "media", "task_id"))
            db.execSQL("ALTER TABLE media ADD COLUMN task_id INTEGER DEFAULT 0")
        // Legacy media ownership cannot be inferred safely from posts.task_id: one post can
        // have been downloaded by several tasks. Keep migrated rows at task_id=0 to avoid
        // deleting unrelated historical media when a task is removed.
    }

    // ---------- authors / posts / media ----------

    /**
     * 作者归并（2026-09-10 v5 重写）：UID（X id_str / IG pk / BSky DID）优先——
     * ① UID 命中已有行 → 同一作者：handle 变了视为改名，旧名写入 author_aliases，
     *    作者行更新为新 handle（新 handle 若已被他人占用则保持原名，不抢占）；
     * ② handle 命中 → 回填空缺的 UID + 更新资料；
     * ③ 都未命中 → 新建。改名后下载自动归组，素材库不再裂成两个作者。
     */
    fun upsertAuthor(platform: String, handle: String, name: String, avatar: String,
                     profile: String, uid: String = ""): Long {
        val db = writableDatabase
        if (uid.isNotBlank()) {
            readableDatabase.rawQuery(
                "SELECT id, handle FROM authors WHERE platform=? AND platform_uid=? LIMIT 1",
                arrayOf<String>(platform, uid)).use { c ->
                if (c.moveToFirst()) {
                    val aid = c.getLong(0)
                    val old = c.getString(1) ?: ""
                    if (old.isNotBlank() && old != handle) {
                        db.execSQL(
                            "INSERT OR IGNORE INTO author_aliases(platform, handle, author_id) VALUES(?,?,?)",
                            arrayOf<Any?>(platform, old, aid))
                        // 新 handle 未被其他行占用才更名（撞名极罕见，保持旧行不动）
                        db.execSQL(
                            """UPDATE authors SET handle=?
                               WHERE id=? AND NOT EXISTS(
                                 SELECT 1 FROM authors a2
                                 WHERE a2.platform=? AND a2.handle=? AND a2.id!=?)""",
                            arrayOf<Any?>(handle, aid, platform, handle, aid))
                    }
                    db.execSQL(
                        """UPDATE authors SET
                          name = CASE WHEN ?!='' THEN ? ELSE name END,
                          avatar_url = CASE WHEN ?!='' THEN ? ELSE avatar_url END,
                          profile_url = CASE WHEN ?!='' THEN ? ELSE profile_url END
                          WHERE id=?""",
                        arrayOf<Any?>(name, name, avatar, avatar, profile, profile, aid))
                    return aid
                }
            }
        }
        val hitId = readableDatabase.rawQuery(
            "SELECT id FROM authors WHERE platform=? AND handle=? LIMIT 1",
            arrayOf<String>(platform, handle)).use { if (it.moveToFirst()) it.getLong(0) else -1L }
        if (hitId > 0) {
            if (uid.isNotBlank()) {
                db.execSQL("UPDATE authors SET platform_uid=? WHERE id=? AND platform_uid=''",
                    arrayOf<Any?>(uid, hitId))
            }
            db.execSQL(
                """UPDATE authors SET
                  name = CASE WHEN ?!='' THEN ? ELSE name END,
                  avatar_url = CASE WHEN ?!='' THEN ? ELSE avatar_url END,
                  profile_url = CASE WHEN ?!='' THEN ? ELSE profile_url END
                  WHERE id=?""",
                arrayOf<Any?>(name, name, avatar, avatar, profile, profile, hitId))
            return hitId
        }
        // Concurrent workers may observe the same missing author; ignore the losing insert and
        // resolve the winner by the unique (platform, handle) key instead of failing a task.
        db.execSQL(
            """INSERT OR IGNORE INTO authors(platform, handle, platform_uid, name, avatar_url, profile_url)
               VALUES(?,?,?,?,?,?)""",
            arrayOf<Any?>(platform, handle, uid, name, avatar, profile))
        return readableDatabase.rawQuery(
            "SELECT id FROM authors WHERE platform=? AND handle=?", arrayOf<String>(platform, handle)).use {
            if (it.moveToFirst()) it.getLong(0) else throw IllegalStateException("作者写入后未找到：$platform/$handle")
        }
    }

    fun upsertPost(platform: String, postId: String, postUrl: String, authorId: Long, createdAt: String, text: String): Long {
        writableDatabase.execSQL(
            """INSERT INTO posts(platform, post_id, post_url, author_id, created_at, text) VALUES(?,?,?,?,?,?)
            ON CONFLICT(platform, post_id) DO UPDATE SET
              post_url = CASE WHEN excluded.post_url!='' THEN excluded.post_url ELSE posts.post_url END,
              created_at = CASE WHEN excluded.created_at!='' THEN excluded.created_at ELSE posts.created_at END""",
            arrayOf<Any?>(platform, postId, postUrl, authorId, createdAt, text))
        return readableDatabase.rawQuery(
            "SELECT id FROM posts WHERE platform=? AND post_id=?", arrayOf<String>(platform, postId)).use {
            it.moveToFirst(); it.getLong(0)
        }
    }

    /** 删除任务时只软删由该任务实际写入的素材。 */
    /** Legacy post-level task marker retained for migration compatibility; media rows use their own task_id. */
    fun attachPostToTask(postRowId: Long, taskId: Long) {
        writableDatabase.execSQL("UPDATE posts SET task_id=? WHERE id=?",
            arrayOf<Any?>(taskId, postRowId))
    }

    fun softDeleteTaskMedia(taskId: Long) {
        writableDatabase.execSQL(
            "UPDATE media SET deleted=1, deleted_at=? WHERE deleted=0 AND task_id=?",
            arrayOf<Any?>(nowIso(), taskId))
    }

    fun deleteTaskAndMedia(taskId: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE media SET deleted=1, deleted_at=? WHERE deleted=0 AND task_id=?",
                arrayOf<Any?>(nowIso(), taskId))
            db.execSQL("UPDATE inbox SET status='captured', error='', task_id=0 WHERE task_id=?",
                arrayOf<Any?>(taskId))
            db.execSQL("DELETE FROM tasks WHERE id=?", arrayOf<Any?>(taskId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun claimQueuedTask(taskId: Long): Boolean {
        val values = ContentValues().apply { put("status", "running") }
        return writableDatabase.update("tasks", values, "id=? AND status='queued'", arrayOf(taskId.toString())) > 0
    }

    fun cancelQueuedTask(taskId: Long): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("status", "canceled"); put("finished_at", nowIso())
            }
            if (db.update("tasks", values, "id=? AND status='queued'", arrayOf(taskId.toString())) == 0)
                return false
            // Keep task_id so retrying this canceled task can reconnect the inbox row.
            db.execSQL("UPDATE inbox SET status='captured', error='' WHERE task_id=?",
                arrayOf<Any?>(taskId))
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    fun markTaskCanceling(taskId: Long): Boolean {
        val values = ContentValues().apply { put("status", "canceling") }
        return writableDatabase.update("tasks", values, "id=? AND status='running'", arrayOf(taskId.toString())) > 0
    }

    fun finishTask(taskId: Long, status: String, error: String, message: String): Boolean {
        val values = ContentValues().apply {
            put("status", status); put("error", error); put("message", message); put("finished_at", nowIso())
        }
        val where = if (status == "canceled") "id=? AND status IN ('running','canceling')"
            else "id=? AND status='running'"
        return writableDatabase.update("tasks", values, where, arrayOf(taskId.toString())) > 0
    }

    fun taskStatus(taskId: Long): String? = taskStatus(readableDatabase, taskId)

    private fun taskStatus(db: SQLiteDatabase, taskId: Long): String? =
        db.rawQuery("SELECT status FROM tasks WHERE id=?", arrayOf(taskId.toString())).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun recoverInterruptedTasks() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE tasks SET status='error', error='应用重启，任务中断', finished_at=? " +
                "WHERE status IN ('queued','running','canceling')", arrayOf<Any?>(nowIso()))
            db.execSQL(
                """UPDATE inbox SET
                   status=COALESCE((SELECT CASE status WHEN 'done' THEN 'downloaded' WHEN 'partial' THEN 'downloaded' WHEN 'canceled' THEN 'captured' ELSE 'failed' END FROM tasks WHERE tasks.id=inbox.task_id), 'captured'),
                   error=COALESCE((SELECT error FROM tasks WHERE tasks.id=inbox.task_id), ''),
                   task_id=CASE WHEN EXISTS(SELECT 1 FROM tasks WHERE tasks.id=inbox.task_id) THEN task_id ELSE 0 END
                   WHERE status='downloading'""")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** mediaIndex 传 -1 = 自动分配；外部导入的 taskId 留为 0。 */
    fun addMedia(postRowId: Long, mediaIndex: Int, mediaType: String, filePath: String,
                 ext: String, fileSize: Long, width: Int, height: Int, sourceUrl: String,
                 thumbPath: String, contentHash: String = "", origin: String = "",
                 downloadedAt: String = "", taskId: Long = 0): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (taskId != 0L && taskStatus(db, taskId) != "running") return false
            val idx = if (mediaIndex >= 0) mediaIndex else nextMediaIndex(postRowId)
            val cv = ContentValues().apply {
                put("post_row_id", postRowId); put("media_index", idx)
                put("media_type", mediaType); put("file_path", filePath)
                put("thumb_path", thumbPath); put("ext", ext); put("file_size", fileSize)
                put("width", width); put("height", height); put("source_url", sourceUrl)
                put("content_hash", contentHash); put("origin", origin); put("task_id", taskId)
                put("downloaded_at", downloadedAt.ifBlank { nowIso() })
            }
            val inserted = db.insertWithOnConflict("media", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L
            if (inserted) db.setTransactionSuccessful()
            return inserted
        } finally {
            db.endTransaction()
        }
    }

    /** 同帖下一个可用 media_index（含回收站条目占用，防复活冲突）。 */
    fun nextMediaIndex(postRowId: Long): Int =
        readableDatabase.rawQuery(
            "SELECT COALESCE(MAX(media_index),-1)+1 FROM media WHERE post_row_id=?",
            arrayOf<String>(postRowId.toString())).use { it.moveToFirst(); it.getInt(0) }

    data class HashMatch(val id: Long, val postRowId: Long, val deleted: Boolean, val filePath: String)

    /** 内容 hash 查重（IG p/reel 裂帖等场景归并依据）；返回路径供调用方核验文件是否仍在。 */
    fun findByHash(hash: String): HashMatch? {
        if (hash.isBlank()) return null
        return readableDatabase.rawQuery(
            "SELECT id, post_row_id, deleted, file_path FROM media WHERE content_hash=? LIMIT 1",
            arrayOf<String>(hash)).use {
            if (it.moveToFirst()) HashMatch(it.getLong(0), it.getLong(1), it.getInt(2) == 1,
                it.getString(3) ?: "") else null
        }
    }

    fun updateMediaRow(
        id: Long, filePath: String, fileSize: Long, thumbPath: String, contentHash: String,
        taskId: Long? = null, restore: Boolean = false,
    ): Boolean {
        val db = writableDatabase
        var oldPaths: List<String> = emptyList()
        db.beginTransaction()
        try {
            if (taskId != null && taskStatus(db, taskId) != "running") return false
            oldPaths = db.rawQuery("SELECT file_path, thumb_path FROM media WHERE id=?", arrayOf(id.toString())).use {
                if (it.moveToFirst()) listOf(it.getString(0) ?: "", it.getString(1) ?: "") else emptyList()
            }
            if (oldPaths.isEmpty()) return false
            val cv = ContentValues().apply {
                put("file_path", filePath); put("file_size", fileSize)
                put("thumb_path", thumbPath); put("content_hash", contentHash)
                put("downloaded_at", nowIso())
                taskId?.let { put("task_id", it) }
                if (restore) { put("deleted", 0); put("deleted_at", "") }
            }
            if (db.update("media", cv, "id=?", arrayOf(id.toString())) == 0) return false
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        oldPaths.filter { it.isNotBlank() && it != filePath && it != thumbPath }.distinct()
            .forEach { deleteUnreferencedOwnedFile(it, id) }
        return true
    }

    private fun deleteUnreferencedOwnedFile(path: String, mediaId: Long) {
        val downloads = Store.appContext.getExternalFilesDir(null)?.let { java.io.File(it, "downloads") } ?: return
        val target = runCatching { java.io.File(path).canonicalFile }.getOrNull() ?: return
        val root = runCatching { downloads.canonicalFile }.getOrNull() ?: return
        if (!target.path.startsWith(root.path + java.io.File.separator)) return
        val referenced = readableDatabase.rawQuery(
            "SELECT 1 FROM media WHERE id!=? AND (file_path=? OR thumb_path=?) LIMIT 1",
            arrayOf(mediaId.toString(), path, path)).use { it.moveToFirst() }
        if (!referenced) target.delete()
    }

    /** 回写缩略图路径（视频封面惰性补生成后调用）。 */
    fun updateMediaThumb(id: Long, thumbPath: String) {
        val cv = ContentValues().apply { put("thumb_path", thumbPath) }
        writableDatabase.update("media", cv, "id=?", arrayOf<String>(id.toString()))
    }

    /**
     * 三态判重（2026-09-10 双重验证改造）：不再只认 DB——
     * null            = 未下载过（走正常下载）；
     * deleted=false   = 已下载（文件是否还在由调用方核验，文件丢了要重下）；
     * deleted=true    = 在回收站（命中即恢复，用户重下意图优先）。
     */
    data class MediaCheck(val rowId: Long, val filePath: String, val deleted: Boolean)

    fun mediaCheck(postRowId: Long, mediaIndex: Int): MediaCheck? =
        readableDatabase.rawQuery(
            "SELECT id, file_path, deleted FROM media WHERE post_row_id=? AND media_index=?",
            arrayOf<String>(postRowId.toString(), mediaIndex.toString())).use {
            if (it.moveToFirst())
                MediaCheck(it.getLong(0), it.getString(1) ?: "", it.getInt(2) == 1)
            else null
        }

    /** 按文件绝对路径判重（外部目录同步用）。 */
    fun mediaPathRegistered(path: String): Boolean =
        readableDatabase.rawQuery(
            "SELECT 1 FROM media WHERE source_url=? LIMIT 1", arrayOf<String>(path)).use { it.moveToFirst() }

    // ---------- 存量数据巡检回填（2026-09-10：轻量用户"逛到才下"，UID/hash 不能等自然下载激活） ----------

    /** 空 UID 的作者行：(id, platform, handle)。 */
    fun authorsWithoutUid(): List<Triple<Long, String, String>> =
        readableDatabase.rawQuery(
            """SELECT id, platform, handle FROM authors
               WHERE (platform_uid='' OR (platform='twitter' AND avatar_url=''))
                 AND platform!='local' AND handle NOT IN ('unknown','导入素材')
               ORDER BY id""", null).use { cur ->
            val out = mutableListOf<Triple<Long, String, String>>()
            while (cur.moveToNext()) out.add(Triple(cur.getLong(0), cur.getString(1) ?: "", cur.getString(2) ?: ""))
            out
        }

    /** 仅在 UID 为空时回填；返回是否真的写入（调用方据此计数，避免虚报成功数）。 */
    fun updateAuthorUid(id: Long, uid: String): Boolean {
        val cv = ContentValues().apply { put("platform_uid", uid) }
        return writableDatabase.update("authors", cv, "id=? AND platform_uid=''",
            arrayOf<String>(id.toString())) > 0
    }

    /** 回填作者资料：UID 必写；name/avatar 非空才覆盖（fxtwitter 为实时权威值，共享导入作者补头像与最新显示名）。 */
    fun updateAuthorProfile(id: Long, uid: String, name: String, avatar: String) {
        writableDatabase.execSQL(
            """UPDATE authors SET platform_uid=?,
               name = CASE WHEN ?!='' THEN ? ELSE name END,
               avatar_url = CASE WHEN ?!='' THEN ? ELSE avatar_url END
               WHERE id=?""",
            arrayOf<Any?>(uid, name, name, avatar, avatar, id))
    }

    /** 头像变体升级（零网络，幂等）：X CDN 的 _normal 是 48px 小图，统一换成 _400x400 高清变体。 */
    fun upgradeAvatarVariants(): Int {
        writableDatabase.execSQL(
            """UPDATE authors SET avatar_url = REPLACE(avatar_url, '_normal.', '_400x400.')
               WHERE avatar_url LIKE '%_normal.%'""")
        return readableDatabase.rawQuery(
            "SELECT changes()", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    // ---------- 导入时间戳修正（启动巡检） ----------

    /** Edqiu 导入条目（含回收站）。 */
    fun edqiuImportedRows(): List<ImportedMediaRow> =
        readableDatabase.rawQuery(
            "SELECT id, file_path, downloaded_at, post_row_id FROM media WHERE origin='edqiu'", null).use { cur ->
            val out = mutableListOf<ImportedMediaRow>()
            while (cur.moveToNext()) out.add(ImportedMediaRow(
                cur.getLong(0), cur.getString(1) ?: "", cur.getString(2) ?: "", cur.getLong(3)))
            out
        }

    /** post 行 (created_at, post_id, platform)。 */
    fun postById(rowId: Long): Triple<String, String, String>? =
        readableDatabase.rawQuery(
            "SELECT created_at, post_id, platform FROM posts WHERE id=?",
            arrayOf<String>(rowId.toString())).use {
            if (it.moveToFirst()) Triple(it.getString(0) ?: "", it.getString(1) ?: "", it.getString(2) ?: "")
            else null
        }

    fun updateMediaDownloadedAt(id: Long, iso: String) {
        writableDatabase.execSQL("UPDATE media SET downloaded_at=? WHERE id=?", arrayOf<Any?>(iso, id))
    }

    fun updatePostCreatedAt(id: Long, iso: String) {
        writableDatabase.execSQL("UPDATE posts SET created_at=? WHERE id=?", arrayOf<Any?>(iso, id))
    }

    /** X 帖子且 created_at 空缺的行：(id, post_id)。发帖时间可凭推文 ID 雪花解码零网络回填。 */
    fun twitterPostsWithoutDate(): List<Pair<Long, String>> =
        readableDatabase.rawQuery(
            "SELECT id, post_id FROM posts WHERE platform='twitter' AND (created_at='' OR created_at IS NULL)",
            null).use { c ->
            val out = mutableListOf<Pair<Long, String>>()
            while (c.moveToNext()) out.add(c.getLong(0) to (c.getString(1) ?: ""))
            out
        }

    /** created_at 为旧版 toIso 纪元秒 bug 产物的行（形如 "yyyyMMdd_HHmmss[Z]"）：
     *  本地时区、非 ISO，素材库无法按发帖时间识别。返回 (id, created_at) 供就地回转修复。 */
    fun legacyMalformedDates(): List<Pair<Long, String>> =
        readableDatabase.rawQuery(
            "SELECT id, created_at FROM posts WHERE created_at GLOB '[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]_[0-9][0-9][0-9][0-9][0-9][0-9]*'",
            null).use { c ->
            val out = mutableListOf<Pair<Long, String>>()
            while (c.moveToNext()) out.add(c.getLong(0) to (c.getString(1) ?: ""))
            out
        }

    /** hash 为空的素材行：(id, file_path)。含回收站条目（其 hash 参与"恢复+顶替"闸门判定）。 */
    fun mediaWithoutHash(): List<Pair<Long, String>> =
        readableDatabase.rawQuery(
            "SELECT id, file_path FROM media WHERE content_hash='' AND file_path!='' ORDER BY id", null).use { cur ->
            val out = mutableListOf<Pair<Long, String>>()
            while (cur.moveToNext()) out.add(cur.getLong(0) to (cur.getString(1) ?: ""))
            out
        }

    fun updateMediaHash(id: Long, hash: String) {
        if (hash.isBlank()) return
        writableDatabase.execSQL(
            "UPDATE media SET content_hash=? WHERE id=? AND content_hash=''",
            arrayOf<Any?>(hash, id))
    }

    private val mediaCols = "m.id, m.post_row_id, m.media_index, m.media_type, m.file_path, m.thumb_path, m.ext, m.file_size, m.width, m.height, m.source_url, p.platform, p.post_id, p.post_url, p.created_at, p.text, a.handle, a.name, a.avatar_url, a.profile_url, m.deleted_at, m.origin, m.downloaded_at"

    private fun mediaRow(c: android.database.Cursor): MediaItem = MediaItem(
        c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3), c.getString(4), c.getString(5),
        c.getString(6), c.getLong(7), c.getInt(8), c.getInt(9), c.getString(10),
        c.getString(11), c.getString(12), c.getString(13), c.getString(14), c.getString(15),
        c.getString(16), c.getString(17), c.getString(18), c.getString(19), c.getString(20) ?: "",
        c.getString(21) ?: "", c.getString(22) ?: "")

    fun listMediaTime(platform: String, type: String, q: String, authorId: Long?, offset: Int, limit: Int,
                      asc: Boolean = false, origin: String = "", sortBase: String = "downloaded"): List<MediaItem> {
        val where = StringBuilder(" FROM media m JOIN posts p ON p.id=m.post_row_id JOIN authors a ON a.id=p.author_id WHERE m.deleted=0")
        val args = mutableListOf<String>()
        if (platform.isNotBlank()) { where.append(" AND p.platform=?"); args.add(platform) }
        if (type.isNotBlank()) { where.append(" AND m.media_type=?"); args.add(type) }
        if (authorId != null) { where.append(" AND p.author_id=?"); args.add(authorId.toString()) }
        if (origin.isNotBlank()) { where.append(" AND m.origin=?"); args.add(origin) }
        if (q.isNotBlank()) {
            where.append(" AND (p.text LIKE ? OR a.handle LIKE ? OR a.name LIKE ?)")
            val like = "%$q%"; args.add(like); args.add(like); args.add(like)
        }
        // 时间视图排序基准（2026-09-11 用户拍板增加双基准切换）：
        //  - "downloaded"：按【下载时间】倒序——以帖子的最新下载时间分组，同帖多图保持成组且组内
        //    media_index 正序；同刻下载的帖子按发帖时间倒序；p.id 作最终稳定序。
        //    特性：最近下载的一批永远聚在最新日期组（老帖重下载会浮顶）。
        //  - "posted"：按【发帖时间】倒序——时间线即推文时间线，历史老帖（7 月/2024 年等）
        //    沉回原发帖日期，不再霸占最近下载的日期组。
        val order = if (sortBase == "posted") {
            if (asc) "p.created_at ASC, p.id ASC, m.media_index ASC"
            else "p.created_at DESC, p.id DESC, m.media_index ASC"
        } else {
            val newestDl = "(SELECT MAX(m2.downloaded_at) FROM media m2 " +
                "WHERE m2.post_row_id = m.post_row_id AND m2.deleted = 0)"
            if (asc) "$newestDl ASC, p.created_at ASC, p.id ASC, m.media_index ASC"
            else "$newestDl DESC, p.created_at DESC, p.id DESC, m.media_index ASC"
        }
        val sql = "SELECT $mediaCols$where ORDER BY $order LIMIT ? OFFSET ?"
        args.add(limit.toString()); args.add(offset.toString())
        return readableDatabase.rawQuery(sql, args.toTypedArray()).use { cur ->
            val out = mutableListOf<MediaItem>()
            while (cur.moveToNext()) out.add(mediaRow(cur))
            out
        }
    }

    fun listAuthors(platform: String, q: String, offset: Int, limit: Int, perAuthor: Int = 12,
                    origin: String = ""): List<AuthorItem> {
        val where = StringBuilder(
            " FROM authors a JOIN posts p ON p.author_id=a.id JOIN media m ON m.post_row_id=p.id WHERE m.deleted=0")
        val args = mutableListOf<String>()
        if (platform.isNotBlank()) { where.append(" AND a.platform=?"); args.add(platform) }
        if (origin.isNotBlank()) { where.append(" AND m.origin=?"); args.add(origin) }
        if (q.isNotBlank()) {
            // 搜索含改名别名：作者改名后，旧昵称也能搜到
            where.append(" AND (a.handle LIKE ? OR a.name LIKE ? OR EXISTS(" +
                "SELECT 1 FROM author_aliases al WHERE al.author_id=a.id AND al.handle LIKE ?))")
            val like = "%$q%"; args.add(like); args.add(like); args.add(like)
        }
        val rows = readableDatabase.rawQuery(
            """SELECT a.id, a.platform, a.handle, a.name, a.avatar_url, a.profile_url,
               COUNT(m.id) AS cnt,
                MAX(COALESCE(NULLIF(m.downloaded_at,''), p.created_at)) AS latest$where
               GROUP BY a.id ORDER BY cnt DESC, latest DESC LIMIT ? OFFSET ?""",
            (args + listOf(limit.toString(), offset.toString())).toTypedArray()).use { cur ->
            val out = mutableListOf<AuthorItem>()
            while (cur.moveToNext()) {
                out.add(AuthorItem(cur.getLong(0), cur.getString(1), cur.getString(2), cur.getString(3),
                    cur.getString(4), cur.getString(5), cur.getInt(6), cur.getString(7) ?: "", emptyList()))
            }
            out
        }
        // perAuthor <= 0：调用方不需要作者内嵌作品（作者视图自行按需查询）。
        // 直接返回，避免对每位作者各发一次必然空结果的查询（旧实现的 N+1 空查询）。
        if (perAuthor <= 0) return rows
        return rows.map { a -> a.copy(items = listMediaTime("", "", "", a.id, 0, perAuthor)) }
    }

    /**
     * 作者统计排行（素材库「作者统计」弹层数据源，2026-09-11 新增）。
     * 跟随当前筛选（platform / type / origin）聚合每位作者的素材维度，按素材数降序、容量次序。
     * 只含有素材（media 未删除）的作者，与素材库作者视图口径一致。
     */
    fun authorStats(platform: String, type: String, origin: String): List<AuthorStatRow> {
        val where = StringBuilder(
            " FROM authors a JOIN posts p ON p.author_id=a.id JOIN media m ON m.post_row_id=p.id WHERE m.deleted=0")
        val args = mutableListOf<String>()
        if (platform.isNotBlank()) { where.append(" AND a.platform=?"); args.add(platform) }
        if (origin.isNotBlank()) { where.append(" AND m.origin=?"); args.add(origin) }
        if (type.isNotBlank()) { where.append(" AND m.media_type=?"); args.add(type) }
        return readableDatabase.rawQuery(
            """SELECT a.id, a.platform, a.handle, a.name, a.avatar_url,
               COUNT(m.id) AS cnt,
               SUM(CASE WHEN m.media_type='photo' THEN 1 ELSE 0 END) AS photos,
               SUM(CASE WHEN m.media_type='video' THEN 1 ELSE 0 END) AS videos,
               COUNT(DISTINCT p.id) AS posts,
               COALESCE(SUM(m.file_size),0) AS bytes,
               MAX(COALESCE(NULLIF(m.downloaded_at,''), p.created_at)) AS latest
               $where
               GROUP BY a.id ORDER BY cnt DESC, bytes DESC""",
            args.toTypedArray()).use { cur ->
            val out = mutableListOf<AuthorStatRow>()
            while (cur.moveToNext()) {
                out.add(AuthorStatRow(
                    id = cur.getLong(0), platform = cur.getString(1) ?: "",
                    handle = cur.getString(2) ?: "", name = cur.getString(3) ?: "",
                    avatarUrl = cur.getString(4) ?: "",
                    mediaCount = cur.getInt(5),
                    photoCount = cur.getInt(6),
                    videoCount = cur.getInt(7),
                    postCount = cur.getInt(8),
                    bytes = cur.getLong(9),
                    latestTime = cur.getString(10) ?: "",
                ))
            }
            out
        }
    }

    /**
     * mirror 退役迁移：把 file_path/source_url 的镜像前缀改指同步目录原路径。
     * （2026-09-11 root 直读改造，条目登记回归「原路径共享引用」语义。）
     * mirrorPrefix 以 / 结尾；返回受影响行数。
     */
    fun repointMirrorPaths(mirrorPrefix: String, srcPrefix: String): Int {
        val stmt = readableDatabase.compileStatement(
            "SELECT COUNT(*) FROM media WHERE file_path LIKE ? || '%'")
        stmt.bindString(1, mirrorPrefix)
        val n = stmt.simpleQueryForLong().toInt()
        if (n == 0) return 0
        val cut = mirrorPrefix.length + 1
        writableDatabase.execSQL(
            "UPDATE media SET file_path = ? || substr(file_path, ?), " +
                "source_url = CASE WHEN source_url LIKE ? || '%' " +
                "THEN ? || substr(source_url, ?) ELSE source_url END " +
                "WHERE file_path LIKE ? || '%'",
            arrayOf<Any?>(srcPrefix, cut.toString(), mirrorPrefix, srcPrefix, cut.toString(), mirrorPrefix))
        return n
    }

    /** 某路径前缀下仍被引用的条目数（mirror 退役删除的安全阀）。 */
    fun countPathsUnder(prefix: String): Long {
        val stmt = readableDatabase.compileStatement(
            "SELECT COUNT(*) FROM media WHERE file_path LIKE ? || '%'")
        stmt.bindString(1, prefix)
        return stmt.simpleQueryForLong()
    }

    fun getMedia(id: Long): MediaItem? =
        readableDatabase.rawQuery(
            "SELECT $mediaCols FROM media m JOIN posts p ON p.id=m.post_row_id JOIN authors a ON a.id=p.author_id WHERE m.id=?",
            arrayOf<String>(id.toString())).use { if (it.moveToFirst()) mediaRow(it) else null }

    /** 软删除：移入回收站（保留文件，记录删除时间）。 */
    fun deleteMedia(id: Long): Boolean {
        writableDatabase.execSQL(
            "UPDATE media SET deleted=1, deleted_at=? WHERE id=?", arrayOf<Any?>(nowIso(), id))
        return true
    }

    /** 批量软删除。 */
    fun deleteMediaAll(ids: List<Long>) {
        if (ids.isEmpty()) return
        writableDatabase.execSQL(
            "UPDATE media SET deleted=1, deleted_at=? WHERE id IN (${ids.joinToString(",")})",
            arrayOf<Any?>(nowIso()))
    }

    fun restoreMedia(id: Long, taskId: Long? = null): Boolean {
        val db = writableDatabase
        if (taskId == null) {
            db.execSQL("UPDATE media SET deleted=0, deleted_at='' WHERE id=?", arrayOf<Any?>(id))
            return true
        }
        db.beginTransaction()
        try {
            if (taskStatus(db, taskId) != "running") return false
            val values = ContentValues().apply {
                put("deleted", 0); put("deleted_at", ""); put("task_id", taskId)
            }
            val changed = db.update("media", values, "id=?", arrayOf(id.toString())) > 0
            if (changed) db.setTransactionSuccessful()
            return changed
        } finally {
            db.endTransaction()
        }
    }

    fun restoreAll() {
        writableDatabase.execSQL("UPDATE media SET deleted=0, deleted_at='' WHERE deleted=1")
    }

    /** 回收站全部行：id → (file_path, thumb_path)。文件由调用方先删，成功后才 hardDeleteMedia。 */
    fun deletedRows(): List<Triple<Long, String, String>> {
        val out = mutableListOf<Triple<Long, String, String>>()
        readableDatabase.rawQuery(
            "SELECT id, file_path, thumb_path FROM media WHERE deleted=1", null).use { cur ->
            while (cur.moveToNext()) {
                out.add(Triple(cur.getLong(0), cur.getString(1) ?: "", cur.getString(2) ?: ""))
            }
        }
        return out
    }

    /** 硬删行（仅在实际文件删除成功后调用，防孤儿）。 */
    fun hardDeleteMedia(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        writableDatabase.execSQL(
            "DELETE FROM media WHERE id IN (${ids.joinToString(",")})")
    }

    /** 绝对路径是否已被登记为 file_path / thumb_path（残留清理判定用）。 */
    fun diskPathRegistered(path: String): Boolean =
        readableDatabase.rawQuery(
            "SELECT 1 FROM media WHERE file_path=? OR thumb_path=? LIMIT 1",
            arrayOf<String>(path, path)).use { it.moveToFirst() }

    /** SQL LIKE 通配转义（路径含 % _ \ 时不误匹配）。 */
    private fun likeEscape(s: String): String =
        s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /**
     * 目录退订（2026-09-11）：列出 file_path 位于 prefix/' 子树、且在本 App 私有目录之外
     * （excludeBase 前缀排除，共享引用语义只退外部登记）的条目。含回收站条目。
     * 返回 (id, thumb_path)——缩略图在本 App 私有目录内，由调用方顺带清理。
     */
    fun externalDirMedia(prefix: String, excludeBase: String): List<Pair<Long, String>> {
        val sel = StringBuilder("SELECT id, thumb_path FROM media WHERE file_path LIKE ? ESCAPE '\\'")
        val args = mutableListOf<String>(likeEscape(prefix) + "/%")
        if (excludeBase.isNotBlank()) {
            sel.append(" AND file_path NOT LIKE ? ESCAPE '\\'")
            args.add(likeEscape(excludeBase) + "/%")
        }
        return readableDatabase.rawQuery(sel.toString(), args.toTypedArray()).use { cur ->
            val out = mutableListOf<Pair<Long, String>>()
            while (cur.moveToNext()) out.add(cur.getLong(0) to (cur.getString(1) ?: ""))
            out
        }
    }

    /**
     * 陈旧登记清扫（2026-10-25）：同 externalDirMedia 口径，但带出 file_path，
     * 供同步时判定「登记过的文件已从目录消失」→ 硬删登记行 + 清缩略图。含回收站条目。
     */
    fun externalDirRows(prefix: String, excludeBase: String): List<Triple<Long, String, String>> {
        val sel = StringBuilder("SELECT id, file_path, thumb_path FROM media WHERE file_path LIKE ? ESCAPE '\\'")
        val args = mutableListOf<String>(likeEscape(prefix) + "/%")
        if (excludeBase.isNotBlank()) {
            sel.append(" AND file_path NOT LIKE ? ESCAPE '\\'")
            args.add(likeEscape(excludeBase) + "/%")
        }
        return readableDatabase.rawQuery(sel.toString(), args.toTypedArray()).use { cur ->
            val out = mutableListOf<Triple<Long, String, String>>()
            while (cur.moveToNext())
                out.add(Triple(cur.getLong(0), cur.getString(1) ?: "", cur.getString(2) ?: ""))
            out
        }
    }

    /** 目录退订执行：硬删该目录子树条目（文件不动，共享引用），返回解除登记条数。 */
    fun removeExternalDirRows(prefix: String, excludeBase: String): Int {
        val where = StringBuilder("file_path LIKE ? ESCAPE '\\'")
        val args = mutableListOf<String>(likeEscape(prefix) + "/%")
        if (excludeBase.isNotBlank()) {
            where.append(" AND file_path NOT LIKE ? ESCAPE '\\'")
            args.add(likeEscape(excludeBase) + "/%")
        }
        val n = readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM media WHERE $where", args.toTypedArray()).use {
            it.moveToFirst(); it.getInt(0)
        }
        if (n > 0) writableDatabase.execSQL("DELETE FROM media WHERE $where", args.toTypedArray())
        return n
    }

    fun listDeleted(limit: Int = 200, offset: Int = 0): List<MediaItem> =
        readableDatabase.rawQuery(
            "SELECT $mediaCols FROM media m JOIN posts p ON p.id=m.post_row_id JOIN authors a ON a.id=p.author_id WHERE m.deleted=1 ORDER BY m.id DESC LIMIT ? OFFSET ?",
            arrayOf(limit.toString(), offset.toString())).use { cur ->
            val out = mutableListOf<MediaItem>()
            while (cur.moveToNext()) out.add(mediaRow(cur))
            out
        }

    fun deletedCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM media WHERE deleted=1", null).use {
            it.moveToFirst(); it.getInt(0)
        }

    /** 回收站占用空间（字节）。 */
    fun deletedBytes(): Long =
        readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(file_size),0) FROM media WHERE deleted=1", null).use {
            it.moveToFirst(); it.getLong(0)
        }

    fun stats(): Stats {
        val byPlatform = mutableMapOf<String, Int>()
        readableDatabase.rawQuery(
            """SELECT p.platform, COUNT(*) FROM media m JOIN posts p ON p.id=m.post_row_id
            WHERE m.deleted=0 GROUP BY p.platform""", null).use { cur ->
            while (cur.moveToNext()) byPlatform[cur.getString(0)] = cur.getInt(1)
        }
        val byType = mutableMapOf<String, Int>()
        readableDatabase.rawQuery(
            "SELECT media_type, COUNT(*) FROM media WHERE deleted=0 GROUP BY media_type", null).use { cur ->
            while (cur.moveToNext()) byType[cur.getString(0) ?: ""] = cur.getInt(1)
        }
        readableDatabase.rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(file_size),0) FROM media WHERE deleted=0", null).use {
            it.moveToFirst()
            val authors = readableDatabase.rawQuery("SELECT COUNT(*) FROM authors", null).use { a ->
                a.moveToFirst(); a.getInt(0)
            }
            return Stats(it.getInt(0), it.getLong(1), authors, byPlatform, byType)
        }
    }

    // ---------- 收件箱 ----------

    /** Insert a canonical URL once; null means another capture already owns this inbox row. */
    fun captureInboxIfAbsent(url: String, platform: String, kind: String): Long? {
        val values = ContentValues().apply {
            put("url", url); put("platform", platform); put("kind", kind); put("captured_at", nowIso())
        }
        val id = writableDatabase.insertWithOnConflict("inbox", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        if (id != -1L) return id
        writableDatabase.execSQL("UPDATE inbox SET captured_at=? WHERE url=?",
            arrayOf<Any?>(nowIso(), url))
        return null
    }

    fun captureInbox(url: String, platform: String, kind: String): Long {
        captureInboxIfAbsent(url, platform, kind)
        return readableDatabase.rawQuery("SELECT id FROM inbox WHERE url=?", arrayOf<String>(url)).use {
            if (it.moveToFirst()) it.getLong(0) else throw IllegalStateException("收件箱记录写入失败")
        }
    }

    fun updateInboxMeta(id: Long, platform: String, kind: String, handle: String, name: String,
                        avatar: String, text: String, mediaCount: Int, preview: String = "") {
        writableDatabase.execSQL(
            """UPDATE inbox SET platform=?, kind=?,
            handle=CASE WHEN ?!='' THEN ? ELSE handle END,
            name=CASE WHEN ?!='' THEN ? ELSE name END,
            avatar_url=CASE WHEN ?!='' THEN ? ELSE avatar_url END,
            text=CASE WHEN ?!='' THEN ? ELSE text END,
            media_count=CASE WHEN ?>0 THEN ? ELSE media_count END,
            preview_url=CASE WHEN ?!='' THEN ? ELSE preview_url END WHERE id=?""",
            arrayOf<Any?>(platform, kind,
                handle, handle, name, name, avatar, avatar, text, text,
                mediaCount, mediaCount, preview, preview, id))
    }

    fun updateInboxStatus(id: Long, status: String, error: String = "", taskId: Long? = null) {
        writableDatabase.execSQL(
            "UPDATE inbox SET status=?, error=?, task_id=COALESCE(?, task_id) WHERE id=?",
            arrayOf<Any?>(status, error, taskId, id))
    }

    fun inboxByTask(taskId: Long): InboxItem? =
        readableDatabase.rawQuery("SELECT * FROM inbox WHERE task_id=?", arrayOf<String>(taskId.toString())).use {
            if (it.moveToFirst()) inboxRow(it) else null
        }

    fun inboxItem(id: Long): InboxItem? =
        readableDatabase.rawQuery("SELECT * FROM inbox WHERE id=?", arrayOf<String>(id.toString())).use {
            if (it.moveToFirst()) inboxRow(it) else null
        }

    /** 收件箱 URL 是否已存在（capture 查重；不受 listInbox LIMIT 300 影响）。 */
    fun inboxUrlExists(url: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM inbox WHERE url=? LIMIT 1", arrayOf<String>(url)).use { it.moveToFirst() }

    fun inboxCount(status: String = ""): Int =
        readableDatabase.rawQuery(
            if (status.isBlank()) "SELECT COUNT(*) FROM inbox" else "SELECT COUNT(*) FROM inbox WHERE status=?",
            if (status.isBlank()) null else arrayOf(status)
        ).use { it.moveToFirst(); it.getInt(0) }

    fun listInbox(status: String = "", limit: Int = 300, offset: Int = 0): List<InboxItem> {
        val sql = if (status.isBlank())
            "SELECT * FROM inbox ORDER BY id DESC LIMIT ? OFFSET ?"
        else "SELECT * FROM inbox WHERE status=? ORDER BY id DESC LIMIT ? OFFSET ?"
        val args = if (status.isBlank()) arrayOf(limit.toString(), offset.toString())
            else arrayOf(status, limit.toString(), offset.toString())
        return readableDatabase.rawQuery(sql, args).use { cur ->
            val out = mutableListOf<InboxItem>()
            while (cur.moveToNext()) out.add(inboxRow(cur))
            out
        }
    }

    /** All IDs for batch operations that must span the visible, paginated inbox window. */
    fun listInboxIds(statuses: List<String>): List<Long> {
        if (statuses.isEmpty()) return emptyList()
        val placeholders = statuses.joinToString(",") { "?" }
        return readableDatabase.rawQuery(
            "SELECT id FROM inbox WHERE status IN ($placeholders) ORDER BY id DESC",
            statuses.toTypedArray(),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
        }
    }

    fun removeInbox(id: Long) {
        writableDatabase.execSQL("DELETE FROM inbox WHERE id=?", arrayOf<Any?>(id))
    }

    private fun inboxRow(c: android.database.Cursor): InboxItem {
        val g = { i: Int -> c.getString(i) ?: "" }
        return InboxItem(c.getLong(0), g(1), g(2), g(3), g(4), g(5), g(6), g(7),
            c.getInt(8), g(9), g(10), c.getLong(11), g(12), g(13))
    }

    // ---------- tasks ----------

    fun insertTask(url: String, platform: String, kind: String): Long {
        val cv = ContentValues().apply {
            put("url", url); put("platform", platform); put("kind", kind); put("created_at", nowIso())
        }
        return writableDatabase.insert("tasks", null, cv)
    }

    fun updateTask(id: Long, vararg fields: Pair<String, Any?>) {
        if (fields.isEmpty()) return
        val sets = fields.joinToString(",") { "${it.first}=?" }
        val args = fields.map { it.second?.toString() ?: "" } + id.toString()
        writableDatabase.execSQL("UPDATE tasks SET $sets WHERE id=?", args.toTypedArray())
    }

    /** 字节级进度增量（大文件流式下载高频上报；原子累加，避免每块读回整行）。 */
    fun incTaskBytes(id: Long, delta: Long) {
        if (delta <= 0L) return
        writableDatabase.execSQL(
            "UPDATE tasks SET bytes = bytes + ? WHERE id=?", arrayOf<Any?>(delta.toString(), id.toString()))
    }

    fun getTask(id: Long): TaskItem? =
        readableDatabase.rawQuery("SELECT * FROM tasks WHERE id=?", arrayOf<String>(id.toString())).use {
            if (it.moveToFirst()) taskRow(it) else null
        }

    private fun taskRow(c: android.database.Cursor): TaskItem {
        val g = { i: Int -> c.getString(i) ?: "" }
        return TaskItem(c.getLong(0), g(1), g(2), g(3), g(4), g(5), g(6),
            c.getInt(7), c.getInt(8), c.getInt(9), c.getLong(10), g(11), g(12))
    }

    fun activeTaskCount(): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM tasks WHERE status IN ('queued','running','canceling')", null
    ).use { it.moveToFirst(); it.getInt(0) }

    fun taskStatusCounts(): Map<String, Int> = readableDatabase.rawQuery(
        "SELECT status, COUNT(*) FROM tasks GROUP BY status", null
    ).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) put(cursor.getString(0) ?: "", cursor.getInt(1))
        }
    }

    fun listTasks(limit: Int = 80): List<TaskItem> =
        readableDatabase.rawQuery(
            "SELECT * FROM tasks ORDER BY CASE WHEN status IN ('queued','running','canceling') THEN 0 ELSE 1 END, id DESC LIMIT ?",
            arrayOf<String>(limit.toString())).use { cur ->
            val out = mutableListOf<TaskItem>()
            while (cur.moveToNext()) out.add(taskRow(cur))
            out
        }

    fun deleteTask(id: Long) = writableDatabase.execSQL("DELETE FROM tasks WHERE id=?", arrayOf<Any?>(id))

    fun runningTaskIds(): List<Long> =
        readableDatabase.rawQuery(
            "SELECT id FROM tasks WHERE status IN ('queued','running','canceling')", null).use { cur ->
            val out = mutableListOf<Long>()
            while (cur.moveToNext()) out.add(cur.getLong(0))
            out
        }

    // ---------- proxy ----------

    fun upsertCandidate(type: String, host: String, port: Int, source: String): Long {
        writableDatabase.execSQL(
            """INSERT INTO proxy_candidates(type, host, port, source) VALUES(?,?,?,?)
            ON CONFLICT(type, host, port) DO UPDATE SET source=excluded.source""",
            arrayOf<Any?>(type, host, port, source))
        return readableDatabase.rawQuery(
            "SELECT id FROM proxy_candidates WHERE type=? AND host=? AND port=?",
            arrayOf<String>(type, host, port.toString())).use { it.moveToFirst(); it.getLong(0) }
    }

    fun updateCandidate(id: Long, latencyMs: Double?, speedMbps: Double?, score: Double, alive: Boolean) {
        writableDatabase.execSQL(
            "UPDATE proxy_candidates SET latency_ms=?, speed_mbps=?, score=?, alive=?, last_tested=? WHERE id=?",
            arrayOf<Any?>(latencyMs, speedMbps, score, if (alive) 1 else 0, nowIso(), id))
    }

    fun clearCandidates() = writableDatabase.execSQL("DELETE FROM proxy_candidates")

    fun candidates(): List<ProxyCand> =
        readableDatabase.rawQuery(
            "SELECT * FROM proxy_candidates ORDER BY score DESC, latency_ms IS NULL, latency_ms ASC", null).use { cur ->
            val out = mutableListOf<ProxyCand>()
            while (cur.moveToNext()) {
                out.add(ProxyCand(
                    cur.getLong(0), cur.getString(1), cur.getString(2), cur.getInt(3),
                    cur.getString(4) ?: "",
                    if (cur.isNull(5)) null else cur.getDouble(5),
                    if (cur.isNull(6)) null else cur.getDouble(6),
                    cur.getDouble(7), cur.getInt(8) == 1, cur.getString(9) ?: ""))
            }
            out
        }

    fun addProxyLog(event: String, detail: String) {
        writableDatabase.execSQL("INSERT INTO proxy_log(ts, event, detail) VALUES(?,?,?)",
            arrayOf<Any?>(nowIso(), event, ProxyUrl.redact(detail)))
        writableDatabase.execSQL(
            "DELETE FROM proxy_log WHERE id NOT IN (SELECT id FROM proxy_log ORDER BY id DESC LIMIT 200)")
    }

    fun redactProxyLogs() {
        val rows = readableDatabase.rawQuery("SELECT id, detail FROM proxy_log", null).use { cur ->
            buildList {
                while (cur.moveToNext()) add(cur.getLong(0) to (cur.getString(1) ?: ""))
            }
        }
        rows.forEach { (id, detail) ->
            val safe = ProxyUrl.redact(detail)
            if (safe != detail) writableDatabase.execSQL(
                "UPDATE proxy_log SET detail=? WHERE id=?", arrayOf<Any?>(safe, id))
        }
    }

    fun proxyLogs(limit: Int = 60): List<ProxyLogItem> =
        readableDatabase.rawQuery(
            "SELECT * FROM proxy_log ORDER BY id DESC LIMIT ?", arrayOf<String>(limit.toString())).use { cur ->
            val out = mutableListOf<ProxyLogItem>()
            while (cur.moveToNext()) {
                out.add(ProxyLogItem(cur.getLong(0), cur.getString(1) ?: "",
                    cur.getString(2) ?: "", cur.getString(3) ?: ""))
            }
            out
        }
}
