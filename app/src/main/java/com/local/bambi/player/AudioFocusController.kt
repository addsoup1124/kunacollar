package com.local.bambi.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * 播放引擎的音频焦点控制（从 PlayerEngine.kt 拆出，行为不变）：
 * 请求/交还 AUDIOFOCUS_GAIN，来电/别的 App 抢焦点时回调暂停，瞬时 duck 回调降低音量，
 * GAIN 回调恢复音量并在「刚被抢走」后自动续播（沉浸及以上没有播放键）。
 */
internal class AudioFocusController(
    private val context: () -> Context?,
    private val onLoss: () -> Unit,
    private val onDuck: (volume: Float) -> Unit,
    private val onGain: () -> Unit,
) {
    private var focusRequest: AudioFocusRequest? = null
    var pausedByFocus: Boolean = false

    /** 交还音频焦点（只在会话真的结束 stop 时调，暂停不调）。 */
    fun abandon() {
        val ctx = context() ?: return
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        }
        // 焦点已经还了，上一次"被抢焦点"的标记就没意义了；
        // 留着它会让下一次拿到 GAIN 时误以为该自动续播。
        pausedByFocus = false
    }

    fun request(): Boolean {
        val ctx = context() ?: return false
        val am = ctx.getSystemService(AudioManager::class.java) ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener { change ->
                    when (change) {
                        // 来电/别的 App 抢焦点：必须让路（电话永远放行）；记住"被抢走"，回来好自动续上。
                        AudioManager.AUDIOFOCUS_LOSS,
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                            pausedByFocus = true
                            onLoss()
                        }
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> onDuck(0.3f)
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            onDuck(1f)
                            if (pausedByFocus) {
                                pausedByFocus = false
                                onGain()
                            }
                        }
                    }
                }
                .build()
                .also { focusRequest = it }
            am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) ==
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }
}
