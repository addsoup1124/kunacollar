package com.local.bambi.i18n

import android.content.Context
import com.local.bambi.BambiApp

/**
 * 全局取文案。
 *
 * 数据层（通知、下载、蓝牙、锁验证、小组件）拿不到 Activity context，
 * 有些地方连 Context 形参都没有 —— 但它们都跑在进程里，`BambiApp.instance`
 * 一定已经建好。
 *
 * ⚠️ 不直接用 `BambiApp.instance.getString`：Application 的 base context 是在
 * 进程启动时按当时语言包好的，运行期切换语言后它还停在旧语言。这里自己缓存一份
 * 按当前语言包过的 context，切语言时由 [invalidate] 清掉。
 *
 * ⚠️ 只在 Application.onCreate 之后调用（推送/通知/播放这些都满足）。
 */
object L {

    @Volatile
    private var localized: Context? = null

    private fun ctx(): Context =
        localized ?: LocalePrefs.wrap(BambiApp.instance).also { localized = it }

    /** 切换语言后调用，下次取文案会重新包一份。 */
    fun invalidate() {
        localized = null
    }

    fun s(id: Int): String = ctx().getString(id)

    fun s(id: Int, vararg args: Any): String = ctx().getString(id, *args)

    fun arr(id: Int): Array<String> = ctx().resources.getStringArray(id)
}
