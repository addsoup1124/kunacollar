package com.local.bambi.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.local.bambi.R
import com.local.bambi.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 前台服务 + MediaSession + MediaStyle 通知。
 * 播放器本身在 PlayerEngine 里，这里只负责"让系统知道在播什么"以及保活。
 */
class PlaybackService : Service() {

    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var foreground = false

    override fun onCreate() {
        super.onCreate()
        PlayerEngine.init(this)
        ensureChannel()

        session = MediaSession(this, "bambi-reminder").apply {
            setCallback(object : MediaSession.Callback() {
                // 系统媒体控件（通知、锁屏、耳机、车机）**不能绕过档位限制**。
                // 约束/支配档的语义是"播放期间不能暂停/切歌/拖进度"，那系统层不能是例外。
                private fun locked(): Boolean =
                    com.local.bambi.immersive.ImmersivePrefs.playbackLocked

                override fun onPlay() {
                    if (locked()) {
                        com.local.bambi.player.PlayLog.log(this@PlaybackService, "media-session PLAY ignored (locked)")
                        return
                    }
                    PlayerEngine.resume()
                }

                override fun onPause() {
                    // 2026-12-13：约束/支配档连系统暂停也不接受。
                    // 来电/别的 App 抢焦点是 PlayerEngine 的音频焦点回调直接处理的，
                    // 不经过这里，所以电话、导航播报照常让路并自动续播。
                    if (locked()) {
                        com.local.bambi.player.PlayLog.log(this@PlaybackService, "media-session PAUSE ignored (locked)")
                        return
                    }
                    com.local.bambi.player.PlayLog.log(this@PlaybackService, "media-session PAUSE -> pauseForSystem")
                    PlayerEngine.pauseForSystem()
                }
                // 系统/蓝牙发来的 STOP 不能当成"玩家按了停止"。
                // 它会从这些地方来：通知下滑清掉、耳机断开、切到别的媒体 App、
                // 车机/锁屏的停止键。按旧写法这里直接 stop()，后果是
                //   * 接管屏幕的计时归零（被当成"重置"的那个 bug）
                //   * 支配档的 App 限制被放掉（stop 会 releaseHold）
                // 退化成暂停：音频停下、计时和限制都保留，玩家点播放可以继续。
                override fun onStop() {
                    if (locked()) {
                        com.local.bambi.player.PlayLog.log(this@PlaybackService, "media-session STOP ignored (locked)")
                        return
                    }
                    com.local.bambi.player.PlayLog.log(this@PlaybackService, "media-session STOP -> pause (not stop)")
                    PlayerEngine.pauseForSystem()
                }
                override fun onSkipToNext() {
                    if (!locked()) PlayerEngine.next()
                }

                override fun onSkipToPrevious() {
                    if (!locked()) PlayerEngine.prev()
                }

                override fun onSeekTo(pos: Long) {
                    if (!locked()) PlayerEngine.seekTo(pos.toInt())
                }

                /**
                 * 耳机线控 / 车机按键可能直接以 KeyEvent 送进来，不走上面几个回调。
                 * 约束档与支配档整条吃掉（连默认分发也不给），顺便记一笔方便排查。
                 */
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    if (locked()) {
                        com.local.bambi.player.PlayLog.log(this@PlaybackService, "media-button ignored (locked)")
                        return true
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }
            })
            isActive = true
        }

        scope.launch {
            PlayerEngine.state.collectLatest { push(it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> PlayerEngine.toggle()
            ACTION_NEXT -> PlayerEngine.next()
            ACTION_PREV -> PlayerEngine.prev()
            ACTION_STOP -> PlayerEngine.stop()
            // 换档后重画通知/锁屏：push 会同时更新 MediaSession 的 actions
            // （否则锁屏上还摆着旧的暂停/切歌按钮），然后下面再重建一次通知。
            ACTION_REFRESH -> push(PlayerEngine.state.value)
        }
        // 必须在 5 秒内进入前台
        val n = buildNotification(PlayerEngine.state.value)
        if (!foreground) {
            ServiceCompat.startForeground(
                this, NOTIF_ID, n,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            )
            foreground = true
        } else {
            notificationManager().notify(NOTIF_ID, n)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * 从最近任务里划掉。服务默认不跟着任务走（START_STICKY），
     * 但国产系统可能在这里之后把进程也清掉 —— 记一笔，方便区分"暂停"和"被杀"。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        com.local.bambi.player.PlayLog.log(this, "PlaybackService onTaskRemoved（任务被划掉）")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        com.local.bambi.player.PlayLog.log(
            this, "PlaybackService onDestroy playing=${PlayerEngine.state.value.playing}",
        )
        scope.cancel()
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }

    private fun push(s: PlayerState) {
        val ses = session ?: return
        val track = s.current

        ses.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, track?.display ?: com.local.bambi.i18n.L.s(R.string.pb_not_playing))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, if (s.dayIndex > 0) "DAY ${s.dayIndex}" else null)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, com.local.bambi.i18n.L.s(R.string.pb_plan))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, s.durationMs.toLong())
                .build()
        )

        val state = when {
            s.error != null -> PlaybackState.STATE_ERROR
            s.playing -> PlaybackState.STATE_PLAYING
            s.prepared -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_NONE
        }
        val locked = com.local.bambi.immersive.ImmersivePrefs.playbackLocked
        ses.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    // 约束档与支配档不宣称任何系统动作：锁屏/车机就不会摆出能点的按钮。
                    if (locked) {
                        0L
                    } else {
                        PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
                    }
                )
                .setState(state, s.positionMs.toLong(), s.speed)
                .build()
        )

        val n = buildNotification(s)
        if (foreground) notificationManager().notify(NOTIF_ID, n)

        if (!s.playing && !s.prepared && s.error == null && s.queue.isEmpty()) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foreground = false
            stopSelf()
        }
    }

    private fun buildNotification(s: PlayerState): Notification {
        val track = s.current
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIcon = if (s.playing) android.R.drawable.ic_media_pause
        else android.R.drawable.ic_media_play

        val locked = com.local.bambi.immersive.ImmersivePrefs.playbackLocked
        val b = Notification.Builder(this, CHANNEL_PLAYBACK)
            .setSmallIcon(R.drawable.ic_stat_bambi)
            .setContentTitle(track?.display ?: com.local.bambi.i18n.L.s(R.string.pb_remind))
            .setContentText(
                if (s.dayIndex > 0) "DAY ${s.dayIndex}  ·  ${s.index + 1}/${s.queue.size}" else com.local.bambi.i18n.L.s(R.string.pb_preparing)
            )
            .setContentIntent(open)
            .setOngoing(s.playing)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(false)

        // 约束档与支配档不给任何播放按钮：需求是"播放期间不能暂停/切歌"，
        // 通知栏也不能是例外。沉浸档保持完整控制。
        if (!locked) {
            b.addAction(action(android.R.drawable.ic_media_previous, com.local.bambi.i18n.L.s(R.string.pb_prev), ACTION_PREV))
            b.addAction(action(toggleIcon, if (s.playing) com.local.bambi.i18n.L.s(R.string.pb_pause) else com.local.bambi.i18n.L.s(R.string.pb_play), ACTION_TOGGLE))
            b.addAction(action(android.R.drawable.ic_media_next, com.local.bambi.i18n.L.s(R.string.pb_next), ACTION_NEXT))
        }

        val style = Notification.MediaStyle()
        if (!locked) style.setShowActionsInCompactView(0, 1, 2)
        session?.sessionToken?.let { style.setMediaSession(it) }
        b.style = style

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) b.setColorized(false)
        return b.build()
    }

    private fun action(iconRes: Int, title: String, act: String): Notification.Action {
        val pi = PendingIntent.getService(
            this, act.hashCode(),
            Intent(this, PlaybackService::class.java).setAction(act),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Action.Builder(Icon.createWithResource(this, iconRes), title, pi).build()
    }

    private fun ensureChannel() {
        val nm = notificationManager()
        // 每次启动都 create：系统会按新名称/描述更新已有通道，切换语言后通知栏才是新语言。
        val ch = NotificationChannel(
            CHANNEL_PLAYBACK, com.local.bambi.i18n.L.s(R.string.pb_channel), NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = com.local.bambi.i18n.L.s(R.string.pb_channel_desc)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(ch)
    }

    private fun notificationManager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    companion object {
        const val CHANNEL_PLAYBACK = "playback"
        const val NOTIF_ID = 1001
        const val ACTION_TOGGLE = "com.local.bambi.TOGGLE"
        const val ACTION_NEXT = "com.local.bambi.NEXT"
        const val ACTION_PREV = "com.local.bambi.PREV"
        const val ACTION_STOP = "com.local.bambi.STOP"
        const val ACTION_REFRESH = "com.local.bambi.REFRESH"
    }
}
