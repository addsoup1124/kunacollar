package com.local.bambi.notify

import com.local.bambi.R

/**
 * 提醒的时机。
 *
 * 通知文案现在只有一种（和原来一样：「该听催眠了 / 计划 · DAY N，点开就开始」）。
 * 之前还做了一版「命令」口气（只显示 DAY N、正文留空），实际效果是信息量太低，
 * 看了几个版本之后决定不做 —— 少一个没用的选项。
 *
 * 这里只留时机：
 *
 * * **准时**：到设定时间就推，可预期。
 * * **随机**：设定时间之后 0–90 分钟窗口内随机 ——
 *   固定时间可以提前准备，没防备的时候被推一下，才是"被逮到"。
 */
object NotifyPrefs {

    /** 通知时机 */
    enum class Timing(private val labelRes: Int, private val descRes: Int) {
        EXACT(R.string.np_ontime, R.string.np_ontime_desc),
        JITTER(R.string.np_random, R.string.np_random_desc);

        /** 同上：按当前语言取值，不在构造期缓存 */
        val label: String get() = com.local.bambi.i18n.L.s(labelRes)
        val desc: String get() = com.local.bambi.i18n.L.s(descRes)
    }
}
