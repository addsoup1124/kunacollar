package com.local.bambi.immersive

import com.local.bambi.R

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import java.io.File

/**
 * 手机制服的「身份层」：系统铃声 + 桌面图标/名称。
 *
 * ## 场景化铃声（v5.51）
 *
 * 以前是"所有通知 + 来电全换成同一个铃铛"。实际用起来就是我方说的"乱"：
 * 消息、来电、任何提醒都是同一个声音，分不清是什么事。
 *
 * 现在按**触发器在清单里的语义**分配场景，每个场景用自己的片段：
 *
 * | 场景           | 片段            | 清单里写的含义               |
 * |----------------|-----------------|------------------------------|
 * | 消息通知       | GOOD GIRL       | 加深触发器 / 快乐            |
 * | 来电铃声       | BAMBI SLEEP     | 睡眠触发器，带来 Bambi       |
 * | 闹钟           | BIMBO DOLL      | 带你进入诱导状态             |
 *
 * 这三个是 Android 允许第三方改的默认音。改不了的有：
 *   - 充电提示音、USB 连接音（系统 UI 音效，第三方无权）
 *   - 单个 App 自己的通知音（微信/QQ 有独立设置，不跟随系统）
 *
 * 脱下时把三类旧值分别写回，再删掉 MediaStore 里的片段。
 *
 * 片段物理文件放在 getExternalMediaDirs()（Android/media/<包名>/）而不是公共 Ringtones：
 * 这些文件随卸载删除，系统铃声 URI 失效后会回退到内置默认音，不会卸载后还响 Bambi 片段。
 */
object UniformExtras {

    private const val SP = "uniform"

    /**
     * 场景 -> 资源路径。key 是场景名，value 是 assets 里的 mp3。
     * 这三个片段都是 triggers/ 下的，并且已经做过头尾静音裁剪，
     * 起播时 0.3 秒内就出声，适合当提示音。
     */
    private val SCENE_CLIPS = linkedMapOf(
        "notify" to "triggers/good_girl.mp3",      // 消息：GOOD GIRL（快乐/正面强化）
        "ringtone" to "triggers/bambi_sleep.mp3",  // 来电：BAMBI SLEEP（最长，适合持续响铃）
        "alarm" to "triggers/bimbo_doll.mp3",      // 闹钟：BIMBO DOLL（诱导状态）
    )

    /** 媒体库里的显示名（每个场景一个，方便脱下时按名清理）。 */
    private fun clipName(scene: String) = "bambi-$scene.mp3"

    /** 没记录到原值时的兜底：系统内置。 */
    private const val DEFAULT_NOTIFICATION = "content://settings/system/notification_sound"
    private const val DEFAULT_RINGTONE = "content://settings/system/ringtone"
    private const val DEFAULT_ALARM = "content://settings/system/alarm_alert"

    fun apply(ctx: Context) {
        // 图标/名字不在这里切：交给 LauncherState（它还要看播放状态决定叫哪个）。
        runCatching { setSound(ctx) }
            .onFailure { Uniform.log(ctx, "铃声切换失败：${it.message ?: it.javaClass.simpleName}") }
        runCatching { LauncherState.onUniformChanged(ctx) }
        runCatching { com.local.bambi.widget.WidgetUpdater.refresh(ctx) }
    }

