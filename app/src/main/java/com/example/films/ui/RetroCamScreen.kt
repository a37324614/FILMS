package com.example.films.ui

import android.content.Intent
import android.graphics.Matrix
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.films.camera.DeviceOrientationObserver
import com.example.films.camera.HardwareShutterBus
import com.example.films.camera.RetroCamSoundEngine
import com.example.films.camera.RetroCameraController
import com.example.films.model.FilmSpec
import com.example.films.model.FlashMode
import com.example.films.model.FocalLengthPreset
import com.example.films.model.RetroCamUiState
import com.example.films.model.ShootingMode
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 全页面共用的暗房/相机机身色板 */
internal object RetroCamColors {
    val ScreenBg = Color(0xFF0A0A0A)
    val DeckBg = Color(0xFF1B1B1D)
    val SurfaceElevated = Color(0xFF242428)
    val DateOrange = Color(0xFFFF8A2A)
    val ActiveYellow = Color(0xFFFFCF4A)
    val InkPrimary = Color(0xFFF2F0EA)
    val InkSecondary = Color(0x80F2F0EA)
    val HairlineBorder = Color(0x26FFFFFF)
    val DangerRed = Color(0xFFFF5A52)
}

@Composable
fun RetroCamScreen(
    vm: RetroCamViewModel = viewModel(),
    cameraController: RetroCameraController? = null,
    cameraPreviewSlot: (@Composable (FilmSpec, Float, Boolean) -> Unit)? = null
) {
    val state by vm.uiState.collectAsState()
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current

    // 启动时加载自定义 .cube 胶卷 + 上次配方记忆 + 回载历史相册
    LaunchedEffect(Unit) {
        vm.initAppData(context)
    }

    // 同步硬件变焦范围（自动识别超广角 0.5x / 0.6x）
    DisposableEffect(cameraController) {
        if (cameraController != null) {
            vm.updateZoomRange(cameraController.minZoomRatio, cameraController.maxZoomRatio)
            cameraController.onZoomRangeChanged = { minZ, maxZ ->
                vm.updateZoomRange(minZ, maxZ)
            }
        }
        onDispose {
            cameraController?.onZoomRangeChanged = null
        }
    }

    DisposableEffect(context, cameraController) {
        val observer = DeviceOrientationObserver(context) { ori ->
            vm.updateDeviceOrientation(ori.surfaceRotation, ori.uiRotationDeg, cameraController)
        }
        if (observer.canDetectOrientation()) observer.enable()
        onDispose { observer.disable() }
    }

    val smoothIconRotState = rememberSmoothRotationState(state.uiRotationDeg)
    val iconRotProvider = remember(smoothIconRotState) { { smoothIconRotState.value } }

    val hasFullscreenOverlay = state.showSettings ||
        state.showFilmLibrary ||
        state.importSourceUri != null ||
        state.showAlbum

    val hasBackDismissible = hasFullscreenOverlay ||
        state.showStrengthSlider ||
        state.showFilmDrawer

    BackHandler(enabled = hasBackDismissible) {
        when {
            state.showSettings -> vm.closeSettings()
            state.showFilmLibrary -> vm.closeFilmLibrary()
            state.importSourceUri != null -> {
                if (!state.isDevelopingImport) vm.cancelImportPhoto()
            }
            state.showAlbum -> vm.closeViewer()
            state.showStrengthSlider -> vm.dismissStrengthSlider()
            state.showFilmDrawer -> vm.closeFilmDrawer()
        }
    }

    val canHardwareShoot = !hasFullscreenOverlay && state.settings.volumeKeyShutter
    SideEffect {
        HardwareShutterBus.isCaptureEnabled = canHardwareShoot
    }
    DisposableEffect(Unit) {
        onDispose { HardwareShutterBus.isCaptureEnabled = false }
    }
    LaunchedEffect(cameraController) {
        var lastTriggerMs = 0L
        HardwareShutterBus.triggers.collect {
            val now = System.currentTimeMillis()
            val cur = vm.uiState.value
            if (cur.countdownValue == null && now - lastTriggerMs > 240L) {
                lastTriggerMs = now
                if (cur.settings.hapticEnabled) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                vm.shoot(context, cameraController)
            }
        }
    }

    val galleryPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) vm.startImportPhoto(uri)
    }

    val flashAlpha = remember { Animatable(0f) }
    LaunchedEffect(state.flashTrigger) {
        if (state.flashTrigger > 0) {
            flashAlpha.snapTo(1f)
            flashAlpha.animateTo(0f, tween(450, easing = FastOutSlowInEasing))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RetroCamColors.ScreenBg)
            .statusBarsPadding()
    ) {
        // ==================== 主相机界面 ====================
        Column(modifier = Modifier.fillMaxSize()) {
            TopBar(
                state = state,
                iconRotation = iconRotProvider,
                onSettings = vm::openSettings,
                onFlash = vm::cycleFlash,
                onTimer = vm::cycleTimer,
                onRatio = vm::cycleRatio,
                onDate = vm::toggleDate,
                onGrid = vm::toggleGrid
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                ViewfinderArea(
                    state = state,
                    iconRotation = iconRotProvider,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 14.dp),
                    onFocusTap = { nx, ny -> vm.onFocusTap(nx, ny, cameraController) },
                    onFocusLongPress = { nx, ny ->
                        if (state.settings.hapticEnabled) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                        vm.onLockAeAf(nx, ny, cameraController)
                    },
                    onUnlockAeAf = { vm.unlockAeAf(cameraController) },
                    onPinchZoom = { factor -> vm.onPinchZoom(factor, cameraController) },
                    onResetZoom = { vm.resetZoom(cameraController) },
                    onSelectFocalZoom = { zoomRatio ->
                        if (state.settings.hapticEnabled) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        vm.selectFocalZoom(zoomRatio, cameraController)
                    },
                    onAdjustEv = { delta -> vm.adjustManualEv(delta, cameraController) },
                    onResetEv = { vm.resetManualEv(cameraController) },
                    onCycleShootingMode = {
                        if (state.settings.hapticEnabled) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        vm.cycleShootingMode()
                    },
                    onCancelStaged = vm::cancelStagedShot,
                    cameraPreviewSlot = cameraPreviewSlot
                )

                // 抽屉或影响度条展开时，轻点上方取景器任意空白处即可优雅收起
                if (state.showFilmDrawer || state.showStrengthSlider) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = vm::closeFilmDrawer
                            )
                    )
                }

                // 底部浮层区：影响度调节条 + 类 Dazz 折叠胶卷抽屉（覆盖于取景器下方，绝不挤压重建 OpenGL）
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = state.showStrengthSlider,
                        enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
                        exit = fadeOut(tween(150)) + slideOutVertically(tween(180)) { it / 2 },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    ) {
                        FilmStrengthOverlayBar(
                            film = state.currentFilm,
                            strength = state.currentStrength,
                            onStrengthChange = vm::setCurrentFilmStrength,
                            onReset = { vm.setCurrentFilmStrength(1f) },
                            onClose = vm::dismissStrengthSlider
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = state.showFilmDrawer,
                        enter = fadeIn(tween(180)) + slideInVertically(tween(240, easing = FastOutSlowInEasing)) { it / 2 },
                        exit = fadeOut(tween(150)) + slideOutVertically(tween(190, easing = FastOutSlowInEasing)) { it / 2 }
                    ) {
                        FilmDrawerPanel(
                            state = state,
                            iconRotation = iconRotProvider,
                            onSelectCategory = vm::selectCategory,
                            onSelectFilm = { idx ->
                                if (state.settings.hapticEnabled)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                vm.selectFilm(idx)
                            },
                            onScrollSelectFilm = { idx ->
                                if (state.settings.hapticEnabled)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                vm.selectFilmFromScroll(idx)
                            },
                            onOpenLibrary = vm::openFilmLibrary,
                            onClose = vm::closeFilmDrawer
                        )
                    }
                }
            }

            CameraDeck(
                state = state,
                iconRotation = iconRotProvider,
                isFilmDrawerOpen = state.showFilmDrawer,
                onToggleFilmDrawer = {
                    if (state.settings.hapticEnabled)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    vm.toggleFilmDrawer()
                },
                onOpenFilmDrawer = vm::openFilmDrawer,
                onCloseFilmDrawer = vm::closeFilmDrawer,
                onOpenAlbum = vm::openLatestShot,
                onShoot = {
                    if (state.settings.hapticEnabled)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.shoot(context, cameraController)
                },
                onFlip = vm::flipCamera
            )
        }

        // 全屏闪光遮罩
        if (flashAlpha.value > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = flashAlpha.value))
            )
        }

        // 顶部浮层 Toast
        AnimatedVisibility(
            visible = state.toastMessage != null,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(200)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 64.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xE6161618))
                    .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = state.toastMessage.orEmpty(),
                    color = RetroCamColors.InkPrimary,
                    fontSize = 12.sp
                )
            }
        }

        // 浮层 1：相册暗房
        AnimatedVisibility(
            visible = state.showAlbum,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize()
        ) {
            RetroCamAlbumOverlay(
                shots = state.shots,
                initialShotId = state.viewerShot?.id,
                onClose = vm::closeViewer,
                onImportPhoto = { galleryPicker.launch("image/*") },
                onToggleFavorite = vm::toggleFavorite,
                onShare = { shot ->
                    val uri = shot.savedUri
                    if (uri != null) {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "image/jpeg"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "分享胶片照片"))
                    } else {
                        vm.showToast("该照片尚未保存至系统相册")
                    }
                },
                onDelete = { shotId -> vm.deleteShot(context, shotId) }
            )
        }

        // 浮层 2：旧照暗房冲洗
        AnimatedVisibility(
            visible = state.importSourceUri != null,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize()
        ) {
            state.importSourceUri?.let { importUri ->
                RetroCamImportOverlay(
                    uri = importUri,
                    allFilms = state.allFilms,
                    initialFilmIndex = state.selectedFilmIndex,
                    initialStrength = state.currentStrength,
                    initialShowDate = state.showDate,
                    isSaving = state.isDevelopingImport,
                    onClose = vm::cancelImportPhoto,
                    onConfirmSave = { film, strength, ratio, showDate ->
                        vm.commitImportPhoto(context, importUri, film, strength, ratio, showDate)
                    }
                )
            }
        }

        // 浮层 3：胶卷库 & .cube 导入
        AnimatedVisibility(
            visible = state.showFilmLibrary,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize()
        ) {
            RetroCamFilmLibraryOverlay(
                customFilms = state.customFilms,
                isImporting = state.isImportingLut,
                onClose = vm::closeFilmLibrary,
                onImportCube = { uri, name, brand, cat, c1, c2, c3, halo, bloom, grain, leak, vig, ev ->
                    vm.importCubeFilm(context, uri, name, brand, cat, c1, c2, c3, halo, bloom, grain, leak, vig, ev)
                },
                onSelectCustomFilm = vm::selectFilmById,
                onDeleteCustomFilm = { lutId -> vm.deleteCustomFilm(context, lutId) }
            )
        }

        // 浮层 4：设置页
        AnimatedVisibility(
            visible = state.showSettings,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize()
        ) {
            RetroCamSettingsOverlay(
                settings = state.settings,
                onClose = vm::closeSettings,
                onUpdateSettings = { transform -> vm.updateSettings(context, transform) },
                onTestShutterSound = { RetroCamSoundEngine.playShutterAndWind() }
            )
        }
    }
}

