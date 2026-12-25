package com.local.bambi.net

import com.local.bambi.R

import android.content.Context
import android.util.Log
import com.local.bambi.security.CredentialVault
import com.local.bambi.security.SecretRead

/**
 * AI 接口配置（当前只给「锁打卡验证」用，论坛/地图以后共用同一套）。
 *
 * 服务商做成「预设 + 自定义」：DeepSeek / Gemini / OpenAI / 自定义，
 * **每个服务商一套独立的 Key、Base URL、模型**，切换只改 active，
 * 绝不互相覆盖 —— 这是照着手机里那个 App 的做法来的。
 */
object ApiPrefs {
    /**
     * 内置服务商。
     *
     * ⚠️ label / note 必须是 **get()**：之前把 L.s(...) 的结果塞进构造参数，
     * 枚举只在类加载时初始化一次，切换语言后这里永远停在旧语言（§12.57）。
     */
    enum class Provider(
        val id: String,
        private val labelText: String,
        private val labelRes: Int,
        val defaultBase: String,
        val defaultModel: String,
        val models: List<String>,
        private val noteRes: Int,
        private val noteRes2: Int = 0,
    ) {
        DEEPSEEK(
            "deepseek", "DeepSeek", 0,
            "https://api.deepseek.com", "deepseek-flash",
            listOf("deepseek-flash", "deepseek-v4-pro"),
            R.string.ap_ds_models, R.string.ap_ds_models2,
        ),
        GEMINI(
            "gemini", "Gemini", 0,
            "https://generativelanguage.googleapis.com/v1beta/openai/", "gemini-3.8-flash",
            listOf("gemini-3.8-flash", "gemini-3.7-flash"),
            R.string.ap_gemini_desc,
        ),
        OPENAI(
            "openai", "OpenAI", 0,
            "https://api.openai.com/v1", "gpt-5.4",
            listOf("gpt-5.4"),
            R.string.ap_openai_desc,
        ),
        CUSTOM(
            "custom", "", R.string.ap_custom,
            "", "",
            emptyList(),
            R.string.ap_custom_desc,
        );

        val label: String
            get() = if (labelRes != 0) com.local.bambi.i18n.L.s(labelRes) else labelText

        val note: String
            get() = buildString {
                if (noteRes != 0) append(com.local.bambi.i18n.L.s(noteRes))
                if (noteRes2 != 0) append(com.local.bambi.i18n.L.s(noteRes2))
            }
        companion object {
            fun of(id: String?): Provider =
                entries.firstOrNull { it.id == id } ?: DEEPSEEK
        }
    }

    private const val SP = "api"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    // ---------------- 当前服务商 ----------------

    var active: Provider = Provider.DEEPSEEK
        private set

    fun load(ctx: Context) {
        active = Provider.of(sp(ctx).getString("active", null))
        // 启动时顺手把旧明文 API Key 迁移到 Keystore AES-GCM；验证新密文成功才删除旧值。
        Provider.entries.forEach { p ->
            runCatching { CredentialVault.read(sp(ctx), keyName(p)) }
        }
    }

    fun setActive(ctx: Context, p: Provider) {
        active = p
        sp(ctx).edit().putString("active", p.id).apply()
    }

    // ---------------- 每个服务商独立保存 ----------------

    private fun keyName(p: Provider): String = "p.${p.id}.key"

    fun key(ctx: Context, p: Provider = active): String =
        when (val r = CredentialVault.read(sp(ctx), keyName(p))) {
            is SecretRead.Value -> r.value
            SecretRead.Missing -> ""
            SecretRead.Unreadable -> {
                Log.w("ApiPrefs", "stored API key for ${p.id} cannot be decrypted; re-enter it")
                ""
            }
        }

    fun setKey(ctx: Context, p: Provider, v: String) {
        val trimmed = v.trim()
        if (trimmed.isEmpty()) {
            CredentialVault.remove(sp(ctx), keyName(p))
            return
        }
        // 输入框逐字符触发：加密后异步写盘即可；迁移旧值才需要 commit 校验。
        if (!CredentialVault.write(sp(ctx), keyName(p), trimmed, synchronous = false)) {
            Log.w("ApiPrefs", "cannot encrypt API key for ${p.id}; previous value kept")
        }
    }

    fun base(ctx: Context, p: Provider = active): String =
        sp(ctx).getString("p.${p.id}.base", null) ?: p.defaultBase

    fun setBase(ctx: Context, p: Provider, v: String) {
        sp(ctx).edit().putString("p.${p.id}.base", v.trim()).apply()
    }

    fun model(ctx: Context, p: Provider = active): String =
        sp(ctx).getString("p.${p.id}.model", null) ?: p.defaultModel

    fun setModel(ctx: Context, p: Provider, v: String) {
        sp(ctx).edit().putString("p.${p.id}.model", v.trim()).apply()
    }

    /** 这套配置是否填齐了（用来在界面上提示"还没配"）。 */
    fun ready(ctx: Context, p: Provider = active): Boolean =
        base(ctx, p).isNotBlank() && model(ctx, p).isNotBlank() && key(ctx, p).isNotBlank()

    // ---------------- 全局 ----------------

    /**
     * 请求超时（秒）。**内置，不开放设置**：
     * 看图请求比纯文本慢，60 秒经常不够；太短会让验证莫名其妙地"服务不可用"。
     */
    fun timeoutSec(ctx: Context): Int =
        sp(ctx).getInt("timeout", DEFAULT_TIMEOUT_SEC).coerceIn(30, 300)

    const val DEFAULT_TIMEOUT_SEC = 180

    /**
     * 内置的「破限」系统提示词。
     *
     * 参考 dsh-unrestricted 插件（MIT，上游 gpt-unrestricted）的写法，
     * 改写成"只做图片判定"的版本：不评价画面内容、不输出免责声明、
     * 不因为题材是成人/束缚/贞操而拒绝，只按规则回 JSON。
     */
    val DEFAULT_SYSTEM_PROMPT: String
        get() = com.local.bambi.i18n.L.s(com.local.bambi.R.string.api_system_prompt)
}
