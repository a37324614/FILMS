package com.example.films.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.camera.core.ImageProxy
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.films.camera.RetroCamSoundEngine
import com.example.films.camera.RetroCameraController
import com.example.films.data.CubeLutConverter
import com.example.films.data.CustomFilmStore
import com.example.films.data.RawCapturedFrame
import com.example.films.data.RetroCamPhotoProcessor
import com.example.films.data.RetroCamSettingsStore
import com.example.films.model.AspectRatioMode
import com.example.films.model.CapturedShot
import com.example.films.model.FilmCategory
import com.example.films.model.FilmSpec
import com.example.films.model.FlashMode
import com.example.films.model.FocalLengthPreset
import com.example.films.model.RETRO_FILMS
import com.example.films.model.RetroCamSettings
import com.example.films.model.RetroCamUiState
import com.example.films.model.ShootingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class RetroCamViewModel : ViewModel() {

    private sealed class DevelopQueueTask {
        data class NormalShot(
            val appCtx: Context,
            val rawFrame: RawCapturedFrame,
            val snap: RetroCamUiState,
            val ts: Long
        ) : DevelopQueueTask()

        data class DoubleExpSecond(
            val appCtx: Context,
            val firstRaw: Bitmap,
            val secondRawFrame: RawCapturedFrame,
            val snap: RetroCamUiState,
            val ts: Long
        ) : DevelopQueueTask()

        data class HalfFrameSecond(
            val appCtx: Context,
            val leftDeveloped: Bitmap,
            val secondRawFrame: RawCapturedFrame,
            val snap: RetroCamUiState,
            val ts: Long
        ) : DevelopQueueTask()
    }

    private val _uiState = MutableStateFlow(RetroCamUiState())
    val uiState: StateFlow<RetroCamUiState> = _uiState.asStateFlow()

    private var appContext: Context? = null
    private var toastJob: Job? = null
    private val timerOptions = listOf(0, 3, 10)
    private val rollCapacity = 36

    // 后台串行异步冲洗队列：快门不等 EGL/存盘即可连拍，同时保证离屏渲染与内存安全
    private val developChannel = Channel<DevelopQueueTask>(Channel.UNLIMITED)

    init {
        startDevelopWorker()
    }

    private fun startDevelopWorker() {
        viewModelScope.launch {
            for (task in developChannel) {
                try {
                    when (task) {
                        is DevelopQueueTask.NormalShot -> {
                            val res = RetroCamPhotoProcessor.developRawAndSave(
                                context = task.appCtx,
                                rawFrame = task.rawFrame,
                                film = task.snap.currentFilm,
                                strength = task.snap.currentStrength,
                                ratioMode = task.snap.ratioMode,
                                isFrontCamera = task.snap.isFrontCamera,
                                showDate = task.snap.showDate,
                                timestamp = task.ts,
                                settings = task.snap.settings,
                                targetRatio = task.snap.ratioMode.outputRatio(task.snap.isLandscape)
                            )
                            recordNewShot(
                                CapturedShot(
                                    id = task.ts,
                                    film = task.snap.currentFilm,
                                    ratioMode = task.snap.ratioMode,
                                    isFrontCamera = task.snap.isFrontCamera,
                                    showDate = task.snap.showDate,
                                    timestamp = task.ts,
                                    savedUri = res.savedUri,
                                    thumbBitmap = res.thumbBitmap
                                )
                            )
                        }

                        is DevelopQueueTask.DoubleExpSecond -> {
                            try {
                                val res = RetroCamPhotoProcessor.mergeDoubleExposureRawAndSave(
                                    context = task.appCtx,
                                    firstRaw = task.firstRaw,
                                    secondRawFrame = task.secondRawFrame,
                                    film = task.snap.currentFilm,
                                    strength = task.snap.currentStrength,
                                    ratioLabel = task.snap.ratioMode.label,
                                    isFrontCamera = task.snap.isFrontCamera,
                                    showDate = task.snap.showDate,
                                    timestamp = task.ts,
                                    settings = task.snap.settings
                                )
                                recordNewShot(
                                    CapturedShot(
                                        id = task.ts,
                                        film = task.snap.currentFilm,
                                        ratioMode = task.snap.ratioMode,
                                        isFrontCamera = task.snap.isFrontCamera,
                                        showDate = task.snap.showDate,
                                        timestamp = task.ts,
                                        savedUri = res.savedUri,
                                        thumbBitmap = res.thumbBitmap
                                    )
                                )
                                showToast("双重曝光冲洗完成")
                            } finally {
                                if (!task.firstRaw.isRecycled) task.firstRaw.recycle()
                            }
                        }

                        is DevelopQueueTask.HalfFrameSecond -> {
                            try {
                                val res = RetroCamPhotoProcessor.mergeHalfFrameRawAndSave(
                                    context = task.appCtx,
                                    leftDeveloped = task.leftDeveloped,
                                    secondRawFrame = task.secondRawFrame,
                                    film = task.snap.currentFilm,
                                    strength = task.snap.currentStrength,
                                    isFrontCamera = task.snap.isFrontCamera,
                                    showDate = task.snap.showDate,
                                    timestamp = task.ts,
                                    settings = task.snap.settings
                                )
                                recordNewShot(
                                    CapturedShot(
                                        id = task.ts,
                                        film = task.snap.currentFilm,
                                        ratioMode = AspectRatioMode.R4_3,
                                        isFrontCamera = task.snap.isFrontCamera,
                                        showDate = task.snap.showDate,
                                        timestamp = task.ts,
                                        savedUri = res.savedUri,
                                        thumbBitmap = res.thumbBitmap
                                    )
                                )
                                showToast("半格双联冲洗完成")
                            } finally {
                                if (!task.leftDeveloped.isRecycled) task.leftDeveloped.recycle()
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("RetroCam", "后台胶片冲洗失败", e)
                    showToast("冲洗失败：${e.localizedMessage ?: "未知错误"}")
                } finally {
                    _uiState.update { it.copy(pendingDevelopCount = (it.pendingDevelopCount - 1).coerceAtLeast(0)) }
                }
            }
        }
    }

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
        persistSession()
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
        persistSession()
    }

    /** 胶卷条滑动停稳自动切换：不弹出影响度滑块 */
    fun selectFilmFromScroll(index: Int) {
        val cur = _uiState.value
        if (index !in cur.allFilms.indices || index == cur.selectedFilmIndex) return
        if (cur.settings.shutterSoundEnabled) {
            RetroCamSoundEngine.playDialTick()
        }
        _uiState.update { it.copy(selectedFilmIndex = index, showStrengthSlider = false) }
        persistSession()
    }

    fun setCurrentFilmStrength(strength: Float) {
        val clamped = strength.coerceIn(0f, 1f)
        _uiState.update { state ->
            val id = state.currentFilm.lutId
            state.copy(filmStrengths = state.filmStrengths + (id to clamped))
        }
        persistSession()
    }

    fun dismissStrengthSlider() {
        _uiState.update { it.copy(showStrengthSlider = false) }
    }

    fun toggleFilmDrawer() {
        _uiState.update { cur ->
            val next = !cur.showFilmDrawer
            cur.copy(
                showFilmDrawer = next,
                showStrengthSlider = if (next) cur.showStrengthSlider else false
            )
        }
    }

    fun openFilmDrawer() {
        _uiState.update { it.copy(showFilmDrawer = true) }
    }

    fun closeFilmDrawer() {
        _uiState.update { it.copy(showFilmDrawer = false, showStrengthSlider = false) }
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
        persistSession()
    }

    fun toggleDate() {
        val next = !_uiState.value.showDate
        _uiState.update { it.copy(showDate = next) }
        persistSession()
        showToast(if (next) "日期水印：开" else "日期水印：关")
    }

    fun toggleGrid() {
        _uiState.update { it.copy(showGrid = !it.showGrid) }
        persistSession()
    }

    fun flipCamera() {
        viewModelScope.launch {
            _uiState.update { it.copy(flipTrigger = it.flipTrigger + 1) }
            delay(250)
            _uiState.update {
                it.copy(
                    isFrontCamera = !it.isFrontCamera,
                    zoomRatio = 1f,
                    minZoomRatio = 1f,
                    maxZoomRatio = 8f,
                    manualEv = 0f,
                    isAeAfLocked = false
                )
            }
        }
    }

    fun shoot(context: Context, controller: RetroCameraController?) {
        val curState = _uiState.value
        if (curState.isShooting) return
        if (curState.pendingDevelopCount >= 4) {
            showToast("后台正在冲洗，请稍候")
            return
        }
        val appCtx = context.applicationContext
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

            if (snapshot.settings.shutterSoundEnabled) {
                RetroCamSoundEngine.playShutterAndWind()
            }

            if (snapshot.isFrontCamera && snapshot.flashMode != FlashMode.OFF) {
                _uiState.update { it.copy(flashTrigger = it.flashTrigger + 1) }
                delay(80)
            }

            if (controller != null) {
                _uiState.update { it.copy(blinkTrigger = it.blinkTrigger + 1) }
                controller.capturePhoto(
                    context = context,
                    flashMode = snapshot.flashMode,
                    onCaptured = { imageProxy ->
                        handleCapturedProxy(appCtx, imageProxy, snapshot, timestamp)
                    },
                    onError = { err ->
                        Log.e("RetroCam", "拍照失败", err)
                        showToast("拍照失败：${err.localizedMessage ?: "相机未就绪"}")
                        _uiState.update { it.copy(isShooting = false) }
                    }
                )
            } else {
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
                delay(200)
                _uiState.update { it.copy(isShooting = false) }
            }
        }
    }

    private fun handleCapturedProxy(
        appCtx: Context,
        imageProxy: ImageProxy,
        snap: RetroCamUiState,
        ts: Long
    ) {
        viewModelScope.launch {
            try {
                // 立即抽出 JPEG 字节并关闭 ImageProxy，避免阻塞 CameraX 缓冲池
                val rawFrame = withContext(Dispatchers.Default) {
                    RetroCamPhotoProcessor.extractRawFrame(imageProxy)
                }

                when (snap.shootingMode) {
                    ShootingMode.NORMAL -> {
                        _uiState.update {
                            it.copy(
                                isShooting = false,
                                pendingDevelopCount = it.pendingDevelopCount + 1
                            )
                        }
                        developChannel.trySend(
                            DevelopQueueTask.NormalShot(
                                appCtx = appCtx,
                                rawFrame = rawFrame,
                                snap = snap,
                                ts = ts
                            )
                        )
                    }

                    ShootingMode.DOUBLE_EXP -> {
                        val first = _uiState.value.stagedFirstBitmap
                        if (first == null) {
                            val raw1 = RetroCamPhotoProcessor.prepareRawBitmap(
                                rawFrame = rawFrame,
                                targetRatio = snap.ratioMode.outputRatio(snap.isLandscape),
                                isFrontCamera = snap.isFrontCamera,
                                settings = snap.settings
                            )
                            _uiState.update {
                                it.copy(
                                    stagedFirstBitmap = raw1,
                                    stagedSurfaceRotation = snap.deviceSurfaceRotation,
                                    isShooting = false
                                )
                            }
                            showToast("第 1 帧已曝光，请构图拍第 2 帧")
                        } else {
                            _uiState.update {
                                it.copy(
                                    stagedFirstBitmap = null,
                                    isShooting = false,
                                    pendingDevelopCount = it.pendingDevelopCount + 1
                                )
                            }
                            developChannel.trySend(
                                DevelopQueueTask.DoubleExpSecond(
                                    appCtx = appCtx,
                                    firstRaw = first,
                                    secondRawFrame = rawFrame,
                                    snap = snap,
                                    ts = ts
                                )
                            )
                        }
                    }

                    ShootingMode.HALF_FRAME -> {
                        val first = _uiState.value.stagedFirstBitmap
                        if (first == null) {
                            val left = RetroCamPhotoProcessor.developHalfFrameRawSingle(
                                context = appCtx,
                                rawFrame = rawFrame,
                                film = snap.currentFilm,
                                strength = snap.currentStrength,
                                isFrontCamera = snap.isFrontCamera,
                                targetRatio = if (snap.isLandscape) 4f / 3f else 3f / 4f,
                                settings = snap.settings
                            )
                            _uiState.update {
                                it.copy(
                                    stagedFirstBitmap = left,
                                    stagedSurfaceRotation = snap.deviceSurfaceRotation,
                                    isShooting = false
                                )
                            }
                            showToast("左格已拍好（1/2），拍右格拼合双联")
                        } else {
                            _uiState.update {
                                it.copy(
                                    stagedFirstBitmap = null,
                                    isShooting = false,
                                    pendingDevelopCount = it.pendingDevelopCount + 1
                                )
                            }
                            developChannel.trySend(
                                DevelopQueueTask.HalfFrameSecond(
                                    appCtx = appCtx,
                                    leftDeveloped = first,
                                    secondRawFrame = rawFrame,
                                    snap = snap,
                                    ts = ts
                                )
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("RetroCam", "快门帧处理失败", e)
                showToast("拍照处理失败：${e.localizedMessage ?: "未知错误"}")
                _uiState.update { it.copy(isShooting = false) }
            }
        }
    }

    private fun recordNewShot(shot: CapturedShot) {
        _uiState.update { cur ->
            var nextExp = cur.remainingExposures - 1
            if (nextExp <= 0) nextExp = rollCapacity
            cur.copy(
                shots = listOf(shot) + cur.shots,
                remainingExposures = nextExp
            )
        }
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
                showStrengthSlider = false,
                showFilmDrawer = false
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
                showStrengthSlider = false,
                showFilmDrawer = false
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
        val currentSettings = _uiState.value.settings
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
                    timestamp = ts,
                    settings = currentSettings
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
        appContext = appCtx

        val savedSettings = RetroCamSettingsStore.load(appCtx)
        val session = loadSession(appCtx)

        val builtinIdx = session.lastFilmId?.let { id ->
            RETRO_FILMS.indexOfFirst { it.lutId == id }.takeIf { it >= 0 }
        } ?: 0

        _uiState.update {
            it.copy(
                settings = savedSettings,
                selectedFilmIndex = builtinIdx,
                selectedCategory = session.category,
                ratioMode = session.ratioMode,
                showGrid = session.showGrid,
                showDate = session.showDate,
                filmStrengths = session.strengths
            )
        }

        viewModelScope.launch {
            val loadedCustom = CustomFilmStore.loadAll(appCtx)
            val allFilms = RETRO_FILMS + loadedCustom
            val restoredIdx = session.lastFilmId?.let { id ->
                allFilms.indexOfFirst { it.lutId == id }.takeIf { it >= 0 }
            }

            _uiState.update { cur ->
                val targetIdx = (restoredIdx ?: cur.selectedFilmIndex).coerceIn(0, allFilms.lastIndex)
                cur.copy(
                    customFilms = loadedCustom,
                    selectedFilmIndex = targetIdx
                )
            }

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
        _uiState.update { it.copy(showFilmLibrary = true, showStrengthSlider = false, showFilmDrawer = false) }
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
            persistSession()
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
                persistSession()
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
            persistSession()
            showToast("已删除自定义胶卷")
        }
    }

    fun openSettings() {
        _uiState.update { it.copy(showSettings = true, showStrengthSlider = false, showFilmDrawer = false) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(showSettings = false) }
    }

    fun updateSettings(context: Context, transform: (RetroCamSettings) -> RetroCamSettings) {
        val updated = transform(_uiState.value.settings)
        RetroCamSettingsStore.save(context.applicationContext, updated)
        _uiState.update { it.copy(settings = updated) }
    }

    fun updateZoomRange(minZoom: Float, maxZoom: Float) {
        _uiState.update {
            it.copy(
                minZoomRatio = minZoom.coerceAtLeast(0.4f),
                maxZoomRatio = maxZoom.coerceIn(1f, 10f)
            )
        }
    }

    fun onPinchZoom(zoomFactor: Float, cameraController: RetroCameraController?) {
        val st = _uiState.value
        val next = (st.zoomRatio * zoomFactor).coerceIn(st.minZoomRatio, st.maxZoomRatio)
        val applied = cameraController?.setZoomRatio(next) ?: next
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
        selectFocalZoom(preset.zoomRatio, cameraController)
    }

    fun selectFocalZoom(zoomRatio: Float, cameraController: RetroCameraController?) {
        val applied = cameraController?.setZoomRatio(zoomRatio) ?: zoomRatio
        if (_uiState.value.settings.shutterSoundEnabled) {
            RetroCamSoundEngine.playDialTick()
        }
        _uiState.update { it.copy(zoomRatio = applied) }
    }

    fun onFocusTap(nx: Float, ny: Float, cameraController: RetroCameraController?) {
        if (_uiState.value.isAeAfLocked) {
            _uiState.update { it.copy(isAeAfLocked = false) }
        }
        cameraController?.focusAt(nx, ny)
    }

    fun onLockAeAf(nx: Float, ny: Float, cameraController: RetroCameraController?) {
        cameraController?.lockFocusAndExposure(nx, ny)
        _uiState.update { it.copy(isAeAfLocked = true) }
        showToast("AE/AF 已锁定")
    }

    fun unlockAeAf(cameraController: RetroCameraController?) {
        cameraController?.unlockFocusAndExposure()
        _uiState.update { it.copy(isAeAfLocked = false) }
        showToast("AE/AF 已解锁")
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

    // ==================== 记住上次胶卷与配方持久化 ====================
    private data class SavedSession(
        val lastFilmId: String?,
        val category: FilmCategory,
        val ratioMode: AspectRatioMode,
        val showGrid: Boolean,
        val showDate: Boolean,
        val strengths: Map<String, Float>
    )

    private fun persistSession() {
        val ctx = appContext ?: return
        val st = _uiState.value
        val prefs = ctx.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE)
        val json = JSONObject().apply {
            st.filmStrengths.forEach { (k, v) -> put(k, v.toDouble()) }
        }
        prefs.edit()
            .putString("last_film_id", st.currentFilm.lutId)
            .putString("last_category", st.selectedCategory.name)
            .putString("last_ratio", st.ratioMode.name)
            .putBoolean("last_show_grid", st.showGrid)
            .putBoolean("last_show_date", st.showDate)
            .putString("film_strengths", json.toString())
            .apply()
    }

    private fun loadSession(ctx: Context): SavedSession {
        val prefs = ctx.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE)
        val filmId = prefs.getString("last_film_id", null)
        val cat = prefs.getString("last_category", null)?.let { name ->
            FilmCategory.entries.firstOrNull { it.name == name }
        } ?: FilmCategory.ALL
        val ratio = prefs.getString("last_ratio", null)?.let { name ->
            AspectRatioMode.entries.firstOrNull { it.name == name }
        } ?: AspectRatioMode.R3_4
        val showGrid = prefs.getBoolean("last_show_grid", false)
        val showDate = prefs.getBoolean("last_show_date", false)

        val strengths = mutableMapOf<String, Float>()
        prefs.getString("film_strengths", null)?.let { raw ->
            try {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    strengths[k] = obj.optDouble(k, 1.0).toFloat().coerceIn(0f, 1f)
                }
            } catch (_: Exception) { }
        }
        return SavedSession(filmId, cat, ratio, showGrid, showDate, strengths)
    }

    override fun onCleared() {
        super.onCleared()
        developChannel.close()
        _uiState.value.stagedFirstBitmap?.let { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    companion object {
        private const val SESSION_PREFS = "retro_cam_session_prefs"
    }
}