@Composable
private fun TopBar(
    state: RetroCamUiState,
    iconRotation: () -> Float = { 0f },
    onSettings: () -> Unit,
    onFlash: () -> Unit,
    onTimer: () -> Unit,
    onRatio: () -> Unit,
    onDate: () -> Unit,
    onGrid: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTouchButton(iconRotation = iconRotation, onClick = onSettings) {
            SettingsStrokeIcon(tint = Color(0xFFEEEEEE))
        }

        IconTouchButton(iconRotation = iconRotation, onClick = onFlash) {
            val tint = if (state.flashMode != FlashMode.OFF) RetroCamColors.ActiveYellow else Color(0xFFEEEEEE)
            Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                FlashStrokeIcon(mode = state.flashMode, tint = tint)
                if (state.flashMode == FlashMode.AUTO) {
                    Text(
                        text = "A",
                        color = tint,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 4.dp, bottom = 6.dp)
                    )
                }
            }
        }

        IconTouchButton(iconRotation = iconRotation, onClick = onTimer) {
            val tint = if (state.timerSeconds > 0) RetroCamColors.ActiveYellow else Color(0xFFEEEEEE)
            Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                TimerStrokeIcon(tint = tint)
                if (state.timerSeconds > 0) {
                    Text(
                        text = "${state.timerSeconds}s",
                        color = tint,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 2.dp, bottom = 5.dp)
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .height(28.dp)
                .graphicsLayer { rotationZ = iconRotation() }
                .clip(RoundedCornerShape(8.dp))
                .border(1.5.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                .clickable(onClick = onRatio)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = state.ratioMode.label,
                color = Color(0xFFEEEEEE),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp
            )
        }

        Box(
            modifier = Modifier
                .height(24.dp)
                .graphicsLayer { rotationZ = iconRotation() }
                .clip(RoundedCornerShape(12.dp))
                .background(if (state.showDate) RetroCamColors.DateOrange else Color.Transparent)
                .border(
                    width = 1.5.dp,
                    color = if (state.showDate) RetroCamColors.DateOrange else Color.White.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(12.dp)
                )
                .clickable(onClick = onDate)
                .padding(horizontal = 9.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "DATE",
                color = if (state.showDate) Color(0xFF1A1A1A) else Color(0xFFEEEEEE),
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 1.sp
            )
        }

        IconTouchButton(iconRotation = iconRotation, onClick = onGrid) {
            GridStrokeIcon(tint = if (state.showGrid) RetroCamColors.ActiveYellow else Color(0xFFEEEEEE))
        }
    }
}

