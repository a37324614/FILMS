package com.example.films.data

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.example.films.model.FilmCategory
import com.example.films.model.FilmSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object CustomFilmStore {
    private const val FILE_NAME = "custom_films.json"

    suspend fun loadAll(context: Context): List<FilmSpec> = withContext(Dispatchers.IO) {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return@withContext emptyList()
        try {
            val arr = JSONArray(file.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val lutPath = o.optString("customLutPath", "")
                    if (lutPath.isBlank() || !File(lutPath).exists()) continue
                    val cat = runCatching { FilmCategory.valueOf(o.optString("category", "CREATIVE")) }
                        .getOrDefault(FilmCategory.CREATIVE)
                    add(
                        FilmSpec(
                            lutId = o.getString("lutId"),
                            brand = o.optString("brand", "CUSTOM"),
                            name = o.getString("name"),
                            iso = o.optInt("iso", 400),
                            category = cat,
                            c1 = Color(o.optInt("c1", 0xFF1F1F23.toInt())),
                            c2 = Color(o.optInt("c2", 0xFFFF8A2A.toInt())),
                            c3 = Color(o.optInt("c3", 0xFFF2F0EA.toInt())),
                            grain = o.optDouble("grain", 0.20).toFloat(),
                            leak = o.optDouble("leak", 0.10).toFloat(),
                            vignette = o.optDouble("vignette", 0.30).toFloat(),
                            isPolaroidFrame = o.optBoolean("isPolaroidFrame", false),
                            halation = o.optDouble("halation", 0.20).toFloat(),
                            bloom = o.optDouble("bloom", 0.20).toFloat(),
                            chromaticAberration = o.optDouble("ca", 0.15).toFloat(),
                            fadeBlack = o.optDouble("fadeBlack", 0.03).toFloat(),
                            evBias = o.optDouble("evBias", -0.2).toFloat(),
                            customLutPath = lutPath
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun saveAll(context: Context, films: List<FilmSpec>) = withContext(Dispatchers.IO) {
        val arr = JSONArray()
        films.forEach { f ->
            arr.put(
                JSONObject().apply {
                    put("lutId", f.lutId)
                    put("brand", f.brand)
                    put("name", f.name)
                    put("iso", f.iso)
                    put("category", f.category.name)
                    put("c1", f.c1.toArgb())
                    put("c2", f.c2.toArgb())
                    put("c3", f.c3.toArgb())
                    put("grain", f.grain.toDouble())
                    put("leak", f.leak.toDouble())
                    put("vignette", f.vignette.toDouble())
                    put("isPolaroidFrame", f.isPolaroidFrame)
                    put("halation", f.halation.toDouble())
                    put("bloom", f.bloom.toDouble())
                    put("ca", f.chromaticAberration.toDouble())
                    put("fadeBlack", f.fadeBlack.toDouble())
                    put("evBias", f.evBias.toDouble())
                    put("customLutPath", f.customLutPath ?: "")
                }
            )
        }
        File(context.filesDir, FILE_NAME).writeText(arr.toString())
    }

    suspend fun deleteLutFile(path: String?) = withContext(Dispatchers.IO) {
        if (!path.isNullOrBlank()) {
            runCatching { File(path).delete() }
        }
    }
}