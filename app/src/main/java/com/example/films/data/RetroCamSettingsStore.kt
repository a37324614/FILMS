package com.example.films.data

import android.content.Context
import com.example.films.model.DateYearMode
import com.example.films.model.PolaroidFrameMode
import com.example.films.model.RetroCamSettings

object RetroCamSettingsStore {
    private const val PREFS_NAME = "retrocam_settings_prefs"

    fun load(context: Context): RetroCamSettings {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val yearMode = runCatching {
            DateYearMode.valueOf(p.getString("date_year_mode", DateYearMode.REAL.name)!!)
        }.getOrDefault(DateYearMode.REAL)

        val polaroidMode = runCatching {
            PolaroidFrameMode.valueOf(p.getString("polaroid_mode", PolaroidFrameMode.FOLLOW_FILM.name)!!)
        }.getOrDefault(PolaroidFrameMode.FOLLOW_FILM)

        return RetroCamSettings(
            shutterSoundEnabled = p.getBoolean("shutter_sound", true),
            hapticEnabled = p.getBoolean("haptic", true),
            dateYearMode = yearMode,
            customDateYear = p.getInt("custom_year", 1998).coerceIn(1970, 2099),
            polaroidFrameMode = polaroidMode,
            mirrorFrontCamera = p.getBoolean("mirror_front", true),
            volumeKeyShutter = p.getBoolean("volume_key_shutter", true),
            showSpiritLevel = p.getBoolean("show_spirit_level", true)
        )
    }

    fun save(context: Context, settings: RetroCamSettings) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("shutter_sound", settings.shutterSoundEnabled)
            .putBoolean("haptic", settings.hapticEnabled)
            .putString("date_year_mode", settings.dateYearMode.name)
            .putInt("custom_year", settings.customDateYear)
            .putString("polaroid_mode", settings.polaroidFrameMode.name)
            .putBoolean("mirror_front", settings.mirrorFrontCamera)
            .putBoolean("volume_key_shutter", settings.volumeKeyShutter)
            .putBoolean("show_spirit_level", settings.showSpiritLevel)
            .apply()
    }
}