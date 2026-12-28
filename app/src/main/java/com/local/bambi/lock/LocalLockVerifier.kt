package com.local.bambi.lock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * 锁打卡的本机离线判定。
 *
 * 输入是已经压到长边 ≤1024、方向已校正的 JPEG（见 [LockVerify.loadJpeg]）。
 * 预处理与训练脚本一致：居中裁成正方形 → 缩放到模型输入尺寸 → RGB uint8。
 * 模型输入 uint8[1,S,S,3]，输出 float32[1,1]（"正确佩戴"的概率）。
 * 推理时对原图和水平翻转图各跑一次取平均（翻转 TTA），与离线 OOF 评估一致。
 *
 * 只负责"图里有没有正确佩戴锁"；照片是不是今天的由程序时间校验管。
 * 照片不离开手机；诊断导出只写概率和亮度/清晰度统计（见 [LockModelDiag]）。
 */
object LocalLockVerifier {

    /** 画面质量统计：只用于诊断导出，帮助离线分析误判，不含任何像素。 */
    data class Quality(val brightness: Int, val sharpness: Int)

    data class LocalResult(val probability: Float, val quality: Quality)

    private data class Inputs(val rgb: ByteBuffer, val rgbFlipped: ByteBuffer, val quality: Quality)

    @Volatile
    private var interpreter: Interpreter? = null

    /** 模型是否随包提供且可读。 */
    fun isReady(ctx: Context): Boolean = runCatching {
        ctx.applicationContext.assets.open(LocalLockPolicy.MODEL_ASSET).use { true }
    }.getOrDefault(false)

    /**
     * 返回"正确佩戴"的概率 0..1 与画面质量。模型/图片异常会抛异常，由调用方当作判定失败而非"没戴"。
     * 调用方在 IO 线程调用；Interpreter 复用且整体加锁。
     */
    @Synchronized
    fun predict(ctx: Context, jpeg: ByteArray): LocalResult {
        val app = ctx.applicationContext
        val it = interpreter ?: newInterpreter(app).also { interpreter = it }
        val inputs = preprocess(jpeg)
        val inputTensor = it.getInputTensor(0)
        val outputTensor = it.getOutputTensor(0)
        val outCount = outputTensor.numElements()
        val out = Array(1) { FloatArray(outCount) }

        fun runOnce(buffer: ByteBuffer) {
            if (inputTensor.dataType() == DataType.FLOAT32) {
                val floats = FloatArray(LocalLockPolicy.INPUT_SIZE * LocalLockPolicy.INPUT_SIZE * 3)
                buffer.rewind()
                for (i in floats.indices) floats[i] = (buffer.get().toInt() and 0xFF).toFloat()
                it.run(floatBuffer(floats), out)
            } else {
                buffer.rewind()
                it.run(buffer, out)
            }
        }

        runOnce(inputs.rgb)
        val p1 = out[0][0].coerceIn(0f, 1f)
        runOnce(inputs.rgbFlipped)
        val p2 = out[0][0].coerceIn(0f, 1f)
        return LocalResult(((p1 + p2) / 2f).coerceIn(0f, 1f), inputs.quality)
    }

    private fun newInterpreter(ctx: Context): Interpreter {
        val bytes = ctx.assets.open(LocalLockPolicy.MODEL_ASSET).use { it.readBytes() }
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buffer.put(bytes)
        buffer.rewind()
        return Interpreter(buffer, Interpreter.Options().apply { setNumThreads(2) })
    }

    private fun floatBuffer(values: FloatArray): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder())
        buffer.asFloatBuffer().put(values)
        buffer.rewind()
        return buffer
    }

    /** 居中裁正方形并缩放到模型输入尺寸，产出原图/水平翻转两份 RGB uint8 字节 + 画面质量统计。 */
    private fun preprocess(jpeg: ByteArray): Inputs {
        val src = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            ?: throw IllegalArgumentException("无法解码锁打卡照片")
        val size = LocalLockPolicy.INPUT_SIZE
        var crop: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            val side = minOf(src.width, src.height)
            val left = (src.width - side) / 2
            val top = (src.height - side) / 2
            crop = Bitmap.createBitmap(src, left, top, side, side)
            scaled = Bitmap.createScaledBitmap(crop, size, size, true)
            val pixels = IntArray(size * size)
            scaled.getPixels(pixels, 0, size, 0, 0, size, size)
            val buffer = ByteBuffer.allocateDirect(size * size * 3).order(ByteOrder.nativeOrder())
            val flip = ByteBuffer.allocateDirect(size * size * 3).order(ByteOrder.nativeOrder())
            val lum = IntArray(size * size)
            var lumSum = 0L
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val y = (r * 299 + g * 587 + b * 114) / 1000
                lum[i] = y
                lumSum += y
                buffer.put(r.toByte())
                buffer.put(g.toByte())
                buffer.put(b.toByte())
            }
            for (y in 0 until size) {
                val row = y * size
                for (x in size - 1 downTo 0) {
                    val p = pixels[row + x]
                    flip.put(((p shr 16) and 0xFF).toByte())
                    flip.put(((p shr 8) and 0xFF).toByte())
                    flip.put((p and 0xFF).toByte())
                }
            }
            buffer.rewind()
            flip.rewind()

            // 清晰度：拉普拉斯响应的方差（越小越糊）。只做统计，不参与判定。
            var lapSum = 0L
            var lapSq = 0L
            var lapN = 0L
            for (y in 1 until size - 1) {
                val row = y * size
                for (x in 1 until size - 1) {
                    val i = row + x
                    val lap = 4 * lum[i] - lum[i - 1] - lum[i + 1] - lum[i - size] - lum[i + size]
                    lapSum += lap
                    lapSq += lap.toLong() * lap
                    lapN++
                }
            }
            val meanLap = lapSum.toDouble() / lapN
            val sharpness = (lapSq.toDouble() / lapN - meanLap * meanLap).coerceAtLeast(0.0).roundToInt()
            val brightness = (lumSum / pixels.size).toInt().coerceIn(0, 255)
            return Inputs(buffer, flip, Quality(brightness, sharpness))
        } finally {
            if (scaled != null && scaled !== crop && scaled !== src) scaled.recycle()
            if (crop != null && crop !== src) crop.recycle()
            src.recycle()
        }
    }
}
