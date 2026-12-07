package com.example.films.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import com.example.films.model.FilmSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cbrt
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 供 OpenGL ES 3.0 GL_TEXTURE_3D 直接上传的 3D LUT 数据载体：
 * - rgbaFloatBuffer != null -> .cube / .lut3d 原生浮点 3D 网格（上传 GL_RGBA16F）
 * - rgbaByteBuffer  != null -> 兼容旧版 512x512 HaldCLUT PNG 解包后的 64³ 网格（上传 GL_RGBA8）
 */
data class Lut3DData(
    val size: Int,
    val domainMin: FloatArray,
    val domainMax: FloatArray,
    val rgbaFloatBuffer: ByteBuffer? = null,
    val rgbaByteBuffer: ByteBuffer? = null
)

object CubeLutConverter {

    private const val MAGIC = 0x44334C52 // "RL3D" (Little-Endian)
    private const val FORMAT_VERSION = 1
    private const val HEADER_BYTES = 40
    private const val DEFAULT_1D_EXPAND_SIZE = 33

    @Volatile
    private var cachedAppUpdateTime: Long = -1L

    /** 从 Uri 提取不带后缀的文件名，用于默认胶卷名 */
    fun readDisplayName(context: Context, uri: Uri): String {
        var name: String? = null
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0)
        }
        val raw = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "CUSTOM"
        return raw.substringBeforeLast('.').ifBlank { "CUSTOM" }
    }

    /**
     * 导入用户选中的 .cube 文件：
     * 直接解析并保存为全精度二进制 3D LUT（.lut3d），保留 .cube 原始网格尺寸与浮点精度，
     * 切卷加载时零文本解析开销（~1ms 直传 GPU GL_TEXTURE_3D）。
     */
    suspend fun convertAndSave(
        context: Context,
        uri: Uri,
        lutId: String
    ): String = withContext(Dispatchers.Default) {
        val stream = context.contentResolver.openInputStream(uri)
            ?: error("无法读取该 .cube 文件")
        val lut = stream.use { parseCubeToLut3D(it) }

        val dir = File(context.filesDir, "custom_luts").apply { mkdirs() }
        val outFile = File(dir, "$lutId.lut3d")
        writeBinaryLut3d(outFile, lut)
        outFile.absolutePath
    }

    /**
     * 为指定胶卷加载 3D LUT（同步方法，在 GL 渲染线程调用）：
     * 1. 自定义路径：支持 .lut3d（直读）、.cube（首次自动转缓存）、旧版 .png（无缝兼容）
     * 2. 内置资产：优先读取 assets/luts/<lutId>.cube（首次自动落盘 .lut3d 缓存），
     *    若不存在则自动回退读取 assets/luts/<lutId>.png
     */
    fun loadLutForFilm(context: Context, film: FilmSpec): Lut3DData? {
        val customPath = film.customLutPath
        if (!customPath.isNullOrBlank()) {
            val file = File(customPath)
            if (!file.exists()) return null
            return when {
                file.name.endsWith(".lut3d", ignoreCase = true) -> readBinaryLut3d(file)
                file.name.endsWith(".cube", ignoreCase = true) -> loadCachedFileCube(context, file)
                else -> loadHaldPngFromFile(file)
            }
        }

        // 内置胶卷：优先查找 assets/luts/<lutId>.cube
        loadCachedAssetCube(context, film.lutId)?.let { return it }

        // 回退读取现有 assets/luts/<lutId>.png
        return loadHaldPngFromAsset(context, "luts/${film.lutId}.png")
    }

    private fun loadCachedAssetCube(context: Context, lutId: String): Lut3DData? {
        val cacheDir = File(context.cacheDir, "lut3d_cache").apply { mkdirs() }
        val appVer = getAppUpdateTime(context)
        val cacheFile = File(cacheDir, "asset_${lutId}_${appVer}.lut3d")

        if (cacheFile.exists()) {
            readBinaryLut3d(cacheFile)?.let { return it }
            cacheFile.delete()
        }

        val assetStream = try {
            context.assets.open("luts/$lutId.cube")
        } catch (_: Exception) {
            return null
        }

        return try {
            val lut = assetStream.use { parseCubeToLut3D(it) }
            // 清理同一 lutId 的过期版本缓存
            cacheDir.listFiles { f ->
                f.name.startsWith("asset_${lutId}_") && f.name != cacheFile.name
            }?.forEach { it.delete() }
            runCatching { writeBinaryLut3d(cacheFile, lut) }
            lut
        } catch (e: Exception) {
            Log.e("RetroCam", "解析内置 .cube 失败: luts/$lutId.cube", e)
            null
        }
    }

    private fun loadCachedFileCube(context: Context, cubeFile: File): Lut3DData? {
        val cacheDir = File(context.cacheDir, "lut3d_cache").apply { mkdirs() }
        val safeKey = cubeFile.absolutePath.hashCode().toUInt().toString(16)
        val cacheFile = File(cacheDir, "file_${safeKey}_${cubeFile.lastModified()}.lut3d")

        if (cacheFile.exists()) {
            readBinaryLut3d(cacheFile)?.let { return it }
            cacheFile.delete()
        }

        return try {
            val lut = FileInputStream(cubeFile).use { parseCubeToLut3D(it) }
            runCatching { writeBinaryLut3d(cacheFile, lut) }
            lut
        } catch (e: Exception) {
            Log.e("RetroCam", "解析本地 .cube 失败: ${cubeFile.absolutePath}", e)
            null
        }
    }

    /** 将 512x512 Level 8（或任意标准方形）HaldCLUT PNG 解包为 3D 纹理字节缓冲 */
    private fun loadHaldPngFromAsset(context: Context, assetPath: String): Lut3DData? {
        return try {
            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inPremultiplied = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = context.assets.open(assetPath).use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return null
            bitmapToLut3D(bmp)
        } catch (e: Exception) {
            Log.w("RetroCam", "加载内置 PNG LUT 失败: $assetPath", e)
            null
        }
    }

    private fun loadHaldPngFromFile(file: File): Lut3DData? {
        return try {
            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inPremultiplied = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            bitmapToLut3D(bmp)
        } catch (e: Exception) {
            Log.w("RetroCam", "加载本地 PNG LUT 失败: ${file.absolutePath}", e)
            null
        }
    }

    private fun bitmapToLut3D(bmp: Bitmap): Lut3DData? {
        return try {
            val totalPixels = bmp.width * bmp.height
            val n = cbrt(totalPixels.toDouble()).roundToInt()
            if (n < 2 || n * n * n != totalPixels) {
                Log.e("RetroCam", "不支持的 HaldCLUT PNG 尺寸: ${bmp.width}x${bmp.height}")
                return null
            }
            // Level 8 HaldCLUT 行优先像素排列天然与 GL_TEXTURE_3D (R最快, G次之, B最慢) 完全一致
            val byteBuf = ByteBuffer.allocateDirect(totalPixels * 4).order(ByteOrder.nativeOrder())
            bmp.copyPixelsToBuffer(byteBuf)
            byteBuf.rewind()
            Lut3DData(
                size = n,
                domainMin = floatArrayOf(0f, 0f, 0f),
                domainMax = floatArrayOf(1f, 1f, 1f),
                rgbaFloatBuffer = null,
                rgbaByteBuffer = byteBuf
            )
        } finally {
            bmp.recycle()
        }
    }

    /** 将浮点 3D LUT 降级转为 RGBA8（仅用于极少数不支持浮点 3D 纹理上传的设备兜底） */
    fun floatLutToByteBuffer(lut: Lut3DData): ByteBuffer {
        val src = lut.rgbaFloatBuffer ?: error("rgbaFloatBuffer 为空")
        src.rewind()
        val fBuf = src.asFloatBuffer()
        val voxelCount = lut.size * lut.size * lut.size
        val out = ByteBuffer.allocateDirect(voxelCount * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until voxelCount) {
            val r = (fBuf.get().coerceIn(0f, 1f) * 255f).roundToInt().toByte()
            val g = (fBuf.get().coerceIn(0f, 1f) * 255f).roundToInt().toByte()
            val b = (fBuf.get().coerceIn(0f, 1f) * 255f).roundToInt().toByte()
            fBuf.get() // skip alpha
            out.put(r).put(g).put(b).put(0xFF.toByte())
        }
        src.rewind()
        out.rewind()
        return out
    }

    // ==================== 二进制 .lut3d 读写 ====================

    private fun writeBinaryLut3d(file: File, lut: Lut3DData) {
        val floatBuf = lut.rgbaFloatBuffer ?: error("缺少浮点 3D LUT 缓冲")
        val header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(MAGIC)
            putInt(FORMAT_VERSION)
            putInt(lut.size)
            putFloat(lut.domainMin[0])
            putFloat(lut.domainMin[1])
            putFloat(lut.domainMin[2])
            putFloat(lut.domainMax[0])
            putFloat(lut.domainMax[1])
            putFloat(lut.domainMax[2])
            putInt(0)
        }

        val tmp = File(file.parentFile, "${file.name}.tmp")
        BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { bos ->
            bos.write(header.array())
            val dup = floatBuf.duplicate().apply { rewind() }
            val chunk = ByteArray(64 * 1024)
            while (dup.hasRemaining()) {
                val n = min(chunk.size, dup.remaining())
                dup.get(chunk, 0, n)
                bos.write(chunk, 0, n)
            }
        }
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private fun readBinaryLut3d(file: File): Lut3DData? {
        return try {
            BufferedInputStream(FileInputStream(file), 64 * 1024).use { bis ->
                val headerBytes = ByteArray(HEADER_BYTES)
                if (readFully(bis, headerBytes) != HEADER_BYTES) return null
                val hdr = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
                if (hdr.int != MAGIC) return null
                if (hdr.int != FORMAT_VERSION) return null
                val size = hdr.int
                if (size !in 2..129) return null
                val dMin = floatArrayOf(hdr.float, hdr.float, hdr.float)
                val dMax = floatArrayOf(hdr.float, hdr.float, hdr.float)
                hdr.int // reserved

                val bodyBytes = size * size * size * 4 * 4
                val direct = ByteBuffer.allocateDirect(bodyBytes).order(ByteOrder.LITTLE_ENDIAN)
                val chunk = ByteArray(64 * 1024)
                var total = 0
                while (total < bodyBytes) {
                    val toRead = min(chunk.size, bodyBytes - total)
                    val read = bis.read(chunk, 0, toRead)
                    if (read <= 0) break
                    direct.put(chunk, 0, read)
                    total += read
                }
                if (total != bodyBytes) return null
                direct.rewind()

                Lut3DData(
                    size = size,
                    domainMin = dMin,
                    domainMax = dMax,
                    rgbaFloatBuffer = direct,
                    rgbaByteBuffer = null
                )
            }
        } catch (e: Exception) {
            Log.w("RetroCam", "读取 .lut3d 缓存失败: ${file.name}", e)
            null
        }
    }

    private fun readFully(input: InputStream, dest: ByteArray): Int {
        var offset = 0
        while (offset < dest.size) {
            val n = input.read(dest, offset, dest.size - offset)
            if (n <= 0) break
            offset += n
        }
        return offset
    }

    // ==================== 高性能无 Regex .cube 解析器 ====================

    private fun parseCubeToLut3D(stream: InputStream): Lut3DData {
        var size3d = 0
        var size1d = 0
        val domainMin = floatArrayOf(0f, 0f, 0f)
        val domainMax = floatArrayOf(1f, 1f, 1f)
        var dataBuf: FloatArray? = null
        var dataPos = 0
        val fallbackList = ArrayList<Float>(33 * 33 * 33 * 3)
        val tokens = ArrayList<String>(6)

        BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 32 * 1024).use { reader ->
            var firstLine = true
            while (true) {
                var line = reader.readLine() ?: break
                if (firstLine) {
                    firstLine = false
                    if (line.isNotEmpty() && line[0] == '\uFEFF') {
                        line = line.substring(1)
                    }
                }
                val hashIdx = line.indexOf('#')
                val endIdx = if (hashIdx >= 0) hashIdx else line.length
                tokenizeWhitespace(line, endIdx, tokens)
                if (tokens.isEmpty()) continue

                val first = tokens[0]
                val firstChar = first[0]
                // 快速路径：数字行直接解析三通道浮点
                if (firstChar in '0'..'9' || firstChar == '-' || firstChar == '+' || firstChar == '.') {
                    if (tokens.size >= 3) {
                        val r = tokens[0].toFloatOrNull()
                        val g = tokens[1].toFloatOrNull()
                        val b = tokens[2].toFloatOrNull()
                        if (r != null && g != null && b != null) {
                            val buf = dataBuf
                            if (buf != null) {
                                if (dataPos + 2 < buf.size) {
                                    buf[dataPos++] = r
                                    buf[dataPos++] = g
                                    buf[dataPos++] = b
                                }
                            } else {
                                fallbackList.add(r); fallbackList.add(g); fallbackList.add(b)
                            }
                        }
                    }
                    continue
                }

                when (first.uppercase()) {
                    "TITLE" -> Unit
                    "LUT_3D_SIZE" -> {
                        size3d = tokens.getOrNull(1)?.toIntOrNull() ?: 0
                        require(size3d in 2..129) { "不支持的 LUT_3D_SIZE: $size3d" }
                        dataBuf = FloatArray(size3d * size3d * size3d * 3)
                        dataPos = 0
                    }
                    "LUT_1D_SIZE" -> {
                        size1d = tokens.getOrNull(1)?.toIntOrNull() ?: 0
                        require(size1d in 2..65536) { "不支持的 LUT_1D_SIZE: $size1d" }
                        if (size3d == 0) {
                            dataBuf = FloatArray(size1d * 3)
                            dataPos = 0
                        }
                    }
                    "DOMAIN_MIN" -> if (tokens.size >= 4) {
                        domainMin[0] = tokens[1].toFloatOrNull() ?: 0f
                        domainMin[1] = tokens[2].toFloatOrNull() ?: 0f
                        domainMin[2] = tokens[3].toFloatOrNull() ?: 0f
                    }
                    "DOMAIN_MAX" -> if (tokens.size >= 4) {
                        domainMax[0] = tokens[1].toFloatOrNull() ?: 1f
                        domainMax[1] = tokens[2].toFloatOrNull() ?: 1f
                        domainMax[2] = tokens[3].toFloatOrNull() ?: 1f
                    }
                    "LUT_3D_INPUT_RANGE", "LUT_1D_INPUT_RANGE" -> if (tokens.size >= 3) {
                        val lo = tokens[1].toFloatOrNull() ?: 0f
                        val hi = tokens[2].toFloatOrNull() ?: 1f
                        domainMin.fill(lo)
                        domainMax.fill(hi)
                    }
                }
            }
        }

        if (size3d > 1) {
            val expected = size3d * size3d * size3d * 3
            val values = dataBuf ?: FloatArray(fallbackList.size) { fallbackList[it] }
            val count = if (dataBuf != null) dataPos else fallbackList.size
            require(count >= expected) {
                "文件内容不完整：预期 ${expected / 3} 组 3D 色彩数据，实际仅 ${count / 3} 组"
            }

            // 打包为 RGBA Float 缓冲（4 通道 16 字节对齐，直传 GL_RGBA16F / GL_FLOAT）
            val voxels = size3d * size3d * size3d
            val direct = ByteBuffer.allocateDirect(voxels * 4 * 4).order(ByteOrder.LITTLE_ENDIAN)
            val fb = direct.asFloatBuffer()
            var srcIdx = 0
            for (i in 0 until voxels) {
                fb.put(values[srcIdx++])
                fb.put(values[srcIdx++])
                fb.put(values[srcIdx++])
                fb.put(1f)
            }
            direct.rewind()
            return Lut3DData(
                size = size3d,
                domainMin = domainMin,
                domainMax = domainMax,
                rgbaFloatBuffer = direct,
                rgbaByteBuffer = null
            )
        } else if (size1d > 1) {
            val expected = size1d * 3
            val values = dataBuf ?: FloatArray(fallbackList.size) { fallbackList[it] }
            val count = if (dataBuf != null) dataPos else fallbackList.size
            require(count >= expected) {
                "文件内容不完整：预期 ${expected / 3} 组 1D 色彩数据，实际仅 ${count / 3} 组"
            }

            val n = DEFAULT_1D_EXPAND_SIZE
            val max1d = (size1d - 1).toFloat()
            val minR = domainMin[0]; val spanR = (domainMax[0] - minR).takeIf { it > 1e-5f } ?: 1f
            val minG = domainMin[1]; val spanG = (domainMax[1] - minG).takeIf { it > 1e-5f } ?: 1f
            val minB = domainMin[2]; val spanB = (domainMax[2] - minB).takeIf { it > 1e-5f } ?: 1f

            fun sample1d(v: Float, lo: Float, span: Float, ch: Int): Float {
                val f = (((v - lo) / span).coerceIn(0f, 1f)) * max1d
                val i0 = floor(f).toInt().coerceIn(0, size1d - 1)
                val i1 = min(i0 + 1, size1d - 1)
                val t = f - i0
                return values[i0 * 3 + ch] * (1f - t) + values[i1 * 3 + ch] * t
            }

            val direct = ByteBuffer.allocateDirect(n * n * n * 4 * 4).order(ByteOrder.LITTLE_ENDIAN)
            val fb = direct.asFloatBuffer()
            val denom = (n - 1).toFloat()
            for (b in 0 until n) {
                val ob = sample1d(b / denom, minB, spanB, 2)
                for (g in 0 until n) {
                    val og = sample1d(g / denom, minG, spanG, 1)
                    for (r in 0 until n) {
                        val or = sample1d(r / denom, minR, spanR, 0)
                        fb.put(or).put(og).put(ob).put(1f)
                    }
                }
            }
            direct.rewind()
            return Lut3DData(
                size = n,
                domainMin = floatArrayOf(0f, 0f, 0f),
                domainMax = floatArrayOf(1f, 1f, 1f),
                rgbaFloatBuffer = direct,
                rgbaByteBuffer = null
            )
        } else {
            error("未识别到有效的 LUT_3D_SIZE 或 LUT_1D_SIZE")
        }
    }

    private fun tokenizeWhitespace(line: String, endIdx: Int, out: ArrayList<String>) {
        out.clear()
        var i = 0
        while (i < endIdx) {
            while (i < endIdx && line[i] <= ' ') i++
            if (i >= endIdx) break
            val start = i
            while (i < endIdx && line[i] > ' ') i++
            out.add(line.substring(start, i))
        }
    }

    private fun getAppUpdateTime(context: Context): Long {
        val cached = cachedAppUpdateTime
        if (cached >= 0L) return cached
        val ts = try {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            info.lastUpdateTime
        } catch (_: Exception) {
            0L
        }
        cachedAppUpdateTime = ts
        return ts
    }
}