@Composable
private fun IconTouchButton(
    iconRotation: () -> Float = { 0f },
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(42.dp)
            .graphicsLayer { rotationZ = iconRotation() }
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun ViewfinderArea(
    state: RetroCamUiState,
    modifier: Modifier = Modifier,
    iconRotation: () -> Float = { 0f },
    onFocusTap: (Float, Float) -> Unit = { _, _ -> },
    onFocusLongPress: (Float, Float) -> Unit = { _, _ -> },
    onUnlockAeAf: () -> Unit = {},
    onPinchZoom: (Float) -> Unit = {},
    onResetZoom: () -> Unit = {},
    onSelectFocalZoom: (Float) -> Unit = {},
    onAdjustEv: (Float) -> Unit = {},
    onResetEv: () -> Unit = {},
    onCycleShootingMode: () -> Unit = {},
    onCancelStaged: () -> Unit = {},
    cameraPreviewSlot: (@Composable (FilmSpec, Float, Boolean) -> Unit)?
) {
    val film = state.currentFilm
    val isHalfFrame = state.shootingMode == ShootingMode.HALF_FRAME
    val isPol = !isHalfFrame && state.settings.shouldUsePolaroidFrame(film)
    val latestOnPinchZoom by rememberUpdatedState(onPinchZoom)
    val latestOnAdjustEv by rememberUpdatedState(onAdjustEv)
    val latestSurfaceRotation by rememberUpdatedState(state.deviceSurfaceRotation)
    val latestOnFocusTap by rememberUpdatedState(onFocusTap)
    val latestOnFocusLongPress by rememberUpdatedState(onFocusLongPress)

    val flipRotY = remember { Animatable(0f) }
    LaunchedEffect(state.flipTrigger) {
        if (state.flipTrigger > 0) {
            flipRotY.animateTo(90f, tween(250, easing = FastOutLinearInEasing))
            flipRotY.snapTo(-90f)
            flipRotY.animateTo(0f, tween(250, easing = LinearOutSlowInEasing))
        }
    }

    val blinkAlpha = remember { Animatable(0f) }
    LaunchedEffect(state.blinkTrigger) {
        if (state.blinkTrigger > 0) {
            blinkAlpha.animateTo(1f, tween(80))
            blinkAlpha.animateTo(0f, tween(140))
        }
    }

    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusKey by remember { mutableIntStateOf(0) }
    var isDraggingEv by remember { mutableStateOf(false) }
    val focusScale = remember { Animatable(1.5f) }
    val focusAlpha = remember { Animatable(0f) }

    LaunchedEffect(focusKey) {
        if (focusKey > 0) {
            focusScale.snapTo(1.45f)
            focusAlpha.snapTo(1f)
            focusScale.animateTo(1f, tween(200))
        }
    }
    LaunchedEffect(focusKey, isDraggingEv, state.isAeAfLocked) {
        if (focusKey > 0) {
            if (isDraggingEv || state.isAeAfLocked) {
                focusAlpha.snapTo(1f)
            } else {
                delay(1100)
                focusAlpha.animateTo(0f, tween(220))
            }
        }
    }

    val countScale = remember { Animatable(1f) }
    LaunchedEffect(state.countdownValue) {
        if (state.countdownValue != null) {
            countScale.snapTo(1.6f)
            countScale.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
        }
    }

    val dateStr = remember(state.settings.dateYearMode, state.settings.customDateYear) {
        state.settings.formatDateStamp(System.currentTimeMillis())
    }

    // 根据硬件真实变焦范围自动装配焦段条（若支持超广角 < 0.92x 则在左侧自动补上超广角圆钮）
    val focalOptions = remember(state.minZoomRatio, state.maxZoomRatio) {
        buildList {
            if (state.minZoomRatio < 0.92f) {
                val uwMm = (24f * state.minZoomRatio).roundToInt().coerceIn(12, 20)
                add(uwMm to state.minZoomRatio)
            }
            FocalLengthPreset.entries.forEach { preset ->
                if (preset.zoomRatio <= state.maxZoomRatio + 0.05f) {
                    add(preset.mm to preset.zoomRatio)
                }
            }
        }
    }

    val staged = state.stagedFirstBitmap
    val alignedGhostBitmap = remember(staged, state.stagedSurfaceRotation) {
        if (staged == null) {
            null
        } else {
            val deg = when (state.stagedSurfaceRotation) {
                Surface.ROTATION_90 -> 90f
                Surface.ROTATION_270 -> -90f
                Surface.ROTATION_180 -> 180f
                else -> 0f
            }
            if (deg == 0f) {
                staged
            } else {
                val m = Matrix().apply { postRotate(deg) }
                android.graphics.Bitmap.createBitmap(staged, 0, 0, staged.width, staged.height, m, true)
            }
        }
    }
    DisposableEffect(alignedGhostBitmap, staged) {
        onDispose {
            if (alignedGhostBitmap != null && alignedGhostBitmap !== staged) {
                alignedGhostBitmap.recycle()
            }
        }
    }

    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val aw = maxWidth
        val ah = maxHeight
        val r = if (isHalfFrame) 0.75f else state.ratioMode.viewfinderRatio(state.isLandscape)
        val totalRatio = when {
            !isPol -> r
            state.isLandscape -> 1.26f / (1f / r + 0.12f)
            else -> 1.12f / (1f / r + 0.26f)
        }

        val containerW = if (aw / ah > totalRatio) ah * totalRatio else aw
        val containerH = if (aw / ah > totalRatio) ah else aw / totalRatio
        val innerW = when {
            !isPol -> containerW
            state.isLandscape -> containerW / 1.26f
            else -> containerW / 1.12f
        }
        val innerH = innerW / r
        val baseEdge = minOf(innerW, innerH)
        val sidePad = if (isPol) baseEdge * 0.06f else 0.dp
        val chinPad = if (isPol) baseEdge * 0.20f else 0.dp
        val outerRadius = if (isPol) 6.dp else 14.dp
        val lensRadius = if (isPol) 2.dp else 14.dp

        val (padStart, padEnd, padTop, padBottom) = when {
            !isPol -> listOf(0.dp, 0.dp, 0.dp, 0.dp)
            state.deviceSurfaceRotation == Surface.ROTATION_90 -> listOf(chinPad, sidePad, sidePad, sidePad)
            state.deviceSurfaceRotation == Surface.ROTATION_270 -> listOf(sidePad, chinPad, sidePad, sidePad)
            state.deviceSurfaceRotation == Surface.ROTATION_180 -> listOf(sidePad, sidePad, chinPad, sidePad)
            else -> listOf(sidePad, sidePad, sidePad, chinPad)
        }

        val frameBg by animateColorAsState(
            targetValue = if (isPol) Color(0xFFF5F2EA) else Color.Transparent,
            animationSpec = tween(400),
            label = "frameBg"
        )

        Box(
            modifier = Modifier
                .size(containerW, containerH)
                .shadow(18.dp, RoundedCornerShape(outerRadius))
                .clip(RoundedCornerShape(outerRadius))
                .background(frameBg)
                .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(outerRadius))
                .padding(start = padStart, end = padEnd, top = padTop, bottom = padBottom)
        ) {
            // ==================== 镜头取景框 Box ====================
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        rotationY = flipRotY.value
                        cameraDistance = 14f * density
                    }
                    .clip(RoundedCornerShape(lensRadius))
                    .background(Color.Black)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { offset ->
                                focusPoint = offset
                                focusKey++
                                if (size.width > 0 && size.height > 0) {
                                    latestOnFocusTap(
                                        offset.x / size.width.toFloat(),
                                        offset.y / size.height.toFloat()
                                    )
                                }
                            },
                            onLongPress = { offset ->
                                focusPoint = offset
                                focusKey++
                                if (size.width > 0 && size.height > 0) {
                                    latestOnFocusLongPress(
                                        offset.x / size.width.toFloat(),
                                        offset.y / size.height.toFloat()
                                    )
                                }
                            }
                        )
                    }
                    .pointerInput(Unit) {
                        val touchSlop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var wasPinching = false
                            var draggingEv = false
                            var accumPrimary = 0f
                            var accumCross = 0f
                            try {
                                do {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.size >= 2) {
                                        wasPinching = true
                                        if (draggingEv) {
                                            draggingEv = false
                                            isDraggingEv = false
                                        }
                                        val zoomChange = event.calculateZoom()
                                        if (abs(zoomChange - 1f) > 0.002f) {
                                            latestOnPinchZoom(zoomChange)
                                            event.changes.forEach { it.consume() }
                                        }
                                    } else if (!wasPinching && pressed.size == 1) {
                                        val ch = pressed[0]
                                        val dy = ch.position.y - ch.previousPosition.y
                                        val dx = ch.position.x - ch.previousPosition.x
                                        val (upDelta, crossDelta) = when (latestSurfaceRotation) {
                                            Surface.ROTATION_90 -> dx to dy
                                            Surface.ROTATION_270 -> -dx to dy
                                            Surface.ROTATION_180 -> dy to dx
                                            else -> -dy to dx
                                        }
                                        if (!draggingEv) {
                                            accumPrimary += upDelta
                                            accumCross += crossDelta
                                            if (abs(accumPrimary) > touchSlop && abs(accumPrimary) > abs(accumCross) * 1.2f) {
                                                draggingEv = true
                                                isDraggingEv = true
                                            }
                                        }
                                        if (draggingEv && abs(upDelta) > 0.2f) {
                                            latestOnAdjustEv(upDelta / 240f)
                                            ch.consume()
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                            } finally {
                                if (draggingEv) {
                                    isDraggingEv = false
                                }
                            }
                        }
                    }
            ) {
                if (cameraPreviewSlot != null) {
                    cameraPreviewSlot(film, state.currentStrength, state.isFrontCamera)
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF121214)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("未接入相机预览", color = RetroCamColors.InkSecondary, fontSize = 12.sp)
                    }
                }

                // 双重曝光第 1 帧实时叠影
                if (state.shootingMode == ShootingMode.DOUBLE_EXP && alignedGhostBitmap != null) {
                    Image(
                        bitmap = alignedGhostBitmap.asImageBitmap(),
                        contentDescription = "双重曝光第1帧参考",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(0.42f)
                    )
                }

                GridOnlyOverlay(showGrid = state.showGrid, modifier = Modifier.fillMaxSize())

                SpiritLevelOverlay(
                    enabled = state.settings.showSpiritLevel,
                    hapticEnabled = state.settings.hapticEnabled,
                    iconRotation = iconRotation,
                    modifier = Modifier.fillMaxSize()
                )

                // 日期水印预览：横握时用自定义 layout 交换宽高占位并柔切角落，绝不跑出取景框
                val dateAlpha by animateFloatAsState(if (state.showDate) 0.92f else 0f, tween(250), label = "date")
                if (dateAlpha > 0.01f) {
                    val fontSizeSp = (baseEdge.value * 0.05f).coerceAtLeast(11f).sp
                    AnimatedContent(
                        targetState = state.deviceSurfaceRotation,
                        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                        modifier = Modifier.fillMaxSize(),
                        label = "dateCorner"
                    ) { surfRot ->
                        val isLand = surfRot == Surface.ROTATION_90 || surfRot == Surface.ROTATION_270
                        val dateRot = when (surfRot) {
                            Surface.ROTATION_90 -> 90f
                            Surface.ROTATION_270 -> -90f
                            Surface.ROTATION_180 -> 180f
                            else -> 0f
                        }
                        val dateAlign = when (surfRot) {
                            Surface.ROTATION_90 -> Alignment.BottomStart
                            Surface.ROTATION_270 -> Alignment.TopEnd
                            Surface.ROTATION_180 -> Alignment.TopStart
                            else -> Alignment.BottomEnd
                        }
                        Box(modifier = Modifier.fillMaxSize()) {
                            Text(
                                text = dateStr,
                                maxLines = 1,
                                softWrap = false,
                                style = TextStyle(
                                    color = RetroCamColors.DateOrange.copy(alpha = dateAlpha),
                                    fontSize = fontSizeSp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    letterSpacing = 1.sp,
                                    shadow = Shadow(color = RetroCamColors.DateOrange, blurRadius = 12f)
                                ),
                                modifier = Modifier
                                    .align(dateAlign)
                                    .padding(baseEdge * 0.055f)
                                    .layout { measurable, constraints ->
                                        val childConstraints = constraints.copy(
                                            minWidth = 0,
                                            minHeight = 0,
                                            maxWidth = if (isLand) constraints.maxHeight else constraints.maxWidth,
                                            maxHeight = if (isLand) constraints.maxWidth else constraints.maxHeight
                                        )
                                        val placeable = measurable.measure(childConstraints)
                                        val outW = if (isLand) placeable.height else placeable.width
                                        val outH = if (isLand) placeable.width else placeable.height
                                        layout(outW, outH) {
                                            placeable.placeWithLayer(
                                                x = (outW - placeable.width) / 2,
                                                y = (outH - placeable.height) / 2
                                            ) {
                                                rotationZ = dateRot
                                            }
                                        }
                                    }
                            )
                        }
                    }
                }

                // 顶部居中：AE/AF LOCK 锁定胶囊 + 手动曝光偏移胶囊
                val showEvPill = isDraggingEv || abs(state.manualEv) > 0.04f
                if (state.isAeAfLocked || showEvPill) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = if (state.isLandscape) 20.dp else 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (state.isAeAfLocked) {
                            Box(
                                modifier = Modifier
                                    .graphicsLayer { rotationZ = iconRotation() }
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(RetroCamColors.ActiveYellow.copy(alpha = 0.22f))
                                    .border(1.dp, RetroCamColors.ActiveYellow.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                                    .clickable(onClick = onUnlockAeAf)
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "LOCK",
                                    color = RetroCamColors.ActiveYellow,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }

                        if (showEvPill) {
                            val sign = if (state.manualEv > 0.04f) "+" else ""
                            Box(
                                modifier = Modifier
                                    .graphicsLayer { rotationZ = iconRotation() }
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.Black.copy(alpha = 0.58f))
                                    .border(1.dp, RetroCamColors.ActiveYellow.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                    .clickable(onClick = onResetEv)
                                    .padding(horizontal = 9.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = String.format(Locale.US, "EV %s%.1f", sign, state.manualEv),
                                    color = RetroCamColors.ActiveYellow,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }

                // 右上角：拍摄模式快捷钮（1X / 2X / 1/2）
                val specialMode = state.shootingMode != ShootingMode.NORMAL
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .size(28.dp)
                        .graphicsLayer { rotationZ = iconRotation() }
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            if (specialMode) RetroCamColors.ActiveYellow.copy(alpha = 0.22f)
                            else Color.Black.copy(alpha = 0.45f)
                        )
                        .border(
                            1.dp,
                            if (specialMode) RetroCamColors.ActiveYellow.copy(alpha = 0.65f)
                            else Color.White.copy(alpha = 0.14f),
                            RoundedCornerShape(7.dp)
                        )
                        .clickable(onClick = onCycleShootingMode),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = state.shootingMode.badge,
                        color = if (specialMode) RetroCamColors.ActiveYellow else Color.White.copy(alpha = 0.85f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // 左下角：双曝 / 半格第 1 帧已锁定提示
                if (staged != null) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(
                                start = 10.dp,
                                bottom = if (!state.isFrontCamera && !state.showStrengthSlider) 50.dp else 12.dp
                            )
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.Black.copy(alpha = 0.68f))
                            .border(1.dp, RetroCamColors.ActiveYellow.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                            .padding(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        if (isHalfFrame) {
                            Image(
                                bitmap = staged.asImageBitmap(),
                                contentDescription = "半格第1帧预览",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(width = 28.dp, height = 37.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                                    .graphicsLayer { rotationZ = iconRotation() }
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (isHalfFrame) "半格 1/2" else "双曝 1/2",
                                color = RetroCamColors.ActiveYellow,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "取消重拍",
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = 9.sp,
                                modifier = Modifier.clickable(onClick = onCancelStaged)
                            )
                        }
                    }
                }

                // 底部居中：经典焦段快捷条（自动识别超广角 + 24/28/35/50/85mm）
                if (!state.isFrontCamera && !state.showStrengthSlider && !state.showFilmDrawer && focalOptions.isNotEmpty()) {
                    val matchedPreset = focalOptions.minByOrNull { abs(it.second - state.zoomRatio) }
                    val isNearPreset = matchedPreset != null && abs(matchedPreset.second - state.zoomRatio) < 0.08f

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (!isNearPreset) {
                            Box(
                                modifier = Modifier
                                    .graphicsLayer { rotationZ = iconRotation() }
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.Black.copy(alpha = 0.58f))
                                    .border(1.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(10.dp))
                                    .clickable(onClick = onResetZoom)
                                    .padding(horizontal = 9.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%.1f×", state.zoomRatio),
                                    color = RetroCamColors.ActiveYellow,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color.Black.copy(alpha = 0.50f))
                                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
                                .padding(horizontal = 4.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            focalOptions.forEach { (mm, zoom) ->
                                val selected = isNearPreset && matchedPreset?.first == mm
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .graphicsLayer { rotationZ = iconRotation() }
                                        .clip(CircleShape)
                                        .background(if (selected) Color.White.copy(alpha = 0.18f) else Color.Transparent)
                                        .clickable { onSelectFocalZoom(zoom) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "$mm",
                                        color = if (selected) RetroCamColors.ActiveYellow else Color.White.copy(alpha = 0.72f),
                                        fontSize = 10.sp,
                                        fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }
                }

                // 点按对焦框 / 长按双框 AE-AF 锁 + 联动 EV 太阳滑轨
                val fp = focusPoint
                if (fp != null && focusAlpha.value > 0.01f) {
                    val boxPx = with(LocalDensity.current) { 70.dp.toPx() }
                    val normalizedEv = (state.manualEv / 2.0f).coerceIn(-1f, 1f)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .offset { IntOffset((fp.x - boxPx / 2f).roundToInt(), (fp.y - boxPx / 2f).roundToInt()) }
                            .graphicsLayer {
                                scaleX = focusScale.value
                                scaleY = focusScale.value
                                alpha = focusAlpha.value
                                rotationZ = iconRotation()
                            }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(70.dp)
                                .border(
                                    width = if (state.isAeAfLocked) 2.dp else 1.5.dp,
                                    color = RetroCamColors.ActiveYellow,
                                    shape = RoundedCornerShape(4.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (state.isAeAfLocked) {
                                Box(
                                    modifier = Modifier
                                        .size(58.dp)
                                        .border(1.dp, RetroCamColors.ActiveYellow.copy(alpha = 0.55f), RoundedCornerShape(3.dp))
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .width(18.dp)
                                .height(72.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(1.5.dp)
                                    .fillMaxHeight()
                                    .background(RetroCamColors.ActiveYellow.copy(alpha = 0.45f))
                            )
                            Text(
                                text = "☀",
                                color = RetroCamColors.ActiveYellow,
                                fontSize = 14.sp,
                                modifier = Modifier.offset(y = (-normalizedEv * 26f).dp)
                            )
                        }
                    }
                } else if (isDraggingEv) {
                    val normalizedEv = (state.manualEv / 2.0f).coerceIn(-1f, 1f)
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 14.dp)
                            .width(22.dp)
                            .height(110.dp)
                            .graphicsLayer { rotationZ = iconRotation() },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .width(1.5.dp)
                                .fillMaxHeight()
                                .background(RetroCamColors.ActiveYellow.copy(alpha = 0.55f))
                        )
                        Text(
                            text = "☀",
                            color = RetroCamColors.ActiveYellow,
                            fontSize = 15.sp,
                            modifier = Modifier.offset(y = (-normalizedEv * 42f).dp)
                        )
                    }
                }

                // 定时倒计时大数字
                state.countdownValue?.let { num ->
                    Text(
                        text = num.toString(),
                        style = TextStyle(
                            color = Color.White,
                            fontSize = 96.sp,
                            fontWeight = FontWeight.ExtraBold,
                            shadow = Shadow(Color.Black.copy(alpha = 0.5f), Offset(0f, 4f), 20f)
                        ),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .graphicsLayer {
                                scaleX = countScale.value
                                scaleY = countScale.value
                                rotationZ = iconRotation()
                            }
                    )
                }

                // 快门黑屏层
                if (blinkAlpha.value > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = blinkAlpha.value))
                    )
                }
            }
        }
    }
}

