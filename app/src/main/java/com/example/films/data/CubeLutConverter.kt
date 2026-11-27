package com.example.films.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

object CubeLutConverter {

    /** 从 Uri 提取不带后缀的文件名，用于默认胶卷名 */
    fun readDisplayName(context: Context, uri: Uri): String {
        var name: String? = null
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0)
        }
        val raw = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "CUSTOM"
        return raw.substringBeforeLast('.').ifBlank { "CUSTOM" }
    }

    /** 解析 .cube 并重采样保存为 512x512 Level 8 HaldCLUT PNG，返回本地绝对路径 */
    suspend fun convertAndSave(
        context: Context,
        uri: Uri,
        lutId: String
    ): String = withContext(Dispatchers.Default) {
        val parsed = parseCube(context, uri)
        val pixels = IntArray(512 * 512)

        if (parsed.size3d > 0) {
            val n = parsed.size3d
            val data = parsed.values
            val maxGrid = (n - 1).toFloat()
            val minR = parsed.domainMin[0]; val spanR = (parsed.domainMax[0] - minR).takeIf { it > 1e-5f } ?: 1f
            val minG = parsed.domainMin[1]; val spanG = (parsed.domainMax[1] - minG).takeIf { it > 1e-5f } ?: 1f
            val minB = parsed.domainMin[2]; val spanB = (parsed.domainMax[2] - minB).takeIf { it > 1e-5f } ?: 1f

            fun at(ri: Int, gi: Int, bi: Int, ch: Int): Float =
                data[((bi * n + gi) * n + ri) * 3 + ch]

            var idx = 0
            for (b in 0 until 64) {
                val fbNorm = ((b / 63f) - minB) / spanB
                val fb = fbNorm.coerceIn(0f, 1f) * maxGrid
                val b0 = floor(fb).toInt().coerceIn(0, n - 1)
                val b1 = min(b0 + 1, n - 1)
                val db = fb - b0

                for (g in 0 until 64) {
                    val fgNorm = ((g / 63f) - minG) / spanG
                    val fg = fgNorm.coerceIn(0f, 1f) * maxGrid
                    val g0 = floor(fg).toInt().coerceIn(0, n - 1)
                    val g1 = min(g0 + 1, n - 1)
                    val dg = fg - g0

                    for (r in 0 until 64) {
                        val frNorm = ((r / 63f) - minR) / spanR
                        val fr = frNorm.coerceIn(0f, 1f) * maxGrid
                        val r0 = floor(fr).toInt().coerceIn(0, n - 1)
                        val r1 = min(r0 + 1, n - 1)
                        val dr = fr - r0

                        val outR = trilinear(::at, r0, r1, g0, g1, b0, b1, dr, dg, db, 0)
                        val outG = trilinear(::at, r0, r1, g0, g1, b0, b1, dr, dg, db, 1)
                        val outB = trilinear(::at, r0, r1, g0, g1, b0, b1, dr, dg, db, 2)

                        // 标准 HaldCLUT Level 8 行优先排列：idx = b*4096 + g*64 + r
                        pixels[idx++] = Color.argb(
                            255,
                            (outR.coerceIn(0f, 1f) * 255f).roundToInt(),
                            (outG.coerceIn(0f, 1f) * 255f).roundToInt(),
                            (outB.coerceIn(0f, 1f) * 255f).roundToInt()
                        )
                    }
                }
            }
        } else {
            // 兼容 1D .cube LUT
            val n = parsed.size1d
            val data = parsed.values
            val maxGrid = (n - 1).toFloat()
            fun sample1d(v: Float, ch: Int): Float {
                val f = v.coerceIn(0f, 1f) * maxGrid
                val i0 = floor(f).toInt().coerceIn(0, n - 1)
                val i1 = min(i0 + 1, n - 1)
                val t = f - i0
                return data[i0 * 3 + ch] * (1f - t) + data[i1 * 3 + ch] * t
            }
            var idx = 0
            for (b in 0 until 64) {
                val outB = (sample1d(b / 63f, 2).coerceIn(0f, 1f) * 255f).roundToInt()
                for (g in 0 until 64) {
                    val outG = (sample1d(g / 63f, 1).coerceIn(0f, 1f) * 255f).roundToInt()
                    for (r in 0 until 64) {
                        val outR = (sample1d(r / 63f, 0).coerceIn(0f, 1f) * 255f).roundToInt()
                        pixels[idx++] = Color.argb(255, outR, outG, outB)
                    }
                }
            }
        }

        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, 512, 0, 0, 512, 512)

        val dir = File(context.filesDir, "custom_luts").apply { mkdirs() }
        val outFile = File(dir, "$lutId.png")
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bitmap.recycle()
        outFile.absolutePath
    }

    private inline fun trilinear(
        at: (Int, Int, Int, Int) -> Float,
        r0: Int, r1: Int, g0: Int, g1: Int, b0: Int, b1: Int,
        dr: Float, dg: Float, db: Float, ch: Int
    ): Float {
        val c000 = at(r0, g0, b0, ch); val c100 = at(r1, g0, b0, ch)
        val c010 = at(r0, g1, b0, ch); val c110 = at(r1, g1, b0, ch)
        val c001 = at(r0, g0, b1, ch); val c101 = at(r1, g0, b1, ch)
        val c011 = at(r0, g1, b1, ch); val c111 = at(r1, g1, b1, ch)
        val c00 = c000 + (c100 - c000) * dr
        val c10 = c010 + (c110 - c010) * dr
        val c01 = c001 + (c101 - c001) * dr
        val c11 = c011 + (c111 - c011) * dr
        val c0 = c00 + (c10 - c00) * dg
        val c1 = c01 + (c11 - c01) * dg
        return c0 + (c1 - c0) * db
    }

    private class ParsedCube(
        val size3d: Int,
        val size1d: Int,
        val domainMin: FloatArray,
        val domainMax: FloatArray,
        val values: FloatArray
    )

    private fun parseCube(context: Context, uri: Uri): ParsedCube {
        var size3d = 0
        var size1d = 0
        val domainMin = floatArrayOf(0f, 0f, 0f)
        val domainMax = floatArrayOf(1f, 1f, 1f)
        val raw = ArrayList<Float>(33 * 33 * 33 * 3)

        val stream = context.contentResolver.openInputStream(uri)
            ?: error("无法读取该 .cube 文件")
        BufferedReader(InputStreamReader(stream)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val cleaned = line.substringBefore('#').trim()
                if (cleaned.isEmpty()) continue
                val parts = cleaned.split(Regex("\\s+"))
                when (parts[0].uppercase()) {
                    "TITLE" -> Unit
                    "LUT_3D_SIZE" -> size3d = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    "LUT_1D_SIZE" -> size1d = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    "DOMAIN_MIN" -> if (parts.size >= 4) {
                        domainMin[0] = parts[1].toFloatOrNull() ?: 0f
                        domainMin[1] = parts[2].toFloatOrNull() ?: 0f
                        domainMin[2] = parts[3].toFloatOrNull() ?: 0f
                    }
                    "DOMAIN_MAX" -> if (parts.size >= 4) {
                        domainMax[0] = parts[1].toFloatOrNull() ?: 1f
                        domainMax[1] = parts[2].toFloatOrNull() ?: 1f
                        domainMax[2] = parts[3].toFloatOrNull() ?: 1f
                    }
                    else -> if (parts.size >= 3) {
                        val r = parts[0].toFloatOrNull()
                        val g = parts[1].toFloatOrNull()
                        val b = parts[2].toFloatOrNull()
                        if (r != null && g != null && b != null) {
                            raw.add(r); raw.add(g); raw.add(b)
                        }
                    }
                }
            }
        }

        val expected = when {
            size3d > 1 -> size3d * size3d * size3d * 3
            size1d > 1 -> size1d * 3
            else -> error("未识别到有效的 LUT_3D_SIZE 或 LUT_1D_SIZE")
        }
        require(raw.size >= expected) {
            "文件内容不完整：预期 ${expected / 3} 组色彩数据，实际仅 ${raw.size / 3} 组"
        }

        val arr = FloatArray(expected) { raw[it] }
        return ParsedCube(size3d, size1d, domainMin, domainMax, arr)
    }
}