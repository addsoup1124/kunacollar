package com.local.bambi.i18n

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * 界面语言。
 *
 * 2026-12-13 起**语言与资源包解耦**：一个安装包同时带中文与英文文案，
 * 语言是设置里的一项，用户随时可切；导入中文包或英文包只决定课程与音频，不决定界面语言。
 *
 * 实现方式仍然是最原始的：在 attachBaseContext 里把 base context 用 createConfigurationContext
 * 包一层，整棵 View/Compose 树读到的就是目标语言的资源。
 * 切换语言后需要重建 Activity（见 SettingsScreen 的语言页），并调用 [L.invalidate]。
 */
object LocalePrefs {

    enum class Lang { ZH, EN, JA, DE, PT }

    private const val PREF = "bambi_lang"
    private const val KEY = "lang"

    /** 进程内缓存，避免每次都读 SharedPreferences；切语言时由 [setLang] 更新。 */
    @Volatile
    private var cached: Lang? = null

    /** 当前语言。没存过时：英文包默认 English，其余默认中文。 */
    fun lang(ctx: Context): Lang {
        cached?.let { return it }
        // 进程刚起、还没走 wrap() 时也以系统 per-app 语言为准（与 wrap() 的采纳逻辑一致）。
        systemLang(ctx)?.let { cached = it; return it }
        val resolved = runCatching {
            when (ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null)) {
                "en" -> Lang.EN
                "zh" -> Lang.ZH
                "ja" -> Lang.JA
                "de" -> Lang.DE
                // 葡语统一按巴西葡萄牙语处理，兼容带地区码的旧值
                "pt", "pt-BR" -> Lang.PT
                // 没设置过：沿用构建期的默认语言（英文包默认英文，中文包默认中文）
                else -> if (com.local.bambi.BuildConfig.BAMBI_EN_BUILD) Lang.EN else Lang.ZH
            }
        }.getOrDefault(Lang.ZH)
        cached = resolved
        return resolved
    }

    fun isEnglish(ctx: Context): Boolean = lang(ctx) == Lang.EN

    /** 只有中文界面才显示论坛 / 地图 / 任务（这三个模块只有中文语料）。 */
    fun isChinese(ctx: Context): Boolean = lang(ctx) == Lang.ZH

    /** 旧名保留，语义已改为「当前语言是不是英文」。 */
    fun isEnglishBuild(base: Context): Boolean = isEnglish(base)

    fun setLang(ctx: Context, l: Lang) {
        cached = l
        runCatching {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY, prefCode(l))
                .apply()
        }
        L.invalidate()
        // 进程默认 Locale 立刻同步，否则新界面里的 CJK 字形还按旧语言选字体
        syncProcessLocale(ctx)
        // Android 13+：把语言写进系统的 per-app 语言设置，桌面图标名（activity-alias 的 label）
        // 才会跟着变；应用内的文案本来就走 wrap()，两层指向同一个语言。
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                val tags = when (l) {
                    Lang.ZH -> "zh-CN"
                    Lang.EN -> "en"
                    Lang.JA -> "ja"
                    Lang.DE -> "de"
                    Lang.PT -> "pt-BR"
                }
                val lm = ctx.getSystemService(android.app.LocaleManager::class.java)
                lm.applicationLocales = android.os.LocaleList.forLanguageTags(tags)
            }
        }
    }

    fun localeFor(base: Context): Locale = localeForLang(lang(base))

    /**
     * 进程默认 Locale 也要跟着应用语言走。
     *
     * 为什么需要：系统给 CJK 选字体时看的是「文本的 Locale」，Compose 默认取进程默认 Locale；
     * 我们的 wrap() 只改了 Context 的资源，没改进程默认 —— 结果日文界面里的汉字
     * 会按设备语言（中文）选中简体字形，看起来像中文。
     */
    fun syncProcessLocale(ctx: Context) {
        val l = localeFor(ctx)
        runCatching {
            Locale.setDefault(l)
            android.util.Log.i("bambi", "process locale -> " + l)
            if (android.os.Build.VERSION.SDK_INT >= 24) {
                android.os.LocaleList.setDefault(android.os.LocaleList(l))
            }
        }
    }
    /** 把 context 包成目标语言的。 */
    fun wrap(base: Context): Context {
        // Application.attachBaseContext 里也走这条路，那时 base 刚到、异常没处报，
        // 任何问题都退化成"跟随系统"，别因为读资源失败把进程带走。
        val l = runCatching {
            // Android 13+ 用户可能在系统「应用语言」里切语言：那边是权威来源，采纳并同步回偏好。
            // 系统未设置 per-app 语言（applicationLocales 为空）时仍用应用内偏好。
            val sys = systemLang(base)
            if (sys != null) {
                cached = sys
                base.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putString(KEY, prefCode(sys)).apply()
                localeForLang(sys)
            } else {
                localeFor(base)
            }
        }.getOrNull() ?: return base
        return runCatching {
            val cfg = Configuration(base.resources.configuration)
            cfg.setLocale(l)
            cfg.setLayoutDirection(l)
            base.createConfigurationContext(cfg)
        }.getOrDefault(base)
    }

    /** 给 Service / Receiver / 小组件这类拿不到 Activity context 的地方。 */
    fun localized(ctx: Context): Context = wrap(ctx)

    private fun prefCode(l: Lang): String = when (l) {
        Lang.EN -> "en"
        Lang.JA -> "ja"
        Lang.DE -> "de"
        Lang.PT -> "pt"
        Lang.ZH -> "zh"
    }

    private fun localeForLang(l: Lang): Locale = when (l) {
        Lang.EN -> Locale.ENGLISH
        Lang.JA -> Locale.JAPANESE
        Lang.DE -> Locale.GERMAN
        Lang.PT -> Locale.forLanguageTag("pt-BR")
        Lang.ZH -> Locale.SIMPLIFIED_CHINESE
    }

    /** 读 Android 13+ 系统 per-app 语言；未设置或不是我们支持的语言返回 null。 */
    private fun systemLang(base: Context): Lang? {
        if (android.os.Build.VERSION.SDK_INT < 33) return null
        return runCatching {
            val locales = base.getSystemService(android.app.LocaleManager::class.java)
                ?.applicationLocales
            if (locales == null || locales.isEmpty) return@runCatching null
            when (locales[0]?.language?.lowercase(Locale.US)) {
                "zh" -> Lang.ZH
                "en" -> Lang.EN
                "ja" -> Lang.JA
                "de" -> Lang.DE
                "pt" -> Lang.PT
                else -> null
            }
        }.getOrNull()
    }
}