@Composable
private fun GridOnlyOverlay(showGrid: Boolean, modifier: Modifier = Modifier) {
    val gridAlpha by animateFloatAsState(if (showGrid) 1f else 0f, tween(250), label = "gridOnly")
    if (gridAlpha <= 0.01f) return
    Canvas(modifier = modifier) {
        val lineColor = Color.White.copy(alpha = 0.35f * gridAlpha)
        listOf(1f / 3f, 2f / 3f).forEach { f ->
            drawLine(lineColor, Offset(size.width * f, 0f), Offset(size.width * f, size.height), strokeWidth = 1.dp.toPx())
            drawLine(lineColor, Offset(0f, size.height * f), Offset(size.width, size.height * f), strokeWidth = 1.dp.toPx())
        }
    }
}

@Composable
private fun FilmStrengthOverlayBar(
    film: FilmSpec,
    strength: Float,
    onStrengthChange: (Float) -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit
) {
    val accent = film.activeShutterColor
    val pct = (strength * 100f).roundToInt()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xE0161618))
            .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(22.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            modifier = Modifier
                .width(46.dp)
                .clickable(onClick = onReset),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("影响度", color = RetroCamColors.InkSecondary, fontSize = 9.sp)
            Text(
                text = "$pct%",
                color = accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace
            )
        }

        Slider(
            value = strength,
            onValueChange = onStrengthChange,
            valueRange = 0f..1f,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = RetroCamColors.InkPrimary,
                activeTrackColor = accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.18f)
            )
        )

        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.10f))
                .border(1.dp, RetroCamColors.HairlineBorder, CircleShape)
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center
        ) {
            Text("✓", color = RetroCamColors.InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun rememberSmoothRotationState(targetDeg: Float): State<Float> {
    val lastTarget = remember { mutableFloatStateOf(targetDeg) }
    val continuous = remember { mutableFloatStateOf(targetDeg) }
    if (lastTarget.floatValue != targetDeg) {
        var diff = (targetDeg - continuous.floatValue) % 360f
        if (diff > 180f) diff -= 360f
        if (diff < -180f) diff += 360f
        continuous.floatValue += diff
        lastTarget.floatValue = targetDeg
    }
    return animateFloatAsState(
        targetValue = continuous.floatValue,
        animationSpec = spring(
            dampingRatio = 0.82f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "uiIconRot"
    )
}
