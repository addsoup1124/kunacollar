package com.local.bambi.lock

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.local.bambi.data.LocalDay
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/**
 * 照片拍摄时间的**程序侧判定**。
 *
 * 锁打卡原来的漏洞：只把像素交给 API 判"有没有戴着"，图片里的时间一概不看，
 * 于是**一张很多年前的旧照片也能通过**。
 *
 * 现在拆开：
 *   · 程序负责 —— 这张照片是不是**今天拍的**（读拍摄时间）
 *   · API 负责 —— 画面里那个人**是不是真的戴着**（内容识别，与时间无关）
 *
 * 拍摄时间按可信度依次取：
 *   1. EXIF `DateTimeOriginal`（快门时刻，最可信）
 *   2. EXIF `DateTime`（文件修改时间）
 *   3. MediaStore `datetaken`（系统索引相册时读到的拍摄时间，相册选图走这条）
 *   4. 我们自己刚建的那个拍照文件（`cacheDir` 里，只有本 App 能写）
 *
 * **刻意不用** MediaStore `date_added`：那是"加入相册的时间"，用户今天把一张旧照片
 * 拷进手机，它就会是今天 —— 正好是最容易被拿来绕过的那个字段。
 *
 * EXIF 用系统自带的 `android.media.ExifInterface`（API 24+ 支持从 InputStream 构造），
 * 不引第三方库 —— 这个工程是离线构建，缓存里没有 androidx.exifinterface。
 */
object PhotoTime {

    /** 允许的"拍摄 → 提交"最大间隔。防止今天凌晨拍一张、晚上再拿来用。 */
    private const val MAX_AGE_MS = 60L * 60 * 1000

    /** 未来时间的容忍度（相机时钟轻微偏快不算造假）。 */
    private const val FUTURE_SLACK_MS = 5L * 60 * 1000

    /** 判定结果。每一种都对应一句给用户看的话（文案在 UI 层取，数据层不带 Context 文案）。 */
    sealed interface Check {
        /** 通过。source 说明时间是从哪儿读到的，方便排查。 */
        data class Ok(val shotAt: Long, val source: Source) : Check

        /** 读到时间了，但不是今天。 */
        data class WrongDay(val shotAt: Long, val source: Source) : Check

        /** 是今天，但离现在超过 [MAX_AGE_MS]。 */
        data class TooOld(val shotAt: Long, val source: Source) : Check

        /** 三处都读不到时间 —— 不能用（否则"随便挑一张"就成立了）。 */
        data object Unknown : Check
    }

    enum class Source { EXIF_ORIGINAL, EXIF_DATETIME, MEDIASTORE, CAMERA_FILE }

    /**
     * 校验这张照片的拍摄时间。
     *
     * @param cameraFile 走「拍照」时我们自己创建的文件；从相册选图时传 null。
     *   EXIF / MediaStore 都读不到时才用它兜底 —— 这个文件在 `cacheDir` 里刚建，
     *   路径只有本 App 能写，比相册里随手挑的一张可信得多。
     */
    fun check(
        ctx: Context,
        uri: Uri,
        cameraFile: File? = null,
        now: Long = System.currentTimeMillis(),
    ): Check {
        val found = readShotTime(ctx, uri, cameraFile) ?: return Check.Unknown
        val (shotAt, source) = found

        // 未来时间：相机时钟被改过，或者图是伪造的
        if (shotAt > now + FUTURE_SLACK_MS) return Check.Unknown

        val shotDay = Instant.ofEpochMilli(shotAt)
            .atZone(ZoneId.systemDefault())
            .toLocalDate()
            .toEpochDay()
        if (shotDay != LocalDay.today()) return Check.WrongDay(shotAt, source)
        if (now - shotAt > MAX_AGE_MS) return Check.TooOld(shotAt, source)

        return Check.Ok(shotAt, source)
    }

    /** 把 epoch 毫秒格式化成 `11-23 13:40`，提示用户"读到的是这个时间"。 */
    fun format(shotAt: Long): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(java.util.Date(shotAt))

    // ---------------- 读取 ----------------

    private fun readShotTime(ctx: Context, uri: Uri, cameraFile: File?): Pair<Long, Source>? {
        readExifTime(ctx, uri)?.let { return it }
        readMediaStoreTaken(ctx, uri)?.let { return it to Source.MEDIASTORE }
        cameraFile?.takeIf { it.isFile && it.length() > 0 }
            ?.lastModified()?.takeIf { it > 0L }
            ?.let { return it to Source.CAMERA_FILE }
        return null
    }

    /**
     * 读 EXIF 拍摄时间。
     *
     * 优先级：`TAG_DATETIME_ORIGINAL`（真正的快门时刻）→ `TAG_DATETIME`（文件修改时间）。
     */
    private fun readExifTime(ctx: Context, uri: Uri): Pair<Long, Source>? {
        val tags = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val exif = android.media.ExifInterface(input)
                val original = exif.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL)
                val plain = exif.getAttribute(android.media.ExifInterface.TAG_DATETIME)
                val offset = exif.getAttribute(android.media.ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
                Triple(original, plain, offset)
            }
        }.getOrNull() ?: return null

        val (original, plain, offset) = tags
        original?.takeIf { it.isNotBlank() }?.let { raw ->
            parseExifDate(raw, offset)?.let { return it to Source.EXIF_ORIGINAL }
        }
        plain?.takeIf { it.isNotBlank() }?.let { raw ->
            parseExifDate(raw, offset)?.let { return it to Source.EXIF_DATETIME }
        }
        return null
    }

    /** MediaStore 的 `datetaken`（毫秒）。相册选图时通常能拿到。 */
    private fun readMediaStoreTaken(ctx: Context, uri: Uri): Long? = runCatching {
        ctx.contentResolver.query(
            uri,
            arrayOf(MediaStore.Images.Media.DATE_TAKEN),
            null, null, null,
        )?.use { c ->
            if (!c.moveToFirst()) return@use null
            val idx = c.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
            if (idx < 0 || c.isNull(idx)) null else c.getLong(idx).takeIf { it > 0L }
        }
    }.getOrNull()

    /**
     * EXIF 的时间格式是 `yyyy:MM:dd HH:mm:ss`（**不带时区**）。
     *
     * `TAG_OFFSET_TIME_ORIGINAL` 里可能带 `+08:00`；有就按它解释，没有就按设备本地时区
     * —— 手机相机会写本地时间，这样解释是对的。
     */
    private fun parseExifDate(raw: String, offset: String?): Long? {
        val text = raw.trim()
        val fmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply { isLenient = false }
        val parsed = runCatching { fmt.parse(text) }.getOrNull() ?: return null

        val zone: ZoneId = offset?.trim()?.takeIf { it.isNotEmpty() }?.let { off ->
            runCatching { ZoneOffset.of(off) }.getOrNull() ?: ZoneId.systemDefault()
        } ?: ZoneId.systemDefault()

        // parsed 的 instant 是按默认时区算出来的，这里按 EXIF 自己的时区还原成本地时间再换算
        val local = LocalDateTime.ofInstant(parsed.toInstant(), ZoneId.systemDefault())
        return local.atZone(zone).toInstant().toEpochMilli()
    }
}
