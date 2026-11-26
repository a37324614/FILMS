package com.example.films

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.camera.core.ImageProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

data class ProcessedPhotoResult(
    val savedUri: Uri?,
    val thumbBitmap: Bitmap
)

object RetroCamPhotoProcessor {

    private const val MAX_OUTPUT_EDGE = 2400

    /**
     * 完整 GPU 冲洗管线：
     * 解码旋转/镜像 -> 画幅裁切 -> EGL 5-Pass 光学冲洗 (LUT/抬黑/红晕/黑柔/色散/漏光/暗角/亮度颗粒)
     * -> 叠加日期水印 & 拍立得白边 -> 写入系统相册 Pictures/RetroCam
     */
    suspend fun developAndSave(
        context: Context,
        imageProxy: ImageProxy,
        film: FilmSpec,
        strength: Float = 1f, // ← 新增
        ratioMode: AspectRatioMode,
        isFrontCamera: Boolean,
        showDate: Boolean,
        timestamp: Long
    ): ProcessedPhotoResult = withContext(Dispatchers.Default) {
        val rotationDegrees = imageProxy.imageInfo.rotationDegrees
        val jpegBytes = try {
            val buffer = imageProxy.planes[0].buffer
            ByteArray(buffer.remaining()).also { buffer.get(it) }
        } finally {
            imageProxy.close()
        }

        // 1. 按合适采样率解码，避免超高像素原图 OOM
        val rawBitmap = decodeSampledBitmap(jpegBytes, MAX_OUTPUT_EDGE)
            ?: error("无法解码相机 JPEG 数据")

        // 2. 纠正旋转方向 + 前置镜像
        val oriented = orientBitmap(rawBitmap, rotationDegrees, isFrontCamera)
        if (oriented !== rawBitmap) rawBitmap.recycle()

        // 3. 按当前画幅比例 (3:4 / 1:1 / 9:16 / 4:3) 居中裁切
        val cropped = cropToRatio(oriented, ratioMode.ratio)
        if (cropped !== oriented) oriented.recycle()

        // 4. 离屏 GPU 5-Pass 光学冲洗（与实时取景 100% 同一套着色器）
        val developed = OffscreenFilmRenderer.render(context, cropped, film, strength)

        // 5. 叠加清晰矢量日期水印与拍立得相纸白边
        val finalBitmap = compositeFrameAndDate(developed, film, showDate, timestamp)
        if (finalBitmap !== developed) developed.recycle()

        // 6. 写入系统相册 Pictures/RetroCam
        val savedUri = saveToMediaStore(context, finalBitmap, film, timestamp)

        // 7. 生成轻量缩略图供左下角显示
        val thumb = createThumbnail(finalBitmap, 220)
        finalBitmap.recycle()

        ProcessedPhotoResult(savedUri = savedUri, thumbBitmap = thumb)
    }

    /** 供显影查看器按需解码清晰预览图 */
    suspend fun loadPreviewBitmap(context: Context, uri: Uri, maxEdge: Int = 1600): Bitmap? =
        withContext(Dispatchers.IO) {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxEdge)
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            } catch (e: Exception) {
                Log.e("RetroCam", "读取相册预览图失败", e)
                null
            }
        }

    private fun decodeSampledBitmap(bytes: ByteArray, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxEdge)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun calculateInSampleSize(w: Int, h: Int, maxEdge: Int): Int {
        var sample = 1
        val longEdge = maxOf(w, h)
        while (longEdge / sample > maxEdge * 1.4f) {
            sample *= 2
        }
        return sample
    }

    private fun orientBitmap(src: Bitmap, rotationDegrees: Int, mirrorX: Boolean): Bitmap {
        if (rotationDegrees == 0 && !mirrorX) return src
        val matrix = Matrix()
        if (rotationDegrees != 0) matrix.postRotate(rotationDegrees.toFloat())
        if (mirrorX) matrix.postScale(-1f, 1f)
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    private fun cropToRatio(src: Bitmap, targetRatio: Float): Bitmap {
        val w = src.width
        val h = src.height
        val currentRatio = w.toFloat() / h.toFloat()
        val (cropW, cropH) = if (currentRatio > targetRatio) {
            (h * targetRatio).roundToInt().coerceAtMost(w) to h
        } else {
            w to (w / targetRatio).roundToInt().coerceAtMost(h)
        }
        val left = ((w - cropW) / 2).coerceAtLeast(0)
        val top = ((h - cropH) / 2).coerceAtLeast(0)
        return Bitmap.createBitmap(src, left, top, cropW, cropH)
    }

    /** 在 GPU 光学成片上叠加日期水印与拍立得相纸边框 */
    private fun compositeFrameAndDate(
        photo: Bitmap,
        film: FilmSpec,
        showDate: Boolean,
        timestamp: Long
    ): Bitmap {
        val pol = film.isPolaroidFrame
        if (!pol && !showDate) return photo

        val w = photo.width
        val h = photo.height
        val pad = if (pol) (w * 0.06f).roundToInt() else 0
        val padBottom = if (pol) (w * 0.20f).roundToInt() else 0

        val outW = w + pad * 2
        val outH = h + pad + padBottom
        val result = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)

        if (pol) {
            canvas.drawColor(Color.parseColor("#F5F2EA"))
        }

        canvas.drawBitmap(photo, pad.toFloat(), pad.toFloat(), null)

        if (showDate) {
            val dateText = SimpleDateFormat("''yy MM dd", Locale.getDefault()).format(Date(timestamp))
            val fontSize = w * 0.05f
            val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FF8A2A")
                textSize = fontSize
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
                letterSpacing = 0.06f
                setShadowLayer(fontSize * 0.35f, 0f, 0f, Color.parseColor("#FF8A2A"))
            }
            canvas.drawText(dateText, pad + w * 0.93f, pad + h * 0.95f, datePaint)
        }

        if (pol) {
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#8A8478")
                textSize = w * 0.035f
                typeface = Typeface.MONOSPACE
                textAlign = Paint.Align.RIGHT
            }
            canvas.drawText(
                "${film.brand} ${film.name}",
                (outW - pad).toFloat(),
                outH - padBottom * 0.4f,
                labelPaint
            )
        }

        return result
    }

    private fun saveToMediaStore(
        context: Context,
        bitmap: Bitmap,
        film: FilmSpec,
        timestamp: Long
    ): Uri? {
        val timeTag = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date(timestamp))
        val fileName = "RETRO_${film.lutId.uppercase()}_$timeTag.jpg"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATE_TAKEN, timestamp)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/RetroCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            uri
        } catch (e: Exception) {
            Log.e("RetroCam", "保存到相册失败", e)
            resolver.delete(uri, null, null)
            null
        }
    }

    private fun createThumbnail(src: Bitmap, maxEdge: Int): Bitmap {
        val scale = min(maxEdge.toFloat() / src.width, maxEdge.toFloat() / src.height).coerceAtMost(1f)
        val tw = (src.width * scale).roundToInt().coerceAtLeast(1)
        val th = (src.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, tw, th, true)
    }
}