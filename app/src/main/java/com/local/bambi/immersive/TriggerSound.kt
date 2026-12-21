package com.local.bambi.immersive

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * 触发词音效（场景提示音）。
 *
 * **硬规则：播放期间不发声。** 音频本身是沉浸的主体，插任何提示音都会打断它。
 * 所以这里只服务「播放之外」的时机：穿脱制服、结算、锁定期、提醒。
 * 调用方自己保证不在播放中触发（见 [isPlaybackRunning] 一类的判断）。
 *
 * 用 SoundPool 而不是 MediaPlayer：片段只有几秒，SoundPool 起播快、开销小。
 */
object TriggerSound {

    private const val TAG = "BambiTrigger"

    /** 两次提示音之间的最小间隔：让上一条安静播完，不被后来的切碎。 */
    private const val COOLDOWN_MS = 6_000L

    // ---- 片段名（对应 assets/triggers/<name>.mp3）----
    const val BIMBO_DOLL = "bimbo_doll"
    const val BAMBI_SLEEP = "bambi_sleep"
    const val GOOD_GIRL = "good_girl"
    const val BAMBI = "bambi"
    const val BAMBI_FREEZE = "bambi_freeze"
    const val BAMBI_LIMP = "bambi_limp"
    const val UNIFORM_LOCK = "bambi_uniform_lock"
    const val SAFE_AND_SECURE = "safe_and_secure"
    const val BAMBI_RESET = "bambi_reset"
    const val SNAP_AND_FORGET = "snap_and_forget"
    const val PRIMPED = "primped_and_pampered"
    const val GIGGLETIME = "giggletime"
    const val DROP_FOR_COCK = "drop_for_cock"
    const val COCK_ZOMBIE = "cock_zombie_now"
    const val ZAP = "zap_cock_drain_obey"
    const val DOES_AS_TOLD = "bambi_does_as_shes_told"

    /** 当前正在播放的流 id。新片段来了先停它，保证任何时刻只响一个。 */
    private var currentStream: Int = 0

    private var pool: SoundPool? = null
    private val ids = ConcurrentHashMap<String, Int>()
    private var loaded = false

    private fun ensurePool(ctx: Context): SoundPool? {
        pool?.let { return it }
        val p = runCatching {
            SoundPool.Builder()
                .setMaxStreams(1)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .build()
        }.getOrNull() ?: return null
        p.setOnLoadCompleteListener { _, _, status ->
            if (status != 0) Log.w(TAG, "音效加载失败 status=$status")
        }
        // SoundPool 只有加载完成回调，没有播放完成回调（查过 android.jar 确认），
        // 所以"还在播吗"只能靠「起播时刻 + 片段时长」估算。
        pool = p
        return p
    }

    /** 上一次成功起播的墙钟时刻，用来做"连发只响一次"的闸门。 */
    private var lastPlayedAt: Long = 0L

    /** 当前这段的预计结束时刻。超过它就认为播完了。 */
    @Volatile
    private var expectedEndAt: Long = 0L

    /** 各片段的时长（毫秒），第一次用到时量一次并缓存。 */
    private val durations = ConcurrentHashMap<String, Long>()

    private fun durationOf(ctx: Context, name: String): Long {
        durations[name]?.let { return it }
        val ms = runCatching {
            // 按 44.1kHz 单声道 16bit 算：bytes / (44100*2) 秒
            val afd = ctx.assets.openFd("triggers/$name.mp3")
            val bytes = afd.length
            afd.close()
            (bytes / (44100.0 * 2.0) * 1000).toLong().coerceAtLeast(1500L)
        }.getOrElse { 6000L }
        durations[name] = ms
        return ms
    }

    /**
     * 播一次。名字不存在就静默跳过（瘦包/未打包时不炸）。
     * 注意：**不要**在播放音频期间调用。
     *
     * ## 连续触发只响一次
     *
     * 提示音是短句。几秒内连着来好几条时，如果每条都打断上一条，听起来就是一串碎片。
     * 所以这里有两道闸：
     *
     *  1. **不打断**：上一段预计还没播完（`now < expectedEndAt`）时，新请求直接忽略。
     *  2. **冷却**：距上次起播不足 [COOLDOWN_MS] 的请求直接丢弃（不排队）。
     *
     * 也就是说：连发 5 条通知，只响第一条，其余静默丢弃 —— 而不是响 5 个碎片。
     */
    fun play(ctx: Context, name: String) {
        if (!ImmersivePrefs.sceneSounds) return
        val now = System.currentTimeMillis()
        // 闸 1：上一段预计还在播，不打断
        if (now < expectedEndAt) {
            Log.d(TAG, "跳过 $name（上一段还在播，还剩 ${expectedEndAt - now}ms）")
            return
        }
        // 闸 2：冷却期内直接丢弃
        if (now - lastPlayedAt < COOLDOWN_MS) {
            Log.d(TAG, "跳过 $name（冷却中 ${now - lastPlayedAt}ms）")
            return
        }
        runCatching {
            val p = ensurePool(ctx) ?: return
            val id = ids[name] ?: load(ctx, p, name) ?: return
            val dur = durationOf(ctx, name)
            currentStream = p.play(id, 1f, 1f, 1, 0, 1f)
            if (currentStream != 0) {
                lastPlayedAt = now
                expectedEndAt = now + dur
            }
        }.onFailure { Log.w(TAG, "播放失败 $name: ${it.javaClass.simpleName}") }
    }

    private fun load(ctx: Context, p: SoundPool, name: String): Int? {
        val afd = runCatching { ctx.assets.openFd("triggers/$name.mp3") }.getOrNull() ?: run {
            // openFd 对压缩过的资源会失败；退回复制到临时文件
            return loadFromCopy(ctx, p, name)
        }
        val id = runCatching { p.load(afd, 1) }.getOrNull() ?: return null
        runCatching { afd.close() }
        ids[name] = id
        return id
    }

    private fun loadFromCopy(ctx: Context, p: SoundPool, name: String): Int? = runCatching {
        val dir = java.io.File(ctx.cacheDir, "triggers").apply { mkdirs() }
        val f = java.io.File(dir, "$name.mp3")
        if (!f.exists() || f.length() == 0L) {
            ctx.assets.open("triggers/$name.mp3").use { input ->
                f.outputStream().use { input.copyTo(it) }
            }
        }
        val id = p.load(f.absolutePath, 1)
        ids[name] = id
        id
    }.getOrNull()

    /** 是否已经把所有片段准备过（目前用于 UI 判断，可选）。 */
    fun isLoaded(): Boolean = loaded

    fun release() {
        runCatching { pool?.release() }
        pool = null
        ids.clear()
        loaded = false
    }
}
