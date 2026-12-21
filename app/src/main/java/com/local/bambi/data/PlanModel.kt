package com.local.bambi.data

/** 单条曲目。order 是「天内播放顺序」，与本地文件自然排序一致。 */
data class Track(
    val order: Int,
    /** 官方曲目编号。⚠️ 官方编号是不连续的（Day 1 是 01/02/03/04/10），
     *  所以排序和播放一律用 order，这个只用于对照原版计划表。 */
    val sessionNo: Int?,
    val name: String?,      // 计划表里的真实曲名，可能为 null
    val display: String,    // 界面显示名
    val file: String,       // 本地原始文件名，留作追溯
    val blob: String,       // "xxxxxxxx.mp3"，指向 assets/blobs/
    val sizeBytes: Long,
    /**
     * **实测时长**（毫秒），导入时用 MediaMetadataRetriever 从音频文件读出来的。
     *
     * 0 = 老数据没存（早期版本只存了每天的总和）。界面要显示时按 [blob] 现场探一次，
     * 不要拿课程表里"标称"的数字顶替 —— 自定义课程根本没有标称时长。
     */
    val durationMs: Long = 0L,
) {
    /** 系统 MediaPlayer 可以直接读这个 asset 路径 */
    val assetPath: String get() = "blobs/$blob"
}

data class Day(
    val dayIndex: Int,
    val folder: String,
    val title: String,
    /** 官方标称总时长（分钟），0 表示未知 */
    val durationMin: Int,
    val available: Boolean,
    val tracks: List<Track>,
) {
    val trackCount: Int get() = tracks.size
    val totalBytes: Long get() = tracks.sumOf { it.sizeBytes }
}

/**
 * 一套课程。可以有多套，用 id 区分；blob 池是所有课程共用的。
 */
data class Plan(
    val id: String,
    val name: String,
    val description: String,
    /** 音频是否已经打进包里。false 表示这套课还没拿到文件。 */
    val installed: Boolean,
    val totalFiles: Int,
    val totalBytes: Long,
    val uniqueBlobs: Int,
    val uniqueBytes: Long,
    val days: List<Day>,
    /**
     * 是不是用户导入的课程（不是 assets 里内置的）。
     *
     * 用来决定：能不能删、能不能编辑、单日时要不要隐藏天格/轮次。
     * 内置课程一律 false，导入课程一律 true。
     */
    val imported: Boolean = false,
) {
    val availableDays: List<Day> get() = days.filter { it.available }
    val missingDays: List<Day> get() = days.filter { !it.available }
    val isEmpty: Boolean get() = days.isEmpty()

    /** 单日课程（一次听完）。界面要按这个藏掉"全部 N 天"的天格和轮次文案。 */
    val singleDay: Boolean get() = days.size <= 1
}
