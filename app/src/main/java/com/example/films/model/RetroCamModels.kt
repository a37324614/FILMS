package com.example.films.model

import android.graphics.Bitmap
import android.net.Uri
import android.view.Surface
import androidx.compose.ui.graphics.Color
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class FilmCategory(val label: String) {
    ALL("全部"),
    NEG("负片"),
    SLIDE("反转片"),
    BW("黑白"),
    INSTANT("拍立得"),
    CREATIVE("创意")
}

enum class FlashMode(val toastText: String) {
    OFF("闪光灯：关"),
    ON("闪光灯：开"),
    AUTO("闪光灯：自动");

    fun next(): FlashMode = entries[(ordinal + 1) % entries.size]
}

enum class AspectRatioMode(val label: String, val ratio: Float) {
    R3_4("3:4", 3f / 4f),
    R1_1("1:1", 1f),
    R9_16("9:16", 9f / 16f),
    R4_3("4:3", 4f / 3f),
    XPAN("XPAN", 65f / 24f);

    fun next(): AspectRatioMode = entries[(ordinal + 1) % entries.size]

    fun outputRatio(isLandscape: Boolean): Float = when {
        this == XPAN -> ratio
        isLandscape -> 1f / ratio
        else -> ratio
    }

    fun viewfinderRatio(isLandscape: Boolean): Float = when {
        this == XPAN && isLandscape -> 1f / ratio
        else -> ratio
    }
}

data class FilmSpec(
    val lutId: String,
    val brand: String,
    val name: String,
    val iso: Int,
    val category: FilmCategory,
    val c1: Color,
    val c2: Color,
    val c3: Color,
    val grain: Float,
    val leak: Float,
    val vignette: Float,
    val isPack: Boolean = false,
    val isPolaroidFrame: Boolean = false,
    val shutterColor: Color? = null,
    // ===== 光学与曝光配方 =====
    val halation: Float = 0.15f,
    val bloom: Float = 0.20f,
    val chromaticAberration: Float = 0.15f,
    val fadeBlack: Float = 0.03f,
    val evBias: Float = -0.3f,
    val customLutPath: String? = null
) {
    val activeShutterColor: Color get() = shutterColor ?: c2
}

data class CapturedShot(
    val id: Long = System.currentTimeMillis(),
    val film: FilmSpec,
    val ratioMode: AspectRatioMode,
    val isFrontCamera: Boolean,
    val showDate: Boolean,
    val timestamp: Long = System.currentTimeMillis(),
    val savedUri: Uri? = null,
    val thumbBitmap: Bitmap? = null,
    val isFavorite: Boolean = false
) {
    fun formattedTime(): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
    fun formattedDateStamp(): String = SimpleDateFormat("''yy MM dd", Locale.getDefault()).format(Date(timestamp))
}

data class RetroCamUiState(
    val selectedFilmIndex: Int = 0,
    val selectedCategory: FilmCategory = FilmCategory.ALL,
    val flashMode: FlashMode = FlashMode.OFF,
    val timerSeconds: Int = 0,
    val ratioMode: AspectRatioMode = AspectRatioMode.R3_4,
    val showDate: Boolean = false,
    val showGrid: Boolean = false,
    val isFrontCamera: Boolean = false,
    val remainingExposures: Int = 36,
    val shots: List<CapturedShot> = emptyList(),
    val isShooting: Boolean = false,
    val countdownValue: Int? = null,
    val flashTrigger: Int = 0,
    val blinkTrigger: Int = 0,
    val flipTrigger: Int = 0,
    val viewerShot: CapturedShot? = null,
    val toastMessage: String? = null,
    val filmStrengths: Map<String, Float> = emptyMap(),
    val showStrengthSlider: Boolean = false,
    val showFilmDrawer: Boolean = false,
    val customFilms: List<FilmSpec> = emptyList(),
    val showFilmLibrary: Boolean = false,
    val isImportingLut: Boolean = false,
    val showAlbum: Boolean = false,
    val importSourceUri: Uri? = null,
    val isDevelopingImport: Boolean = false,
    val settings: RetroCamSettings = RetroCamSettings(),
    val showSettings: Boolean = false,
    val zoomRatio: Float = 1f,
    val minZoomRatio: Float = 1f,
    val maxZoomRatio: Float = 8f,
    val manualEv: Float = 0f,
    val isAeAfLocked: Boolean = false,
    val pendingDevelopCount: Int = 0,
    val shootingMode: ShootingMode = ShootingMode.NORMAL,
    val stagedFirstBitmap: Bitmap? = null,
    val deviceSurfaceRotation: Int = Surface.ROTATION_0,
    val uiRotationDeg: Float = 0f,
    val stagedSurfaceRotation: Int = Surface.ROTATION_0
) {
    val isLandscape: Boolean
        get() = deviceSurfaceRotation == Surface.ROTATION_90 ||
            deviceSurfaceRotation == Surface.ROTATION_270
    val allFilms: List<FilmSpec> get() = RETRO_FILMS + customFilms
    val currentFilm: FilmSpec get() = allFilms[selectedFilmIndex.coerceIn(allFilms.indices)]
    val currentStrength: Float get() = filmStrengths[currentFilm.lutId] ?: 1f
}