    /**
     * 手机制服还穿着时，保证三个系统铃声仍然指向制服片段。
     *
     * 修复：用户曾在系统设置里把铃声改回系统铃声，Bambi 只在「穿制服」那一下 setSound，
     * 之后回前台/每日换壁纸都不会重新套用，导致壁纸还在但铃声回不到制服（系统选择器里
     * 也看不到 Android/media/<包名>/ 下的片段）。这里仅在确实被改离时重套，不动壁纸/图标，
     * 也不改 sound/old* 原始记录。
     */
    @Synchronized
    fun enforceSoundIfUniformOn(ctx: Context): Boolean {
        val resolver = ctx.contentResolver
        val curNotif = runCatching { Settings.System.getString(resolver, Settings.System.NOTIFICATION_SOUND) }.getOrNull()
        val curRing = runCatching { Settings.System.getString(resolver, Settings.System.RINGTONE) }.getOrNull()
        val curAlarm = runCatching { Settings.System.getString(resolver, Settings.System.ALARM_ALERT) }.getOrNull()
        val allOurs = isOurSound(ctx, curNotif) && isOurSound(ctx, curRing) && isOurSound(ctx, curAlarm)
        // 光看 URI 不够：MediaStore 行被系统/用户删掉后，设置里仍可能留着旧的 content URI；
        // 这时 isOurSound 仍为 true（等于我们记录的 storedUris），但实际放不出声，必须重新写片段。
        fun readable(uri: String?): Boolean = !uri.isNullOrEmpty() && soundUriExists(ctx, uri)
        val allReadable = readable(curNotif) && readable(curRing) && readable(curAlarm)
        if (allOurs && allReadable) return true
        Uniform.log(
            ctx,
            if (allOurs) "检测到制服铃声片段缺失（媒体行被删除），重新写入"
            else "检测到系统铃声被改离制服，重新套用",
        )
        setSound(ctx)
        val afterNotif = runCatching { Settings.System.getString(resolver, Settings.System.NOTIFICATION_SOUND) }.getOrNull()
        val afterRing = runCatching { Settings.System.getString(resolver, Settings.System.RINGTONE) }.getOrNull()
        val afterAlarm = runCatching { Settings.System.getString(resolver, Settings.System.ALARM_ALERT) }.getOrNull()
        return isOurSound(ctx, afterNotif) && isOurSound(ctx, afterRing) && isOurSound(ctx, afterAlarm) &&
            readable(afterNotif) && readable(afterRing) && readable(afterAlarm)
    }

    fun restore(ctx: Context) {
        runCatching { restoreSoundIfPending(ctx) }
            .onFailure { Uniform.log(ctx, "铃声还原失败：${it.message ?: it.javaClass.simpleName}") }
        runCatching { LauncherState.onUniformChanged(ctx) }
        runCatching { com.local.bambi.widget.WidgetUpdater.refresh(ctx) }
    }

    // ---------------- 铃声 ----------------

