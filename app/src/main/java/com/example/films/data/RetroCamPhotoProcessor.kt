package com.example.films.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.camera.core.ImageProxy
import com.example.films.camera.OffscreenFilmRenderer
import com.example.films.model.AspectRatioMode
import com.example.films.model.CapturedShot
import com.example.films.model.FilmSpec
import com.example.films.model.RetroCamSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

data class ProcessedPhotoResult(
    val savedUri: Uri?,
    val thumbBitmap: Bitmap
)

/** 从 CameraX ImageProxy 立即抽离的轻量帧数据，抽离后马上关闭 ImageProxy 以支持高速连拍 */
data class RawCapturedFrame(
    val jpegBytes: ByteArray,
    val rotationDegrees: Int
)

/** 写入成片 JPEG 的 EXIF 胶卷配方备注 */
data class PhotoExifMeta(
    val strength: Float = 1f,
    val ratioLabel: String = "3:4",
    val modeLabel: String = "单张"
)

object RetroCamPhotoProcessor {

    private const val MAX_OUTPUT_EDGE = 2400
    private val glRenderMutex = Mutex()

    /** 立即复制 JPEG 字节并释放 ImageProxy 缓冲区，供异步冲洗队列使用 */
    fun extractRawFrame(imageProxy: ImageProxy): RawCapturedFrame {
        val rotationDegrees = imageProxy.imageInfo.rotationDegrees
        val jpegBytes = try {
            val buffer = imageProxy.planes[0].buffer
            ByteArray(buffer.remaining()).also { buffer.get(it) }
        } finally {
            imageProxy.close()
        }
        return RawCapturedFrame(jpegBytes, rotationDegrees)
    }

    /** 相机拍照冲洗管线（ImageProxy 兼容入口） */
    suspend fun developAndSave(
        context: Context,
        imageProxy: ImageProxy,
        film: FilmSpec,
        strength: Float = 1f,
        ratioMode: AspectRatioMode,
        isFrontCamera: Boolean,
        showDate: Boolean,
        timestamp: Long,
        settings: RetroCamSettings = RetroCamSettings(),
        targetRatio: Float = ratioMode.ratio
    ): ProcessedPhotoResult {
        val rawFrame = extractRawFrame(imageProxy)
        return developRawAndSave(
            context = context,
            rawFrame = rawFrame,
            film = film,
            strength = strength,
            ratioMode = ratioMode,
            isFrontCamera = isFrontCamera,
            showDate = showDate,
            timestamp = timestamp,
            settings = settings,
            targetRatio = targetRatio
        )
    }

    /** 异步冲洗队列核心入口：解码 -> 旋转/镜像 -> 裁切 -> EGL 5-Pass -> 边框/日期 -> 写 EXIF 存盘 */
    suspend fun developRawAndSave(
        context: Context,
        rawFrame: RawCapturedFrame,
        film: FilmSpec,
        strength: Float = 1f,
        ratioMode: AspectRatioMode,
        isFrontCamera: Boolean,
        showDate: Boolean,
        timestamp: Long,
        settings: RetroCamSettings = RetroCamSettings(),
        targetRatio: Float = ratioMode.ratio
    ): ProcessedPhotoResult = withContext(Dispatchers.Default) {
        val cropped = prepareRawBitmap(rawFrame, targetRatio, isFrontCamera, settings)

        val developed = glRenderMutex.withLock {
            OffscreenFilmRenderer.render(context, cropped, film, strength)
        }
        cropped.recycle()

        val finalBitmap = compositeFrameAndDate(developed, film, showDate, timestamp, settings)
        if (finalBitmap !== developed) developed.recycle()

        val meta = PhotoExifMeta(
            strength = strength,
            ratioLabel = ratioMode.label,
            modeLabel = "单张"
        )
        val savedUri = saveToMediaStore(context, finalBitmap, film, timestamp, meta)
        val thumb = createThumbnail(finalBitmap, 220)
        finalBitmap.recycle()

        ProcessedPhotoResult(savedUri = savedUri, thumbBitmap = thumb)
    }

    /** 仅解码、旋转并按画幅裁切，不跑滤镜（ImageProxy 入口） */
    suspend fun prepareRawFrame(
        imageProxy: ImageProxy,
        targetRatio: Float,
        isFrontCamera: Boolean,
        settings: RetroCamSettings = RetroCamSettings()
    ): Bitmap {
        val rawFrame = extractRawFrame(imageProxy)
        return prepareRawBitmap(rawFrame, targetRatio, isFrontCamera, settings)
    }