enum class DateYearMode(val label: String) {
    REAL("真实"),
    Y1998("'98"),
    Y1994("'94"),
    Y1988("'88"),
    CUSTOM("自定义")
}

enum class PolaroidFrameMode(val label: String) {
    FOLLOW_FILM("跟随胶卷"),
    ALWAYS_ON("全部开启"),
    ALWAYS_OFF("全部关闭")
}

data class RetroCamSettings(
    val shutterSoundEnabled: Boolean = true,
    val hapticEnabled: Boolean = true,
    val dateYearMode: DateYearMode = DateYearMode.REAL,
    val customDateYear: Int = 1998,
    val polaroidFrameMode: PolaroidFrameMode = PolaroidFrameMode.FOLLOW_FILM,
    val mirrorFrontCamera: Boolean = true,
    val volumeKeyShutter: Boolean = true,
    val showSpiritLevel: Boolean = true
) {
    fun effectiveYear(timestamp: Long): Int {
        return when (dateYearMode) {
            DateYearMode.REAL -> Calendar.getInstance().apply { timeInMillis = timestamp }.get(Calendar.YEAR)
            DateYearMode.Y1998 -> 1998
            DateYearMode.Y1994 -> 1994
            DateYearMode.Y1988 -> 1988
            DateYearMode.CUSTOM -> customDateYear.coerceIn(1970, 2099)
        }
    }

    /** 统一格式化橙色复古液晶日期，例如 '98 11 27 */
    fun formatDateStamp(timestamp: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        val yy = effectiveYear(timestamp) % 100
        val mm = cal.get(Calendar.MONTH) + 1
        val dd = cal.get(Calendar.DAY_OF_MONTH)
        return String.format(Locale.US, "'%02d %02d %02d", yy, mm, dd)
    }

    /** 判断当前胶卷是否应套用拍立得相纸白边 */
    fun shouldUsePolaroidFrame(film: FilmSpec): Boolean {
        return when (polaroidFrameMode) {
            PolaroidFrameMode.FOLLOW_FILM -> film.isPolaroidFrame
            PolaroidFrameMode.ALWAYS_ON -> true
            PolaroidFrameMode.ALWAYS_OFF -> false
        }
    }
}

/** 经典 35mm 全画幅等效焦段快捷刻度（以主流手机 24mm 主摄为 1.0x 基准） */
enum class FocalLengthPreset(val mm: Int, val zoomRatio: Float) {
    MM_24(24, 1.00f),
    MM_28(28, 1.17f),
    MM_35(35, 1.46f),
    MM_50(50, 2.08f),
    MM_85(85, 3.54f)
}

enum class ShootingMode(val label: String, val badge: String) {
    NORMAL("单张", "1X"),
    DOUBLE_EXP("双曝", "2X"),
    HALF_FRAME("半格", "1/2")
}

