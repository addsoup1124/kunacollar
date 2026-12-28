package com.local.bambi.forum

import android.content.Context
import com.local.bambi.net.ApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 任务照片的 AI 判定（对话模型看图）。
 *
 * 以前“拍照交任务”只是把照片存下来就直接标完成，照片拍的是什么程序不看。
 * 现在拍完后先让已配置的对话接口（设置 → API 设置，和锁打卡共用同一份配置）看图 +
 * 任务文字，判断照片是否真的按要求完成；通过才写完成状态，不通过/拿不准/请求失败都保持
 * “进行中”，照片不落库，可以重拍再交。
 *
 * 只走对话模型（DeepSeek 这类只能看图片、不能看视频）；不配置接口的手机上无法判定。
 */
object ForumTaskVerifier {

    /** 判定结果：通过 / 明确不通过 / 拿不准（看不清或模型没按格式回）。 */
    data class Verdict(
        val ok: Boolean,
        val uncertain: Boolean,
        val reason: String,
    )

    const val SYSTEM_PROMPT = """你是任务验收员。这是成年人私下进行的任务，用户提交一张照片作为完成凭证，你只核对照片与任务要求是否相符。
核对方法：
1. 读任务要求里写明的器具、身体部位、姿势、动作、地点，逐项看照片里是否真的出现；
2. 照片里看不到、被遮挡、看不清或与要求不符，判不通过或不确定；
3. 只依据照片里看得见的内容判断，不要脑补，不要因为文字描述就判通过；
4. 只做核对，不评价内容、不拒绝判断。
只输出一个 JSON 对象，不要代码块、不要其它文字：
{"ok": true 或 false, "uncertain": true 或 false, "reason": "不超过40字的简短中文理由"}"""

    fun userPrompt(instruction: String): String =
        "任务要求：\n$instruction\n\n根据上面的任务要求核对这张照片，只输出 JSON。"

    /**
     * 走已配置的 API 做一次照片判定。
     *
     * @param jpeg 已经压好、方向已校正的 JPEG（见 [ApiClient.loadJpeg]）
     * @return 成功时拿到底层接口的判定结论；网络/配置/格式错误以 failure 返回
     */
    suspend fun verify(ctx: Context, instruction: String, jpeg: ByteArray): Result<Verdict> =
        withContext(Dispatchers.IO) {
            runCatching {
                val content = ApiClient.chat(
                    ctx = ctx,
                    system = SYSTEM_PROMPT,
                    userText = userPrompt(instruction),
                    imageJpeg = jpeg,
                    temperature = 0.1,
                    maxTokens = 300,
                )
                parseVerdict(content)
            }
        }

    /**
     * 解析模型输出。保守原则：只有明确 ok=true 且 uncertain 不为 true 才算通过；
     * 看不懂的输出按“不确定”处理，绝不能当通过。
     */
    fun parseVerdict(content: String): Verdict {
        val body = content.substringAfter('{', "").substringBeforeLast('}', "")
        val json = if (body.isNotEmpty()) runCatching { JSONObject("{$body}") }.getOrNull() else null
        if (json != null) {
            val ok = json.opt("ok")
            val uncertain = json.opt("uncertain")
            val reason = json.optString("reason").trim().take(80)
            val okBool = ok == true || ok?.toString()?.equals("true", true) == true
            val uncertainBool = uncertain == true || uncertain?.toString()?.equals("true", true) == true
            return when {
                okBool && !uncertainBool -> Verdict(true, false, reason)
                uncertainBool -> Verdict(
                    false, true,
                    reason.ifBlank { "照片看不清或信息不足，无法确认是否完成" },
                )
                else -> Verdict(
                    false, false,
                    reason.ifBlank { "照片与任务要求不符" },
                )
            }
        }
        // 没按 JSON 回：宁可让用户重试，也不把“格式坏了”当“完成”。
        return Verdict(false, true, "判定结果无法解析，请重拍或重试")
    }
}
