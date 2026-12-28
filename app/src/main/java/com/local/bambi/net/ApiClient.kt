package com.local.bambi.net

import com.local.bambi.R

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * OpenAI 兼容接口的极简客户端。
 *
 * 项目是离线构建的（没有 OkHttp），所以直接用系统 [HttpURLConnection] + org.json。
 * 只做两件事：纯文字连通性测试、以及"文字 + 一张图"的判定请求。
 */
object ApiClient {

    class ApiError(message: String) : Exception(message)

    /** 连通性测试：发一条最小的真实请求，返回模型原话。 */
    suspend fun test(ctx: Context): String = withContext(Dispatchers.IO) {
        chat(
            ctx = ctx,
            system = com.local.bambi.i18n.L.s(R.string.ac_test_prompt),
            userText = "ping",
            imageJpeg = null,
        )
    }

    /**
     * 发一次 chat/completions。
     *
     * @param imageJpeg 有图时以 `data:image/jpeg;base64,...` 放进 image_url
     * @return 模型输出正文
     * @throws ApiError 配置缺失 / 网络失败 / 服务端报错
     */
    suspend fun chat(
        ctx: Context,
        system: String,
        userText: String,
        imageJpeg: ByteArray?,
        temperature: Double = 0.2,
        maxTokens: Int = 512,
    ): String = withContext(Dispatchers.IO) {
        val provider = ApiPrefs.active
        val base = ApiPrefs.base(ctx, provider)
        val key = ApiPrefs.key(ctx, provider)
        val model = ApiPrefs.model(ctx, provider)
        if (base.isBlank()) throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_no_base))
        if (model.isBlank()) throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_no_model))
        if (key.isBlank()) throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_no_key))

        val url = endpointUrl(base)
        val messages = JSONArray()

        if (system.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", system))
        }

        val userContent: Any = if (imageJpeg != null) {
            val b64 = Base64.encodeToString(imageJpeg, Base64.NO_WRAP)
            JSONArray()
                .put(JSONObject().put("type", "text").put("text", userText))
                .put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                )
        } else {
            userText
        }
        messages.put(JSONObject().put("role", "user").put("content", userContent))

        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", temperature)
            .put("max_tokens", maxTokens)

        val timeoutMs = ApiPrefs.timeoutSec(ctx) * 1000
        executeChat(url, key, body.toString(), timeoutMs)
    }

    /**
     * 真正发出 POST 并读取响应（internal 供 JVM 单测注入假连接，覆盖成功/错误/超大响应路径）。
     *
     * 成功流和错误流都最多读 [SecurityGuards.MAX_API_RESPONSE_BYTES]；关闭自动重定向并拒绝 3xx，
     * 不把 Authorization/图片转发到跳转目标；endpointUrl 负责 HTTPS/userInfo/query/fragment 校验。
     */
    internal fun executeChat(
        url: String,
        key: String,
        body: String,
        timeoutMs: Int,
        openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
        tooLargeMessage: (Int) -> String = { code ->
            com.local.bambi.i18n.L.s(
                R.string.ac_response_too_large,
                code,
                "4 MiB",
            )
        },
        redirectMessage: (Int) -> String = { code ->
            com.local.bambi.i18n.L.s(R.string.ac_redirect_blocked, code)
        },
    ): String {
        val conn = openConnection(URL(url)).apply {
            requestMethod = "POST"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            // 禁止自动跟随重定向，避免把 Bearer Key 与照片转发到第三方地址。
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Authorization", "Bearer $key")
        }

        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            // 3xx 一律拒绝；不读取/转发 Location。
            if (code in 300..399) throw ApiError(redirectMessage(code))
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { input ->
                SecurityGuards.readUtf8Limited(input, SecurityGuards.MAX_API_RESPONSE_BYTES)
                    ?: throw ApiError(tooLargeMessage(code))
            }.orEmpty()

            if (code !in 200..299) {
                throw ApiError("HTTP $code：${serverMessage(text)}")
            }
            return parseContent(text)
        } catch (e: ApiError) {
            throw e
        } catch (e: Exception) {
            throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_conn_fail, e.message ?: e.javaClass.simpleName))
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun endpointUrl(base: String): String {
        val b = base.trim().trimEnd('/')
        if (b.isEmpty()) throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_no_base2))
        return SecurityGuards.validateHttpsChatEndpoint(b)
            ?: throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_bad_endpoint))
    }

    /** 服务端报错时尽量把 error.message 掏出来，别只给 HTTP 码。 */
    private fun serverMessage(raw: String): String {
        if (raw.isBlank()) return com.local.bambi.i18n.L.s(R.string.ac_empty)
        // 绝不回显原始响应体：服务端/网关可能回显请求头（Authorization、Cookie 等）。
        val o = runCatching { JSONObject(raw) }.getOrNull()
            ?: return com.local.bambi.i18n.L.s(R.string.ac_unexpected_response)
        return o.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }?.take(300)
            ?: o.optString("message").takeIf { it.isNotBlank() }?.take(300)
            ?: com.local.bambi.i18n.L.s(R.string.ac_unexpected_response)
    }

    /** choices[0].message.content；有的服务商会把 content 拆成数组。 */
    private fun parseContent(raw: String): String {
        val o = runCatching { JSONObject(raw) }.getOrNull()
            ?: throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_not_json))
        o.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }?.take(300)?.let {
            throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_server_error, it.toString()))
        }
        val choices = o.optJSONArray("choices")
            ?: throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_no_choices))
        if (choices.length() == 0) throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_choices_empty))
        val msg = choices.getJSONObject(0).optJSONObject("message")
            ?: throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_no_message))
        val content = msg.opt("content")
        return when (content) {
            is String -> content
            is JSONArray -> buildString {
                for (i in 0 until content.length()) {
                    val part = content.optJSONObject(i) ?: continue
                    append(part.optString("text"))
                }
            }
            else -> ""
        }.ifBlank { throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_no_content)) }
    }

    /**
     * 把用户选的图片压成适合上传的 JPEG。
     *
     * 判定只需要看清"有没有戴、戴没戴牢"，不需要原图分辨率；
     * 长边压到 1024、质量 85 通常几十 KB，也省钱。
     */
    fun loadJpeg(ctx: Context, uri: Uri, maxSide: Int = 1024): ByteArray {
        val resolver = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_bad_image))
        }

        var sample = 1
        while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) {
            sample *= 2
        }

        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: throw ApiError(com.local.bambi.i18n.L.s(R.string.ac_bad_image))

        // 相机拍的照片常常是"像素没转、方向写在 EXIF 里"。判图模型（和 API）看到的必须和用户
        // 眼里的一样正，否则竖拍会横着送进去。这里统一把 EXIF 方向烧进像素后再压成 JPEG。
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(90f)
                matrix.postScale(1f, -1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> Unit
        }
        val upright = if (matrix.isIdentity) bitmap else {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
                if (it !== bitmap) bitmap.recycle()
            }
        }

        val bytes = ByteArrayOutputStream()
        upright.compress(Bitmap.CompressFormat.JPEG, 85, bytes)
        upright.recycle()
        return bytes.toByteArray()
    }
}
