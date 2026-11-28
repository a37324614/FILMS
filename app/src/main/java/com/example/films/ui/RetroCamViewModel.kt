package com.example.films.ui
import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import android.net.Uri
import androidx.camera.core.ImageProxy
import androidx.compose.ui.graphics.Color
import com.example.films.camera.RetroCameraController
import com.example.films.data.CubeLutConverter
import com.example.films.data.CustomFilmStore
import com.example.films.data.RetroCamPhotoProcessor
import com.example.films.model.AspectRatioMode
import com.example.films.model.CapturedShot
import com.example.films.model.FilmCategory
import com.example.films.model.FilmSpec
import com.example.films.model.FlashMode
import com.example.films.model.RETRO_FILMS
import com.example.films.model.RetroCamUiState
import com.example.films.camera.RetroCamSoundEngine
import com.example.films.data.ProcessedPhotoResult
import com.example.films.data.RetroCamSettingsStore
import com.example.films.model.RetroCamSettings
import com.example.films.model.FocalLengthPreset
import com.example.films.model.ShootingMode

class RetroCamViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(RetroCamUiState())
    val uiState: StateFlow<RetroCamUiState> = _uiState.asStateFlow()

    private var toastJob: Job? = null
    private val timerOptions = listOf(0, 3, 10)
    private val rollCapacity = 36

    fun selectCategory(category: FilmCategory) {
        _uiState.update { state ->
            val list = state.allFilms
            val currentMatches = category == FilmCategory.ALL || state.currentFilm.category == category
            val newIndex: Int = if (currentMatches) {
                state.selectedFilmIndex.coerceIn(0, list.lastIndex)
            } else {
                list.indexOfFirst { it.category == category }.coerceAtLeast(0)
            }
            state.copy(
                selectedCategory = category,
                selectedFilmIndex = newIndex,
                showStrengthSlider = false
            )
        }
    }

    fun selectFilm(index: Int) {
        if (_uiState.value.settings.shutterSoundEnabled) {
            RetroCamSoundEngine.playDialTick()
        }
        if (index !in _uiState.value.allFilms.indices) return
        _uiState.update { state ->
            if (state.selectedFilmIndex == index) {
                state.copy(showStrengthSlider = !state.showStrengthSlider)
            } else {
                state.copy(selectedFilmIndex = index, showStrengthSlider = false)
            }
        }
    }

    fun setCurrentFilmStrength(strength: Float) {
        val clamped = strength.coerceIn(0f, 1f)
        _uiState.update { state ->
            val id = state.currentFilm.lutId
            state.copy(filmStrengths = state.filmStrengths + (id to clamped))
        }
    }

    fun dismissStrengthSlider() {
        _uiState.update { it.copy(showStrengthSlider = false) }
    }

    fun cycleFlash() {
        val next = _uiState.value.flashMode.next()
        _uiState.update { it.copy(flashMode = next) }
        showToast(next.toastText)
    }

    fun cycleTimer() {
        val curIdx = timerOptions.indexOf(_uiState.value.timerSeconds)
        val next = timerOptions[(curIdx + 1) % timerOptions.size]
        _uiState.update { it.copy(timerSeconds = next) }
        showToast(if (next > 0) "定时 ${next} 秒" else "定时：关")
    }

    fun cycleRatio() {
        _uiState.update { it.copy(ratioMode = it.ratioMode.next()) }
    }

    fun toggleDate() {
        val next = !_uiState.value.showDate
        _uiState.update { it.copy(showDate = next) }
        showToast(if (next) "日期水印：开" else "日期水印：关")
    }

    fun toggleGrid() {
        _uiState.update { it.copy(showGrid = !it.showGrid) }
    }

    fun flipCamera() {
        viewModelScope.launch {
            _uiState.update { it.copy(flipTrigger = it.flipTrigger + 1) }
            delay(250)
            _uiState.update {
                it.copy(
                    isFrontCamera = !it.isFrontCamera,
                    zoomRatio = 1f,
                    manualEv = 0f
                )
            }
        }
    }

    fun shoot(context: Context, controller: RetroCameraController?) {
        if (_uiState.value.settings.shutterSoundEnabled) {
            RetroCamSoundEngine.playShutterAndWind()
        }
        if (_uiState.value.isShooting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isShooting = true) }

            // 1. 定时倒计时
            val timer = _uiState.value.timerSeconds
            for (n in timer downTo 1) {
                _uiState.update { it.copy(countdownValue = n) }
                delay(1000)
            }
            _uiState.update { it.copy(countdownValue = null) }

            val snapshot = _uiState.value
            val timestamp = System.currentTimeMillis()

            // 前置无实体闪光灯时用屏幕白屏补光；后置由 CameraX 硬件 LED 控制
            if (snapshot.isFrontCamera && snapshot.flashMode != FlashMode.OFF) {
                _uiState.update { it.copy(flashTrigger = it.flashTrigger + 1) }
                delay(80)
            }

            if (controller != null) {
                // 2. 触发 CameraX 传感器高清拍照
                _uiState.update { it.copy(blinkTrigger = it.blinkTrigger + 1) }
                controller.capturePhoto(
                    context = context,
                    flashMode = snapshot.flashMode,
                    onCaptured = { imageProxy ->
                        handleCapturedProxy(context.applicationContext, imageProxy)
                    },
                    onError = { err ->
                        Log.e("RetroCam", "拍照失败", err)
                        showToast("拍照失败：${err.localizedMessage ?: "相机未就绪"}")
                        _uiState.update { it.copy(isShooting = false) }
                    }
                )
            } else {
                // 无真机控制器时保持原模拟逻辑
                _uiState.update { it.copy(blinkTrigger = it.blinkTrigger + 1) }
                recordNewShot(
                    CapturedShot(
                        id = timestamp,
                        film = snapshot.currentFilm,
                        ratioMode = snapshot.ratioMode,
                        isFrontCamera = snapshot.isFrontCamera,
                        showDate = snapshot.showDate,
                        timestamp = timestamp
                    )
                )
                delay(250)
                _uiState.update { it.copy(isShooting = false) }
            }
        }
    }
    private fun recordNewShot(shot: CapturedShot) {
        var reloaded = false
        _uiState.update { cur ->
            var nextExp = cur.remainingExposures - 1
            if (nextExp <= 0) {
                nextExp = rollCapacity
                reloaded = true
            }
            cur.copy(
                shots = listOf(shot) + cur.shots,
                remainingExposures = nextExp
            )
        }
        if (reloaded) showToast("一卷拍完啦，已自动换新卷 🎞")
    }
    fun toggleFavorite(shotId: Long) {
        var nowFav = false
        _uiState.update { cur ->
            val updated = cur.shots.map { shot ->
                if (shot.id == shotId) {
                    nowFav = !shot.isFavorite
                    shot.copy(isFavorite = nowFav)
                } else shot
            }
            val updatedViewer = cur.viewerShot?.let { v -> updated.firstOrNull { it.id == v.id } }
            cur.copy(shots = updated, viewerShot = updatedViewer)
        }
        showToast(if (nowFav) "已加入收藏" else "已取消收藏")
    }

    fun deleteShot(context: Context, shotId: Long) {
        val target = _uiState.value.shots.firstOrNull { it.id == shotId } ?: return
        target.savedUri?.let { uri ->
            try {
                context.contentResolver.delete(uri, null, null)
            } catch (_: Exception) { }
        }
        _uiState.update { cur ->
            val remaining = cur.shots.filterNot { it.id == shotId }
            cur.copy(
                shots = remaining,
                viewerShot = remaining.firstOrNull(),
                showAlbum = remaining.isNotEmpty()
            )
        }
        showToast("已从相册删除")
    }

    fun openLatestShot() {
        _uiState.update { state ->
            state.copy(
                showAlbum = true,
                viewerShot = state.shots.firstOrNull(),
                showStrengthSlider = false
            )
        }
    }

    fun closeViewer() {
        _uiState.update { it.copy(showAlbum = false, viewerShot = null) }
    }

    fun startImportPhoto(uri: Uri) {
        _uiState.update {
            it.copy(
                importSourceUri = uri,
                showAlbum = false,
                viewerShot = null,
                showStrengthSlider = false
            )
        }
    }

    fun cancelImportPhoto() {
        _uiState.update { it.copy(importSourceUri = null) }
    }

    fun commitImportPhoto(
        context: Context,
        uri: Uri,
        film: FilmSpec,
        strength: Float,
        ratioMode: AspectRatioMode?,
        showDate: Boolean
    ) {
        if (_uiState.value.isDevelopingImport) return
        val appCtx = context.applicationContext
        _uiState.update { it.copy(isDevelopingImport = true) }
        viewModelScope.launch {
            try {
                val ts = System.currentTimeMillis()
                val res = RetroCamPhotoProcessor.developUriAndSave(
                    context = appCtx,
                    uri = uri,
                    film = film,
                    strength = strength,
                    ratioMode = ratioMode,
                    showDate = showDate,
                    timestamp = ts
                )
                val newShot = CapturedShot(
                    id = ts,
                    film = film,
                    ratioMode = ratioMode ?: AspectRatioMode.R3_4,
                    isFrontCamera = false,
                    showDate = showDate,
                    timestamp = ts,
                    savedUri = res.savedUri,
                    thumbBitmap = res.thumbBitmap
                )
                _uiState.update { state ->
                    state.copy(
                        shots = listOf(newShot) + state.shots,
                        importSourceUri = null,
                        isDevelopingImport = false,
                        showAlbum = true,
                        viewerShot = newShot
                    )
                }
                showToast("旧照冲洗完成，已存系统相册")
            } catch (e: Exception) {
                _uiState.update { it.copy(isDevelopingImport = false) }
                showToast("冲洗失败：${e.message ?: "请重试"}")
            }
        }
    }

    fun showToast(msg: String) {
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            _uiState.update { it.copy(toastMessage = msg) }
            delay(1400)
            _uiState.update { it.copy(toastMessage = null) }
        }
    }

    private var appDataInitialized = false

    fun initAppData(context: Context) {
        if (appDataInitialized) return
        appDataInitialized = true
        val appCtx = context.applicationContext
        val savedSettings = RetroCamSettingsStore.load(appCtx)
        _uiState.update { it.copy(settings = savedSettings) }

        viewModelScope.launch {
            val loadedCustom = CustomFilmStore.loadAll(appCtx)
            if (loadedCustom.isNotEmpty()) {
                _uiState.update { it.copy(customFilms = loadedCustom) }
            }
            val allFilms = RETRO_FILMS + loadedCustom
            val history = RetroCamPhotoProcessor.loadHistoryShots(appCtx, allFilms)
            if (history.isNotEmpty()) {
                _uiState.update { state ->
                    val existingUris = state.shots.mapNotNull { it.savedUri }.toSet()
                    val merged = state.shots + history.filter { it.savedUri !in existingUris }
                    state.copy(shots = merged)
                }
            }
        }
    }

    fun openFilmLibrary() {
        _uiState.update { it.copy(showFilmLibrary = true, showStrengthSlider = false) }
    }

    fun closeFilmLibrary() {
        _uiState.update { it.copy(showFilmLibrary = false) }
    }


    fun selectFilmById(lutId: String) {
        val idx = _uiState.value.allFilms.indexOfFirst { it.lutId == lutId }
        if (idx >= 0) {
            _uiState.update {
                it.copy(
                    selectedCategory = FilmCategory.ALL,
                    selectedFilmIndex = idx,
                    showFilmLibrary = false,
                    showStrengthSlider = false
                )
            }
        }
    }

    fun importCubeFilm(
        context: Context,
        uri: Uri,
        name: String,
        brand: String,
        category: FilmCategory,
        c1: Color,
        c2: Color,
        c3: Color,
        halation: Float,
        bloom: Float,
        grain: Float,
        leak: Float,
        vignette: Float,
        evBias: Float
    ) {
        if (_uiState.value.isImportingLut) return
        val appCtx = context.applicationContext
        _uiState.update { it.copy(isImportingLut = true) }
        viewModelScope.launch {
            try {
                val lutId = "custom_${System.currentTimeMillis()}"
                val savedPath = CubeLutConverter.convertAndSave(appCtx, uri, lutId)
                val newFilm = FilmSpec(
                    lutId = lutId,
                    brand = brand,
                    name = name,
                    iso = 400,
                    category = category,
                    c1 = c1, c2 = c2, c3 = c3,
                    grain = grain,
                    leak = leak,
                    vignette = vignette,
                    halation = halation,
                    bloom = bloom,
                    chromaticAberration = 0.15f,
                    fadeBlack = 0.03f,
                    evBias = evBias,
                    customLutPath = savedPath
                )
                val updatedCustom = _uiState.value.customFilms + newFilm
                CustomFilmStore.saveAll(appCtx, updatedCustom)
                _uiState.update { state ->
                    val newIndex = RETRO_FILMS.size + updatedCustom.lastIndex
                    state.copy(
                        customFilms = updatedCustom,
                        selectedCategory = FilmCategory.ALL,
                        selectedFilmIndex = newIndex,
                        showFilmLibrary = false,
                        isImportingLut = false
                    )
                }
                showToast("已导入胶卷：$name")
            } catch (e: Exception) {
                _uiState.update { it.copy(isImportingLut = false) }
                showToast("导入失败：${e.message ?: "文件格式错误"}")
            }
        }
    }

    fun deleteCustomFilm(context: Context, lutId: String) {
        val appCtx = context.applicationContext
        val target = _uiState.value.customFilms.firstOrNull { it.lutId == lutId } ?: return
        viewModelScope.launch {
            CustomFilmStore.deleteLutFile(target.customLutPath)
            val remaining = _uiState.value.customFilms.filterNot { it.lutId == lutId }
            CustomFilmStore.saveAll(appCtx, remaining)
            _uiState.update { state ->
                val newAll = RETRO_FILMS + remaining
                state.copy(
                    customFilms = remaining,
                    selectedFilmIndex = state.selectedFilmIndex.coerceIn(0, newAll.lastIndex)
                )
            }
            showToast("已删除自定义胶卷")
        }
    }

    fun openSettings() {
        _uiState.update { it.copy(showSettings = true, showStrengthSlider = false) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(showSettings = false) }
    }

    fun updateSettings(context: Context, transform: (RetroCamSettings) -> RetroCamSettings) {
        val updated = transform(_uiState.value.settings)
        RetroCamSettingsStore.save(context.applicationContext, updated)
        _uiState.update { it.copy(settings = updated) }
    }

    fun onPinchZoom(zoomFactor: Float, cameraController: RetroCameraController?) {
        val next = (_uiState.value.zoomRatio * zoomFactor).coerceIn(0.5f, 10f)
        val applied = cameraController?.setZoomRatio(next) ?: next.coerceIn(1f, 8f)
        _uiState.update { it.copy(zoomRatio = applied) }
    }

    fun resetZoom(cameraController: RetroCameraController?) {
        val applied = cameraController?.setZoomRatio(1f) ?: 1f
        _uiState.update { it.copy(zoomRatio = applied) }
    }

    fun adjustManualEv(deltaEv: Float, cameraController: RetroCameraController?) {
        val next = (_uiState.value.manualEv + deltaEv).coerceIn(-2.0f, 2.0f)
        val applied = cameraController?.setManualEv(next) ?: next
        _uiState.update { it.copy(manualEv = applied) }
    }

    fun resetManualEv(cameraController: RetroCameraController?) {
        val applied = cameraController?.setManualEv(0f) ?: 0f
        _uiState.update { it.copy(manualEv = applied) }
    }

    fun selectFocalPreset(preset: FocalLengthPreset, cameraController: RetroCameraController?) {
        val applied = cameraController?.setZoomRatio(preset.zoomRatio) ?: preset.zoomRatio
        if (_uiState.value.settings.shutterSoundEnabled) {
            RetroCamSoundEngine.playDialTick()
        }
        _uiState.update { it.copy(zoomRatio = applied) }
    }

    fun cycleShootingMode() {
        val modes = ShootingMode.entries
        val cur = _uiState.value
        val next = modes[(modes.indexOf(cur.shootingMode) + 1) % modes.size]
        cur.stagedFirstBitmap?.recycle()
        if (cur.settings.shutterSoundEnabled) {
            RetroCamSoundEngine.playDialTick()
        }
        _uiState.update {
            it.copy(
                shootingMode = next,
                stagedFirstBitmap = null,
                showStrengthSlider = false
            )
        }
        val tip = when (next) {
            ShootingMode.NORMAL -> "单张模式"
            ShootingMode.DOUBLE_EXP -> "双重曝光：连拍 2 张融合叠影"
            ShootingMode.HALF_FRAME -> "半格双联：连拍 2 张拼成双联帧"
        }
        showToast(tip)
    }

    fun cancelStagedShot() {
        _uiState.value.stagedFirstBitmap?.recycle()
        _uiState.update { it.copy(stagedFirstBitmap = null) }
        showToast("已取消第 1 帧，可重新构图")
    }

    fun updateDeviceOrientation(
        surfaceRotation: Int,
        uiRotationDeg: Float,
        cameraController: RetroCameraController?
    ) {
        cameraController?.setTargetRotation(surfaceRotation)
        _uiState.update {
            it.copy(
                deviceSurfaceRotation = surfaceRotation,
                uiRotationDeg = uiRotationDeg
            )
        }
    }

    private fun handleCapturedProxy(appCtx: Context, imageProxy: ImageProxy) {
        viewModelScope.launch {
            val snap = _uiState.value
            val ts = System.currentTimeMillis()
            try {
                when (snap.shootingMode) {
                    ShootingMode.NORMAL -> {
                        val res = RetroCamPhotoProcessor.developAndSave(
                            context = appCtx,
                            imageProxy = imageProxy,
                            film = snap.currentFilm,
                            strength = snap.currentStrength,
                            ratioMode = snap.ratioMode,
                            isFrontCamera = snap.isFrontCamera,
                            showDate = snap.showDate,
                            timestamp = ts,
                            settings = snap.settings,
                            targetRatio = snap.ratioMode.outputRatio(snap.isLandscape)
                        )
                        recordNewShot(
                            CapturedShot(
                                id = ts,
                                film = snap.currentFilm,
                                ratioMode = snap.ratioMode,
                                isFrontCamera = snap.isFrontCamera,
                                showDate = snap.showDate,
                                timestamp = ts,
                                savedUri = res.savedUri,
                                thumbBitmap = res.thumbBitmap
                            )
                        )
                        showToast(if (res.savedUri != null) "冲洗完成，已存至相册" else "冲洗完成")
                    }

                    ShootingMode.DOUBLE_EXP -> {
                        val first = snap.stagedFirstBitmap
                        if (first == null) {
                            val raw1 = RetroCamPhotoProcessor.prepareRawFrame(
                                imageProxy = imageProxy,
                                targetRatio = snap.ratioMode.outputRatio(snap.isLandscape),
                                isFrontCamera = snap.isFrontCamera,
                                settings = snap.settings
                            )
                            _uiState.update { it.copy(stagedFirstBitmap = raw1,stagedSurfaceRotation = snap.deviceSurfaceRotation) }
                            showToast("第 1 帧已曝光，请构图拍第 2 帧")
                        } else {
                            val res = RetroCamPhotoProcessor.mergeDoubleExposureAndSave(
                                context = appCtx,
                                firstRaw = first,
                                secondProxy = imageProxy,
                                film = snap.currentFilm,
                                strength = snap.currentStrength,
                                isFrontCamera = snap.isFrontCamera,
                                showDate = snap.showDate,
                                timestamp = ts,
                                settings = snap.settings
                            )
                            first.recycle()
                            _uiState.update { it.copy(stagedFirstBitmap = null) }
                            recordNewShot(
                                CapturedShot(
                                    id = ts,
                                    film = snap.currentFilm,
                                    ratioMode = snap.ratioMode,
                                    isFrontCamera = snap.isFrontCamera,
                                    showDate = snap.showDate,
                                    timestamp = ts,
                                    savedUri = res.savedUri,
                                    thumbBitmap = res.thumbBitmap
                                )
                            )
                            showToast("双重曝光冲洗完成")
                        }
                    }

                    ShootingMode.HALF_FRAME -> {
                        val first = snap.stagedFirstBitmap
                        if (first == null) {
                            val left = RetroCamPhotoProcessor.developHalfFrameSingle(
                                context = appCtx,
                                imageProxy = imageProxy,
                                film = snap.currentFilm,
                                strength = snap.currentStrength,
                                isFrontCamera = snap.isFrontCamera,
                                settings = snap.settings,
                                targetRatio = if (snap.isLandscape) 4f / 3f else 3f / 4f
                            )
                            _uiState.update { it.copy(stagedFirstBitmap = left,stagedSurfaceRotation = snap.deviceSurfaceRotation) }
                            showToast("左格已拍好（1/2），拍右格拼合双联")
                        } else {
                            val res = RetroCamPhotoProcessor.mergeHalfFrameAndSave(
                                context = appCtx,
                                leftDeveloped = first,
                                secondProxy = imageProxy,
                                film = snap.currentFilm,
                                strength = snap.currentStrength,
                                isFrontCamera = snap.isFrontCamera,
                                showDate = snap.showDate,
                                timestamp = ts,
                                settings = snap.settings
                            )
                            first.recycle()
                            _uiState.update { it.copy(stagedFirstBitmap = null) }
                            recordNewShot(
                                CapturedShot(
                                    id = ts,
                                    film = snap.currentFilm,
                                    ratioMode = AspectRatioMode.R4_3,
                                    isFrontCamera = snap.isFrontCamera,
                                    showDate = snap.showDate,
                                    timestamp = ts,
                                    savedUri = res.savedUri,
                                    thumbBitmap = res.thumbBitmap
                                )
                            )
                            showToast("半格双联冲洗完成")
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("RetroCam", "胶片冲洗失败", e)
                showToast("冲洗失败：${e.localizedMessage ?: "未知错误"}")
            } finally {
                _uiState.update { it.copy(isShooting = false) }
            }
        }
    }
}