val RETRO_FILMS = listOf(
    FilmSpec(
        "gr_positive", "RICOH", "GR POSITIVE", 100, FilmCategory.SLIDE,
        Color(0xFF1C1D20), Color(0xFF1E5AA8), Color(0xFFFFFFFF),
        grain = .10f, leak = 0f, vignette = .35f,
        halation = .03f, bloom = .08f, chromaticAberration = .04f, fadeBlack = .00f, evBias = -0.4f
    ),
    FilmSpec(
        "gr_negative", "RICOH", "GR NEGATIVE", 200, FilmCategory.NEG,
        Color(0xFF232528), Color(0xFF6EA3B0), Color(0xFF14181A),
        grain = .15f, leak = 0f, vignette = .20f,
        halation = .00f, bloom = .15f, chromaticAberration = .05f, fadeBlack = .02f, evBias = 0.0f
    ),
    FilmSpec(
        "gr_hibw", "RICOH", "GR HI-BW", 400, FilmCategory.BW,
        Color(0xFF101012), Color(0xFFEBEBEB), Color(0xFF101012),
        grain = .45f, leak = 0f, vignette = .55f,
        shutterColor = Color(0xFFEEEEEE),
        halation = .00f, bloom = .05f, chromaticAberration = .04f, fadeBlack = .00f, evBias = -0.5f
    ),
    FilmSpec(
        "portra400", "KODAK", "PORTRA 400", 400, FilmCategory.NEG,
        Color(0xFFF2EDE2), Color(0xFFE8742A), Color(0xFFE8742A),
        grain = .25f, leak = .15f, vignette = .35f,
        halation = .18f, bloom = .28f, chromaticAberration = .15f, fadeBlack = .04f, evBias = -0.2f
    ),
    FilmSpec(
        "ektar100", "KODAK", "EKTAR 100", 100, FilmCategory.NEG,
        Color(0xFFFFCF1F), Color(0xFFE2231A), Color(0xFFFFFFFF),
        grain = .10f, leak = .10f, vignette = .35f,
        halation = .22f, bloom = .14f, chromaticAberration = .10f, fadeBlack = .01f, evBias = -0.4f
    ),
    FilmSpec(
        "superia400", "FUJIFILM", "SUPERIA 400", 400, FilmCategory.NEG,
        Color(0xFF0A7D3B), Color(0xFFF2F2F2), Color(0xFF0A7D3B),
        grain = .30f, leak = .15f, vignette = .40f,
        halation = .28f, bloom = .24f, chromaticAberration = .25f, fadeBlack = .05f, evBias = -0.3f
    ),
    FilmSpec(
        "pro400h", "FUJIFILM", "PRO 400H", 400, FilmCategory.NEG,
        Color(0xFFE7F1EC), Color(0xFF3FA37F), Color(0xFF3FA37F),
        grain = .20f, leak = .10f, vignette = .30f,
        halation = .10f, bloom = .36f, chromaticAberration = .12f, fadeBlack = .06f, evBias = +0.3f
    ),
    FilmSpec(
        "vista200", "AGFA", "VISTA 200", 200, FilmCategory.NEG,
        Color(0xFFD4202B), Color(0xFFF5F5F5), Color(0xFFD4202B),
        grain = .30f, leak = .35f, vignette = .45f,
        halation = .38f, bloom = .30f, chromaticAberration = .35f, fadeBlack = .05f, evBias = -0.3f
    ),
    FilmSpec(
        "kodachrome64", "KODAK", "KODACHROME 64", 64, FilmCategory.SLIDE,
        Color(0xFFFFCC00), Color(0xFFC8102E), Color(0xFFFFFFFF),
        grain = .15f, leak = .05f, vignette = .45f,
        halation = .22f, bloom = .15f, chromaticAberration = .15f, fadeBlack = .00f, evBias = -0.5f
    ),
    FilmSpec(
        "velvia50", "FUJIFILM", "VELVIA 50", 50, FilmCategory.SLIDE,
        Color(0xFF2A2A2E), Color(0xFFD6336C), Color(0xFFFFFFFF),
        grain = .10f, leak = 0f, vignette = .40f,
        halation = .12f, bloom = .10f, chromaticAberration = .08f, fadeBlack = .00f, evBias = -0.6f
    ),
    FilmSpec(
        "hp5", "ILFORD", "HP5 PLUS", 400, FilmCategory.BW,
        Color(0xFF141414), Color(0xFFF2F2F2), Color(0xFF141414),
        grain = .50f, leak = 0f, vignette = .50f,
        shutterColor = Color(0xFFEEEEEE),
        halation = .00f, bloom = .22f, chromaticAberration = .15f, fadeBlack = .05f, evBias = -0.2f
    ),
    FilmSpec(
        "trix400", "KODAK", "TRI-X 400", 400, FilmCategory.BW,
        Color(0xFFFFCC00), Color(0xFF141414), Color(0xFFFFCC00),
        grain = .45f, leak = 0f, vignette = .55f,
        shutterColor = Color(0xFFEEEEEE),
        halation = .00f, bloom = .25f, chromaticAberration = .20f, fadeBlack = .02f, evBias = -0.4f
    ),
    FilmSpec(
        "polaroid669", "POLAROID", "669", 80, FilmCategory.INSTANT,
        Color(0xFF1D1D1D), Color(0xFFF2F2F2), Color(0xFF1D1D1D),
        grain = .20f, leak = .15f, vignette = .35f,
        isPack = true, isPolaroidFrame = true, shutterColor = Color(0xFFE85A4F),
        halation = .20f, bloom = .42f, chromaticAberration = .40f, fadeBlack = .08f, evBias = 0.0f
    ),
    FilmSpec(
        "xpro200", "LOMO", "X-PRO 200", 200, FilmCategory.CREATIVE,
        Color(0xFF151515), Color(0xFF00A6D6), Color(0xFFFFFFFF),
        grain = .30f, leak = .30f, vignette = .55f,
        halation = .48f, bloom = .32f, chromaticAberration = .55f, fadeBlack = .03f, evBias = -0.3f
    ),
    FilmSpec(
        "redscale100", "LOMO", "REDSCALE 100", 100, FilmCategory.CREATIVE,
        Color(0xFF7A0D0D), Color(0xFFFF5A1F), Color(0xFFFFFFFF),
        grain = .35f, leak = .40f, vignette = .55f,
        halation = .65f, bloom = .36f, chromaticAberration = .45f, fadeBlack = .04f, evBias = -0.4f
    )
)