    /** 仅解码、旋转并按画幅裁切，不跑滤镜（RawCapturedFrame 入口） */
    suspend fun prepareRawBitmap(
        rawFrame: RawCapturedFrame,
        targetRatio: Float,
        isFrontCamera: Boolean,
        settings: RetroCamSettings = RetroCamSettings()
    ): Bitmap = withContext(Dispatchers.Default) {
        val rawBitmap = decodeSampledBitmap(rawFrame.jpegBytes, MAX_OUTPUT_EDGE)
            ?: error("无法解码相机 JPEG 数据")
        val oriented = orientBitmap(rawBitmap, rawFrame.rotationDegrees, isFrontCamera && settings.mirrorFrontCamera)
        if (oriented !== rawBitmap) rawBitmap.recycle()

        val cropped = cropToRatio(oriented, targetRatio)
        if (cropped !== oriented) oriented.recycle()
        cropped
    }

    /** 双重曝光（ImageProxy 兼容入口） */
    suspend fun mergeDoubleExposureAndSave(
        context: Context,
        firstRaw: Bitmap,
        secondProxy: ImageProxy,
        film: FilmSpec,
        strength: Float,
        isFrontCamera: Boolean,
        showDate: Boolean,
        timestamp: Long,
        settings: RetroCamSettings = RetroCamSettings()
    ): ProcessedPhotoResult {
        val secondRawFrame = extractRawFrame(secondProxy)
        return mergeDoubleExposureRawAndSave(
            context = context,
            firstRaw = firstRaw,
            secondRawFrame = secondRawFrame,
            film = film,
            strength = strength,
            ratioLabel = "双曝",
            isFrontCamera = isFrontCamera,
            showDate = showDate,
            timestamp = timestamp,
            settings = settings
        )
    }

    /** 双重曝光：两张未冲洗底图滤色叠加后，统一走 5-Pass 光学冲洗并写入 EXIF */
    suspend fun mergeDoubleExposureRawAndSave(
        context: Context,
        firstRaw: Bitmap,
        secondRawFrame: RawCapturedFrame,
        film: FilmSpec,
        strength: Float,
        ratioLabel: String = "3:4",
        isFrontCamera: Boolean,
        showDate: Boolean,
        timestamp: Long,
        settings: RetroCamSettings = RetroCamSettings()
    ): ProcessedPhotoResult = withContext(Dispatchers.Default) {
        val firstRatio = firstRaw.width.toFloat() / firstRaw.height.toFloat()
        val secondRaw = prepareRawBitmap(secondRawFrame, firstRatio, isFrontCamera, settings)

        val w = firstRaw.width
        val h = firstRaw.height
        val blended = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(blended)
        canvas.drawColor(Color.BLACK)

        val attenMatrix = ColorMatrix().apply { setScale(0.84f, 0.84f, 0.84f, 1f) }
        val p1 = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(attenMatrix)
        }
        canvas.drawBitmap(firstRaw, null, Rect(0, 0, w, h), p1)

