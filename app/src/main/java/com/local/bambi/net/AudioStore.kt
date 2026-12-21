package com.local.bambi.net

import android.content.Context
import java.io.File

/**
 * 音频存放位置。
 *
 * 音频只来自两处：
 *   1. `filesDir/blobs/xxx.mp3` —— 用户导入资源包后复制进来的（现在的唯一来源）
 *   2. `assets/blobs/xxx.mp3`  —— 早期完整包内置的音频（现在没有完整包了，仅作兼容判断）
 *
 * 所以播放代码只看这两种位置，与"包是怎么来的"无关。
 */
object AudioStore {

    private var app: Context? = null

    val blobDir: File get() = File(app!!.filesDir, "blobs")

    fun init(ctx: Context) {
        app = ctx.applicationContext
        blobDir.mkdirs()
    }

    /** 包里有没有内置音频（现在恒为 false，保留是因为 hasBundled 判定路径仍在使用） */
    val hasBundled: Boolean by lazy {
        runCatching { !app!!.assets.list("blobs").isNullOrEmpty() }.getOrDefault(false)
    }

    fun fileOf(blob: String): File = File(blobDir, blob)

    /** 这个 blob 现在能不能用（内置或已导入） */
    fun ready(blob: String): Boolean {
        if (File(blobDir, blob).let { it.isFile && it.length() > 0 }) return true
        return hasBundled
    }

    /**
     * 这套课程里有多少条曲目找不到音频文件。
     *
     * 光看"导入器说成功了"是不够的：课程表里 Track.blob 与磁盘上的文件必须一一对应。
     * 这里从课程表出发去数，任何对不上的都会在这里暴露，而不是等用户点播放才发现打不开。
     */
    fun missingTracks(plan: com.local.bambi.data.Plan): Int {
        if (hasBundled) return 0
        return plan.days.sumOf { d -> d.tracks.count { !File(blobDir, it.blob).isFile } }
    }

    fun missingTracks(plans: List<com.local.bambi.data.Plan>): Int =
        plans.sumOf { missingTracks(it) }
}