    private fun sp(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    private fun setSound(ctx: Context) {
        val p = sp(ctx)
        val resolver = ctx.contentResolver

        // 先看权限够不够。不够就**明确记一笔**，不要假装成功 ——
        // 之前就是这里静默失败，日志写着"已切换"但系统里一点没变。
        //
        // 设铃声本身**只**要求「修改系统声音」（WRITE_SETTINGS）。
        // READ_MEDIA_AUDIO 是另一条用途：识别/清理旧版（含早期英文包）留在公共媒体库的 bambi-* 片段。
        // 之前还要求 READ_MEDIA_AUDIO，那是错的：
        //   - 往 MediaStore 里塞自己生成的片段，属于"写自己的媒体"，不需要读别人媒体的权限；
        //   - 这个权限连 manifest 都没声明（pm grant 无效），于是判断恒为 false，
        //     结果铃声永远切不过去，日志还天天写"缺少音频媒体权限"。
        val canWrite = runCatching { Settings.System.canWrite(ctx) }.getOrDefault(false)
        if (!canWrite) {
            Uniform.log(ctx, com.local.bambi.i18n.L.s(R.string.ue_no_write_settings))
            return
        }

        // 旧值只在第一次穿的时候存。存之前要防一个坑：
        // 如果当前值指向的已经是我们的片段（重装后 saved 丢了，但系统里还挂着），
        // 那就不能把它当成"原始铃声"存下来，否则永远还原不回去。
        if (!p.getBoolean("sound/saved", false)) {
            val curNotif = Settings.System.getString(resolver, Settings.System.NOTIFICATION_SOUND)
            val curRing = Settings.System.getString(resolver, Settings.System.RINGTONE)
            val curAlarm = Settings.System.getString(resolver, Settings.System.ALARM_ALERT)
            val eN = isOurSound(ctx, curNotif)
            val eR = isOurSound(ctx, curRing)
            val eA = isOurSound(ctx, curAlarm)
            p.edit()
                .putString("sound/oldNotif", if (eN) null else curNotif)
                .putString("sound/oldRing", if (eR) null else curRing)
                .putString("sound/oldAlarm", if (eA) null else curAlarm)
                .putBoolean("sound/saved", true)
                .apply()
            if (eN || eR || eA) {
                Uniform.log(ctx, "检测到铃声仍指向上次的制服片段，已跳过保存为原值")
            }
        }

        // 按场景分别指向各自片段
        val notif = ensureClipUri(ctx, "notify")
        val ring = ensureClipUri(ctx, "ringtone")
        val alarm = ensureClipUri(ctx, "alarm")
        val switched = runCatching {
            require(notif != null && ring != null && alarm != null) { "提示音文件准备失败" }
            setDefault(ctx, RingtoneManager.TYPE_NOTIFICATION, notif)
            setDefault(ctx, RingtoneManager.TYPE_RINGTONE, ring)
            setDefault(ctx, RingtoneManager.TYPE_ALARM, alarm)
            val readN = Settings.System.getString(resolver, Settings.System.NOTIFICATION_SOUND)
            val readR = Settings.System.getString(resolver, Settings.System.RINGTONE)
            val readA = Settings.System.getString(resolver, Settings.System.ALARM_ALERT)
            if (!isOurSound(ctx, readN) || !isOurSound(ctx, readR) || !isOurSound(ctx, readA)) {
                error("系统没有接受新的提示音 URI（readback not ours）")
            }
            p.edit()
                .putString("sound/uriNotif", notif.toString())
                .putString("sound/uriRing", ring.toString())
                .putString("sound/uriAlarm", alarm.toString())
                .putBoolean("sound/mediaPrivate", true)
                .apply()
            true
        }.getOrElse {
            Uniform.log(ctx, "写系统铃声失败：" + (it.message ?: it.javaClass.simpleName))
            false
        }
        if (switched) {
            // 只有三个系统设置都切成功后才删旧片段（旧版放在公共 Ringtones 的副本、上次的副本）。
            val keepIds = listOfNotNull(notif, ring, alarm)
                .mapNotNull { runCatching { ContentUris.parseId(it) }.getOrNull() }
                .toSet()
            queryClips(ctx, null).forEach { old ->
                val oldId = runCatching { ContentUris.parseId(old) }.getOrNull()
                if (oldId == null || oldId !in keepIds) {
                    runCatching { ctx.contentResolver.delete(old, null, null) }
                }
            }
            Uniform.log(ctx, "铃声已按场景切换：通知=GOOD GIRL 来电=BAMBI SLEEP 闹钟=BIMBO DOLL")
        }
    }

    /** 我们上次写进系统设置的三条 URI（穿制服时记下的）。 */
    private fun storedUris(ctx: Context): List<String> = sp(ctx).let { p ->
        listOfNotNull(
            p.getString("sound/uriNotif", null),
            p.getString("sound/uriRing", null),
            p.getString("sound/uriAlarm", null),
        )
    }

    /**
     * 当前系统铃声是不是制服的片段。
     *
     * 两条路都要走：MediaStore 里按 bambi-* 名字查（能查到就用它），
     * 以及跟我们上次写进去的 URI 比对 —— 后者在没有读媒体权限、或媒体行被删掉时仍然有效，
     * 之前"制服关了铃声还在"就是因为只有第一条路、查不到就判成"不是我们的"。
     */
    private fun isOurSound(ctx: Context, cur: String?): Boolean {
        if (isOurClip(ctx, cur)) return true
        if (cur.isNullOrEmpty()) return false
        val curId = cur.substringAfterLast('/').substringBefore('?')
        return storedUris(ctx).any { stored ->
            stored == cur ||
                (curId.isNotEmpty() && curId.all(Char::isDigit) &&
                    stored.substringAfterLast('/').substringBefore('?') == curId)
        }
    }

    /** 这个 URI 是不是我们插入的片段？ */
    private fun isOurClip(ctx: Context, uri: String?): Boolean {
        if (uri.isNullOrEmpty()) return false
        val id = runCatching {
            val u = Uri.parse(uri)
            if (u.authority?.startsWith("0@") == true || u.authority?.contains("media") == true) {
                u.pathSegments.lastOrNull()?.toLongOrNull()
            } else {
                null
            }
        }.getOrNull()
        if (id != null) {
            for (c in queryClips(ctx, null)) {
                if (ContentUris.parseId(c) == id) return true
            }
            return false
        }
        val name = uri.substringAfterLast('/').substringBefore('?')
        return name.startsWith("bambi-")
    }

    /**
     * 把片段写进 getExternalMediaDirs() 的 Android/media/<包名>/，并插入 MediaStore 行返回 content URI。
     *
     * 为什么不用公共 Ringtones：那些文件卸载后仍在；为什么不用 FileProvider：MIUI 不接受
     * 私有 FileProvider URI 作为系统默认铃声。Android/media/<包名>/ 是系统认可的 MediaStore 位置，
     * 同时属于应用专属媒体目录，卸载时系统会连同文件一起删除。
     */
    private fun ensureClipUri(ctx: Context, scene: String): Uri? {
        val asset = SCENE_CLIPS[scene] ?: return null
        val want = clipName(scene)
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, want)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            put(MediaStore.Audio.Media.IS_MUSIC, 0)
            put(MediaStore.Audio.Media.IS_NOTIFICATION, 1)
            put(MediaStore.Audio.Media.IS_RINGTONE, 1)
            put(MediaStore.Audio.Media.IS_ALARM, 1)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Android/media/${ctx.packageName}/")
            } else {
                val dir = ctx.getExternalMediaDirs()?.firstOrNull() ?: return null
                if (!dir.exists() && !dir.mkdirs()) return null
                @Suppress("DEPRECATION")
                put(MediaStore.Audio.Media.DATA, File(dir, want).absolutePath)
            }
        }
        val item = runCatching { ctx.contentResolver.insert(collection, values) }.getOrNull()
            ?: return null
        val written = runCatching {
            ctx.contentResolver.openOutputStream(item)?.use { out ->
                ctx.assets.open(asset).use { it.copyTo(out) }
            } != null
        }.getOrDefault(false)
        if (!written) {
            runCatching { ctx.contentResolver.delete(item, null, null) }
            return null
        }
        return item
    }

    /** 查我们插入的媒体行。name 为 null 表示"所有 bambi-* 片段"。 */
    private fun queryClips(ctx: Context, name: String?): List<Uri> {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val sel = if (name != null) "${MediaStore.Audio.Media.DISPLAY_NAME}=?" else
            "${MediaStore.Audio.Media.DISPLAY_NAME} LIKE ?"
        val args = if (name != null) arrayOf(name) else arrayOf("bambi-%")
        val out = mutableListOf<Uri>()
        runCatching {
            ctx.contentResolver.query(
                collection,
                arrayOf(MediaStore.Audio.Media._ID),
                sel,
                args,
                null,
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                while (c.moveToNext()) out += ContentUris.withAppendedId(collection, c.getLong(idCol))
            }
        }
        return out
    }

    /**
     * 还原系统铃声。返回 true = 已还原 / 本来就没有制服片段挂着。
     *
     * 这里**不看**「制服是否还穿着」那个标志：标志可能因为上次还原失败被提前清掉，
     * 但系统里还挂着 bambi-* 片段（用户看到的就是"制服关了、通知音还是制服那个"）。
     * 所以只要检测到系统铃声指的还是我们的片段，就还原。
     *
     * 另外两条硬规矩：
     *   * 没有「修改系统声音」权限时**不 pretend success**，保留原值记录，下次再试；
     *   * 写完之后逐个核对，确认真不是我们的片段了，才清记录、删媒体行。
     *     之前是先清记录再写，写失败就永久失去原值 —— 再也还原不回去。
     */
    fun restoreSoundIfPending(ctx: Context): Boolean {
        val p = sp(ctx)
        val resolver = ctx.contentResolver
        val curNotif = runCatching { Settings.System.getString(resolver, Settings.System.NOTIFICATION_SOUND) }.getOrNull()
        val curRing = runCatching { Settings.System.getString(resolver, Settings.System.RINGTONE) }.getOrNull()
        val curAlarm = runCatching { Settings.System.getString(resolver, Settings.System.ALARM_ALERT) }.getOrNull()

        val saved = p.getBoolean("sound/saved", false)
        val pending = saved || isOurSound(ctx, curNotif) || isOurSound(ctx, curRing) || isOurSound(ctx, curAlarm)
        if (!pending) return true

        val canWrite = runCatching { Settings.System.canWrite(ctx) }.getOrDefault(false)
        if (!canWrite) {
            Uniform.log(ctx, "铃声还原不了：缺少【修改系统声音】，铃声还挂在制服片段上；去系统设置给 bambi 打开后会自动再试")
            // 系统不允许 App 自己开这个权限，只能给一条通知直达授权页；
            // 6 小时内最多提示一次，别刷屏。回到 App 会自动重试（见 Uniform.healPendingSound）。
            val now = System.currentTimeMillis()
            if (now - p.getLong("sound/notifiedAt", 0L) > 6 * 3600_000L) {
                p.edit().putLong("sound/notifiedAt", now).apply()
                runCatching {
                    com.local.bambi.notify.ReminderNotifier.showWriteSettingsNeeded(ctx)
                }
            }
            return false
        }

        val savedNotif = p.getString("sound/oldNotif", null)
        val savedRing = p.getString("sound/oldRing", null)
        val savedAlarm = p.getString("sound/oldAlarm", null)

        // 目标值要满足两个条件才敢写：
        //   1) 不是我们自己的片段（历史记录可能把片段误存成了"原值"）；
        //   2) 是系统里真实存在的铃声 —— MIUI 的系统设置会校验 URI，
        //      像 content://0@media/... 这种写进去会被直接忽略（吃了这个亏）。
        fun target(type: Int, saved: String?, defaultUri: String): String {
            if (!saved.isNullOrEmpty() && !isOurSound(ctx, saved) && soundUriExists(ctx, saved)) return saved
            return pickSystemSound(ctx, type) ?: defaultUri
        }

        val targets = listOf(
            Triple(RingtoneManager.TYPE_NOTIFICATION, Settings.System.NOTIFICATION_SOUND,
                target(RingtoneManager.TYPE_NOTIFICATION, savedNotif, DEFAULT_NOTIFICATION)),
            Triple(RingtoneManager.TYPE_RINGTONE, Settings.System.RINGTONE,
                target(RingtoneManager.TYPE_RINGTONE, savedRing, DEFAULT_RINGTONE)),
            Triple(RingtoneManager.TYPE_ALARM, Settings.System.ALARM_ALERT,
                target(RingtoneManager.TYPE_ALARM, savedAlarm, DEFAULT_ALARM)),
        )
        Uniform.log(
            ctx,
            "还原目标：通知=${targets[0].third.take(120)} 来电=${targets[1].third.take(120)} 闹钟=${targets[2].third.take(120)}",
        )

        var ok = true
        targets.forEach { (type, key, value) ->
            fun readBack(): String? = runCatching { Settings.System.getString(resolver, key) }.getOrNull()
            putSetting(ctx, type, value)
            var now = readBack()
            var state = SoundRestorePolicy.classify(now, value, null, isOurSound(ctx, now))
            if (state == SoundRestoreState.RESTORE_PENDING) {
                // 旧记录可能已失效（旧 URI 被 ROM 删除/拒写/写后读不回），用系统铃声列表里的真实音兜底。
                val fallback = pickSystemSound(ctx, type)
                if (!fallback.isNullOrEmpty() && fallback != value) {
                    putSetting(ctx, type, fallback)
                    now = readBack()
                    state = SoundRestorePolicy.classify(now, value, fallback, isOurSound(ctx, now))
                    if (state == SoundRestoreState.FALLBACK_RESTORED) {
                        Uniform.log(ctx, "铃声原目标不可用，已用系统备用铃声还原：类型=$type uri=${fallback.take(120)}")
                    }
                }
            }
            // 仅「读回严格等于原目标 / 备用目标且不是我们的片段」才算该类型恢复完成；
            // 读回 null、写入被忽略、读回其它 URI 都保持 pending，保留原值记录与媒体供下次重试。
            if (state == SoundRestoreState.RESTORE_PENDING) ok = false
        }
        if (!ok) {
            val nAfter = runCatching { Settings.System.getString(resolver, Settings.System.NOTIFICATION_SOUND) }.getOrNull()
            val rAfter = runCatching { Settings.System.getString(resolver, Settings.System.RINGTONE) }.getOrNull()
            val aAfter = runCatching { Settings.System.getString(resolver, Settings.System.ALARM_ALERT) }.getOrNull()
            Uniform.log(
                ctx,
                "铃声还原未完全成功，保留原值记录，下次继续尝试（读回：通知=${nAfter?.take(120)} 来电=${rAfter?.take(120)} 闹钟=${aAfter?.take(120)}）",
            )
            return false
        }

        // 确认系统已经不是我们的片段了，才清记录、删媒体行
        queryClips(ctx, null).forEach { runCatching { ctx.contentResolver.delete(it, null, null) } }
        deleteUniformClipFiles(ctx)
        p.edit()
            .remove("sound/saved")
            .remove("sound/oldNotif")
            .remove("sound/oldRing")
            .remove("sound/oldAlarm")
            .remove("sound/uriNotif")
            .remove("sound/uriRing")
            .remove("sound/uriAlarm")
            .remove("sound/mediaPrivate")
            .apply()
        Uniform.log(ctx, "铃声已还原")
        // 还原成功，把"去授权"那条通知收掉（没有就 no-op）
        runCatching { com.local.bambi.notify.ReminderNotifier.cancelWriteSettingsNeeded(ctx) }
        return true
    }
    /**
     * 从系统铃声列表里挑一个真实存在的音，用作"没记下原值"时的兜底。
     *
     * 不能直接写 Settings.System.DEFAULT_NOTIFICATION_URI（content://settings/system/...）：
     * MIUI 的 SettingsProvider 会校验 URI，这种形式写进去不生效。
     */
    private fun pickSystemSound(ctx: Context, type: Int): String? = runCatching {
        // HyperOS 上 RingtoneManager.cursor 可能拿不到系统内置铃声；直接查 MediaStore 的
        // internal/external audio 行（is_ringtone/is_notification/is_alarm 标志），并跳过我们的片段。
        val flag = when (type) {
            RingtoneManager.TYPE_NOTIFICATION -> MediaStore.Audio.Media.IS_NOTIFICATION
            RingtoneManager.TYPE_ALARM -> MediaStore.Audio.Media.IS_ALARM
            else -> MediaStore.Audio.Media.IS_RINGTONE
        }
        for (collection in listOf(
            MediaStore.Audio.Media.INTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        )) {
            val found = ctx.contentResolver.query(
                collection,
                arrayOf(MediaStore.Audio.Media._ID),
                "$flag=1",
                null,
                null,
            )?.use { c ->
                var result: String? = null
                while (c.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, c.getLong(0)).toString()
                    if (!isOurSound(ctx, uri)) {
                        result = uri
                        break
                    }
                }
                result
            }
            if (!found.isNullOrEmpty()) return@runCatching found
        }
        // 某些 ROM 的媒体标志为空：退回 RingtoneManager 的列表；最后才用 settings/system 默认 URI。
        val rm = RingtoneManager(ctx).apply { setType(type) }
        val cursor = rm.cursor ?: return@runCatching null
        cursor.use { c ->
            for (i in 0 until c.count) {
                val uri = rm.getRingtoneUri(i) ?: continue
                if (!isOurSound(ctx, uri.toString())) return@use uri.toString()
            }
        }
        null
    }.getOrNull()

    /** 保存的旧铃声 URI 是否仍然可读（旧记录可能指向已被系统删掉的媒体行）。 */
    private fun soundUriExists(ctx: Context, value: String): Boolean = runCatching {
        val uri = Uri.parse(value)
        if (uri.scheme == "file") {
            File(uri.path ?: "").exists()
        } else {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        }
    }.getOrDefault(false)

    /** 还原单个类型；写回旧 URI（file:// 或 content:// 都试）。 */
    private fun putSetting(ctx: Context, type: Int, value: String) {
        runCatching {
            RingtoneManager.setActualDefaultRingtoneUri(ctx, type, Uri.parse(value))
        }
        // 有些 ROM（如 MIUI/HyperOS）的 RingtoneManager 对旧记录的系统铃声 URI 会静默忽略而不抛异常，
        // 导致 onFailure 兜底永远不执行。这里再直接写一次 Settings.System，以实际读回为准。
        if (Settings.System.canWrite(ctx)) {
            val key = when (type) {
                RingtoneManager.TYPE_NOTIFICATION -> Settings.System.NOTIFICATION_SOUND
                RingtoneManager.TYPE_ALARM -> Settings.System.ALARM_ALERT
                else -> Settings.System.RINGTONE
            }
            runCatching { Settings.System.putString(ctx.contentResolver, key, value) }
        }
    }

    private fun setDefault(ctx: Context, type: Int, uri: Uri) {
        putSetting(ctx, type, uri.toString())
    }

    /** 删掉我们放在 Android/media/<包名>/ 的片段文件（以及 FileProvider 试过的私有目录残留）。 */
    private fun deleteUniformClipFiles(ctx: Context) {
        runCatching {
            ctx.getExternalMediaDirs()?.forEach { dir ->
                SCENE_CLIPS.keys.forEach { File(dir, clipName(it)).delete() }
            }
        }
        runCatching { File(ctx.applicationContext.filesDir, "uniform_sounds").deleteRecursively() }
    }

    /**
     * 从旧版升级且制服还穿着时，把还挂在系统里的旧公共 Ringtones 片段迁移成
     * Android/media/<包名>/ 的媒体行。只在检测到当前铃声仍是旧片段、且本地没有迁移标记时才重写。
     */
    fun migrateLegacySoundIfNeeded(ctx: Context) {
        if (sp(ctx).getBoolean("sound/mediaPrivate", false)) return
        val resolver = ctx.contentResolver
        val cur = listOf(
            Settings.System.getString(resolver, Settings.System.NOTIFICATION_SOUND),
            Settings.System.getString(resolver, Settings.System.RINGTONE),
            Settings.System.getString(resolver, Settings.System.ALARM_ALERT),
        )
        val legacy = cur.any { isOurSound(ctx, it) }
        if (legacy) setSound(ctx)
    }
}
