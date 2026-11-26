package com.example.films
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
import kotlin.random.Random

class RetroCamViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(RetroCamUiState())
    val uiState: StateFlow<RetroCamUiState> = _uiState.asStateFlow()

    private var toastJob: Job? = null
    private val timerOptions = listOf(0, 3, 10)
    private val rollCapacity = 36

    fun selectCategory(category: FilmCategory) {
        _uiState.update { state ->
            val currentMatches = category == FilmCategory.ALL || state.currentFilm.category == category
            val newIndex = if (currentMatches) {
                state.selectedFilmIndex
            } else {
                RETRO_FILMS.indexOfFirst { it.category == category }.coerceAtLeast(0)
            }
            state.copy(
                selectedCategory = category,
                selectedFilmIndex = newIndex,
                showStrengthSlider = false
            )
        }
    }

    fun selectFilm(index: Int) {
        if (index !in RETRO_FILMS.indices) return
        _uiState.update { state ->
            if (state.selectedFilmIndex == index) {
                // 再次点击当前已选中的胶卷 -> 展开/收起影响度滑块
                state.copy(showStrengthSlider = !state.showStrengthSlider)
            } else {
                // 切换到新胶卷 -> 选中并收起滑块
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
            _uiState.update { it.copy(isFrontCamera = !it.isFrontCamera) }
        }
    }

    fun shoot(context: Context, controller: RetroCameraController?) {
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
                        viewModelScope.launch {
                            try {
                                val res = RetroCamPhotoProcessor.developAndSave(
                                    context = context.applicationContext,
                                    imageProxy = imageProxy,
                                    film = snapshot.currentFilm,
                                    strength = snapshot.currentStrength, // ← 新增这一行
                                    ratioMode = snapshot.ratioMode,
                                    isFrontCamera = snapshot.isFrontCamera,
                                    showDate = snapshot.showDate,
                                    timestamp = timestamp
                                )
                                recordNewShot(
                                    CapturedShot(
                                        id = timestamp,
                                        film = snapshot.currentFilm,
                                        ratioMode = snapshot.ratioMode,
                                        isFrontCamera = snapshot.isFrontCamera,
                                        showDate = snapshot.showDate,
                                        timestamp = timestamp,
                                        savedUri = res.savedUri,
                                        thumbBitmap = res.thumbBitmap
                                    )
                                )
                                showToast(if (res.savedUri != null) "冲洗完成，已存至相册" else "冲洗完成")
                            } catch (e: Exception) {
                                Log.e("RetroCam", "胶片冲洗失败", e)
                                showToast("冲洗失败：${e.localizedMessage ?: "未知错误"}")
                            } finally {
                                _uiState.update { it.copy(isShooting = false) }
                            }
                        }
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
                viewerShot = remaining.firstOrNull()
            )
        }
        showToast("已从相册删除")
    }

    fun openLatestShot() {
        val latest = _uiState.value.shots.firstOrNull()
        if (latest == null) {
            showToast("还没有照片，先拍一张吧")
        } else {
            _uiState.update { it.copy(viewerShot = latest) }
        }
    }

    fun closeViewer() {
        _uiState.update { it.copy(viewerShot = null) }
    }

    fun showToast(msg: String) {
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            _uiState.update { it.copy(toastMessage = msg) }
            delay(1400)
            _uiState.update { it.copy(toastMessage = null) }
        }
    }
}