        val p2 = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(attenMatrix)
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        }
        canvas.drawBitmap(secondRaw, null, Rect(0, 0, w, h), p2)
        secondRaw.recycle()

        val developed = glRenderMutex.withLock {
            OffscreenFilmRenderer.render(context, blended, film, strength)
        }
        blended.recycle()

        val finalBitmap = compositeFrameAndDate(developed, film, showDate, timestamp, settings)
        if (finalBitmap !== developed) developed.recycle()

        val meta = PhotoExifMeta(
            strength = strength,
            ratioLabel = ratioLabel,
            modeLabel = "双重曝光"
        )
        val savedUri = saveToMediaStore(context, finalBitmap, film, timestamp, meta)
        val thumb = createThumbnail(finalBitmap, 220)
        finalBitmap.recycle()

        ProcessedPhotoResult(savedUri = savedUri, thumbBitmap = thumb)
    }

    /** 半格双联第 1 帧（ImageProxy 兼容入口） */
    suspend fun developHalfFrameSingle(
        context: Context,
        imageProxy: ImageProxy,
        film: FilmSpec,
        strength: Float,
        isFrontCamera: Boolean,
        targetRatio: Float = 0.75f,
        settings: RetroCamSettings = RetroCamSettings()
    ): Bitmap {
        val rawFrame = extractRawFrame(imageProxy)
        return developHalfFrameRawSingle(context, rawFrame, film, strength, isFrontCamera, targetRatio, settings)
    }

    /** 半格双联单格冲洗（RawCapturedFrame 入口） */
    suspend fun developHalfFrameRawSingle(
        context: Context,
        rawFrame: RawCapturedFrame,
        film: FilmSpec,
        strength: Float,
        isFrontCamera: Boolean,
        targetRatio: Float = 0.75f,
        settings: RetroCamSettings = RetroCamSettings()
    ): Bitmap = withContext(Dispatchers.Default) {
        val cropped = prepareRawBitmap(rawFrame, targetRatio, isFrontCamera, settings)
        val developed = glRenderMutex.withLock {
            OffscreenFilmRenderer.render(context, cropped, film, strength)
        }
        cropped.recycle()
        developed
    }

    /** 半格双联第 2 帧（ImageProxy 兼容入口） */
    suspend fun mergeHalfFrameAndSave(
        context: Context,
        leftDeveloped: Bitmap,
        secondProxy: ImageProxy,
        film: FilmSpec,
        strength: Float,
        isFrontCamera: Boolean,
        showDate: Boolean,
        timestamp: Long,
        settings: RetroCamSettings = RetroCamSettings()
    ): ProcessedPhotoResult {
        val secondRawFrame = extractRawFrame(secondProxy)
        return mergeHalfFrameRawAndSave(
            context = context,
            leftDeveloped = leftDeveloped,
            secondRawFrame = secondRawFrame,
            film = film,
            strength = strength,
            isFrontCamera = isFrontCamera,
            showDate = showDate,
            timestamp = timestamp,
            settings = settings
        )
    }

    /** 半格双联拼合冲洗并写入 EXIF */
    suspend fun mergeHalfFrameRawAndSave(
        context: Context,
        leftDeveloped: Bitmap,
        secondRawFrame: RawCapturedFrame,
        film: FilmSpec,
        strength: Float,
        isFrontCamera: Boolean,
        showDate: Boolean,
        timestamp: Long,
        settings: RetroCamSettings = RetroCamSettings()
    ): ProcessedPhotoResult = withContext(Dispatchers.Default) {
        val isHorizontalSingle = leftDeveloped.width > leftDeveloped.height
        val singleRatio = if (isHorizontalSingle) 4f / 3f else 3f / 4f
        val rightDeveloped = developHalfFrameRawSingle(
            context, secondRawFrame, film, strength, isFrontCamera, singleRatio, settings
        )

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val diptych = if (!isHorizontalSingle) {
            val frameH = minOf(leftDeveloped.height, rightDeveloped.height).coerceAtMost(1800)
            val frameW = (frameH * 0.75f).roundToInt().coerceAtLeast(1)
            val border = (frameH * 0.032f).roundToInt().coerceAtLeast(10)
            val gap = (frameH * 0.022f).roundToInt().coerceAtLeast(8)
            Bitmap.createBitmap(frameW * 2 + border * 2 + gap, frameH + border * 2, Bitmap.Config.ARGB_8888).also { bmp ->
                val c = Canvas(bmp)
                c.drawColor(Color.parseColor("#0C0C0E"))
                c.drawBitmap(leftDeveloped, null, Rect(border, border, border + frameW, border + frameH), paint)
                val rx = border + frameW + gap
                c.drawBitmap(rightDeveloped, null, Rect(rx, border, rx + frameW, border + frameH), paint)
            }
        } else {
            val frameW = minOf(leftDeveloped.width, rightDeveloped.width).coerceAtMost(1800)
            val frameH = (frameW * 0.75f).roundToInt().coerceAtLeast(1)
            val border = (frameW * 0.032f).roundToInt().coerceAtLeast(10)
            val gap = (frameW * 0.022f).roundToInt().coerceAtLeast(8)
            Bitmap.createBitmap(frameW + border * 2, frameH * 2 + border * 2 + gap, Bitmap.Config.ARGB_8888).also { bmp ->
                val c = Canvas(bmp)
                c.drawColor(Color.parseColor("#0C0C0E"))
                c.drawBitmap(leftDeveloped, null, Rect(border, border, border + frameW, border + frameH), paint)
                val by = border + frameH + gap
                c.drawBitmap(rightDeveloped, null, Rect(border, by, border + frameW, by + frameH), paint)
            }
        }
        rightDeveloped.recycle()

        val finalBitmap = compositeFrameAndDate(diptych, film, showDate, timestamp, settings)
        if (finalBitmap !== diptych) diptych.recycle()

        val meta = PhotoExifMeta(
            strength = strength,
            ratioLabel = if (isHorizontalSingle) "双格竖条" else "双格横联",
            modeLabel = "半格双联"
        )
        val savedUri = saveToMediaStore(context, finalBitmap, film, timestamp, meta)
        val thumb = createThumbnail(finalBitmap, 220)
        finalBitmap.recycle()

        ProcessedPhotoResult(savedUri = savedUri, thumbBitmap = thumb)
    }

    /** 供旧照导入暗房使用：按 EXIF 方向解码轻量底图 */
    suspend fun decodeOrientedFromUri(
        context: Context,
        uri: Uri,
        maxEdge: Int = 960
    ): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val rotation = readExifRotation(context, uri)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxEdge)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@withContext null

            val oriented = orientBitmap(raw, rotation, mirrorX = false)
            if (oriented !== raw) raw.recycle()
            oriented
        } catch (e: Exception) {
            Log.e("RetroCam", "解码导入照片失败", e)
            null
        }
    }

    /** 供旧照导入暗房使用：对预览底图跑一次 5-Pass GPU 实时预览 */
    suspend fun renderImportPreview(
        context: Context,
        sourceBitmap: Bitmap,
        film: FilmSpec,
        strength: Float,
        ratioMode: AspectRatioMode?,
        showDate: Boolean,
        timestamp: Long,
        settings: RetroCamSettings = RetroCamSettings()
    ): Bitmap = withContext(Dispatchers.Default) {
        val cropped = if (ratioMode != null) cropToRatio(sourceBitmap, ratioMode.ratio) else sourceBitmap
        val developed = glRenderMutex.withLock {
            OffscreenFilmRenderer.render(context, cropped, film, strength)
        }
        if (cropped !== sourceBitmap) cropped.recycle()

        val composed = compositeFrameAndDate(developed, film, showDate, timestamp, settings)
        if (composed !== developed) developed.recycle()
        composed
    }

    /** 旧照高清冲洗并保存到系统相册 Pictures/RetroCam（附带 EXIF 胶卷备注） */
    suspend fun developUriAndSave(
        context: Context,
        uri: Uri,
        film: FilmSpec,
        strength: Float,
        ratioMode: AspectRatioMode?,
        showDate: Boolean,
        timestamp: Long,
        settings: RetroCamSettings = RetroCamSettings()
    ): ProcessedPhotoResult = withContext(Dispatchers.Default) {
        val source = decodeOrientedFromUri(context, uri, MAX_OUTPUT_EDGE)
            ?: error("无法读取该照片")

        val cropped = if (ratioMode != null) cropToRatio(source, ratioMode.ratio) else source
        if (cropped !== source) source.recycle()

        val developed = glRenderMutex.withLock {
            OffscreenFilmRenderer.render(context, cropped, film, strength)
        }
        cropped.recycle()

        val finalBitmap = compositeFrameAndDate(developed, film, showDate, timestamp, settings)
        if (finalBitmap !== developed) developed.recycle()

        val meta = PhotoExifMeta(
            strength = strength,
            ratioLabel = ratioMode?.label ?: "原比例",
            modeLabel = "暗房冲洗"
        )
        val savedUri = saveToMediaStore(context, finalBitmap, film, timestamp, meta)
        val thumb = createThumbnail(finalBitmap, 220)
        finalBitmap.recycle()

        ProcessedPhotoResult(savedUri = savedUri, thumbBitmap = thumb)
    }

    /** 启动时从系统相册 Pictures/RetroCam 自动回载最近 50 张历史成片 */
    suspend fun loadHistoryShots(
        context: Context,
        allFilms: List<FilmSpec>,
        limit: Int = 50
    ): List<CapturedShot> = withContext(Dispatchers.IO) {
        val result = mutableListOf<CapturedShot>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT
        )
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        } else {
            "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?"
        }
        val selectionArgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf("%RetroCam%")
        } else {
            arrayOf("RETRO_%")
        }
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val takenCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val wCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
                val hCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)

                while (cursor.moveToNext() && result.size < limit) {
                    val mediaId = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol) ?: ""
                    val dateTaken = cursor.getLong(takenCol)
                    val dateAddedSec = cursor.getLong(addedCol)
                    val ts = if (dateTaken > 0L) dateTaken else dateAddedSec * 1000L
                    val w = cursor.getInt(wCol)
                    val h = cursor.getInt(hCol)

                    val uri = ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        mediaId
                    )
                    val matchedFilm = matchFilmByFileName(displayName, allFilms)
                    val ratio = guessRatioMode(w, h)
                    val thumb = loadPreviewBitmap(context, uri, 220) ?: continue

                    result.add(
                        CapturedShot(
                            id = mediaId,
                            film = matchedFilm,
                            ratioMode = ratio,
                            isFrontCamera = false,
                            showDate = false,
                            timestamp = ts,
                            savedUri = uri,
                            thumbBitmap = thumb
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w("RetroCam", "读取历史相册失败（可能缺少权限）", e)
        }
        result
    }

    /** 供显影查看器按需解码清晰预览图 */
    suspend fun loadPreviewBitmap(context: Context, uri: Uri, maxEdge: Int = 1600): Bitmap? =
        withContext(Dispatchers.IO) {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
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

    private fun readExifRotation(context: Context, uri: Uri): Int {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                when (ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (_: Exception) {
            0
        }
    }

    private fun matchFilmByFileName(displayName: String, allFilms: List<FilmSpec>): FilmSpec {
        return allFilms.firstOrNull { film ->
            displayName.startsWith("RETRO_${film.lutId}_", ignoreCase = true)
        } ?: allFilms.first()
    }

    private fun guessRatioMode(w: Int, h: Int): AspectRatioMode {
        if (w <= 0 || h <= 0) return AspectRatioMode.R3_4
        val r = w.toFloat() / h.toFloat()
        return AspectRatioMode.entries.minByOrNull { abs(it.ratio - r) } ?: AspectRatioMode.R3_4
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

    private fun compositeFrameAndDate(
        photo: Bitmap,
        film: FilmSpec,
        showDate: Boolean,
        timestamp: Long,
        settings: RetroCamSettings = RetroCamSettings()
    ): Bitmap {
        val pol = settings.shouldUsePolaroidFrame(film)
        if (!pol && !showDate) return photo

        val w = photo.width
        val h = photo.height
        val baseEdge = minOf(w, h)
        val pad = if (pol) (baseEdge * 0.06f).roundToInt() else 0
        val padBottom = if (pol) (baseEdge * 0.20f).roundToInt() else 0

        val outW = w + pad * 2
        val outH = h + pad + padBottom
        val result = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)

        if (pol) {
            canvas.drawColor(Color.parseColor("#F5F2EA"))
        }

        canvas.drawBitmap(photo, pad.toFloat(), pad.toFloat(), null)

        if (showDate) {
            val dateText = settings.formatDateStamp(timestamp)
            val fontSize = baseEdge * 0.05f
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
                textSize = baseEdge * 0.035f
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
        timestamp: Long,
        exifMeta: PhotoExifMeta = PhotoExifMeta()
    ): Uri? {
        // 带毫秒后缀避免快速连拍同秒重名覆盖
        val timeTag = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(timestamp))
        val fileName = "RETRO_${film.lutId.uppercase(Locale.US)}_$timeTag.jpg"

        val tmpFile = File(context.cacheDir, "retro_tmp_${timestamp}_${System.nanoTime()}.jpg")
        try {
            tmpFile.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            writeFilmExif(tmpFile, film, timestamp, exifMeta)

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
                    tmpFile.inputStream().use { input -> input.copyTo(out) }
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
        } catch (e: Exception) {
            Log.e("RetroCam", "生成临时 JPEG 失败", e)
            return null
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    /** 将胶卷品牌、型号、影响度、画幅与模式写入成片 EXIF，导出到电脑或相册均可溯源 */
    private fun writeFilmExif(
        file: File,
        film: FilmSpec,
        timestamp: Long,
        meta: PhotoExifMeta
    ) {
        try {
            val exif = ExifInterface(file.absolutePath)
            val dateTime = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(timestamp))
            val pct = (meta.strength * 100f).roundToInt()
            val note = "RetroCam | ${film.brand} ${film.name} ISO${film.iso} | $pct% | ${meta.ratioLabel} | ${meta.modeLabel}"

            exif.setAttribute(ExifInterface.TAG_MAKE, film.brand)
            exif.setAttribute(ExifInterface.TAG_MODEL, film.name)
            exif.setAttribute(ExifInterface.TAG_DATETIME, dateTime)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                exif.setAttribute(ExifInterface.TAG_SOFTWARE, "RetroCam")
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dateTime)
                exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, note)
                exif.setAttribute(ExifInterface.TAG_USER_COMMENT, note)
            }
            exif.saveAttributes()
        } catch (e: Exception) {
            Log.w("RetroCam", "写入 EXIF 胶卷备注失败（不影响保存成片）", e)
        }
    }

    private fun createThumbnail(src: Bitmap, maxEdge: Int): Bitmap {
        val scale = min(maxEdge.toFloat() / src.width, maxEdge.toFloat() / src.height).coerceAtMost(1f)
        val tw = (src.width * scale).roundToInt().coerceAtLeast(1)
        val th = (src.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, tw, th, true)
    }
}
