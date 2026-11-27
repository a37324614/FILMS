package com.example.films.ui

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.example.films.camera.RetroCameraController
import com.example.films.model.FilmSpec
import com.example.films.model.FlashMode
import com.example.films.model.RetroCamUiState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import com.example.films.camera.RetroCamSoundEngine
import kotlin.math.abs
import androidx.activity.compose.BackHandler
import com.example.films.camera.HardwareShutterBus
import com.example.films.model.FocalLengthPreset
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.example.films.model.ShootingMode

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

    // 启动时加载自定义 .cube 胶卷 + 回载历史相册
    LaunchedEffect(Unit) {
        vm.initAppData(context)
    }

    val hasActiveOverlay = state.showSettings ||
            state.showFilmLibrary ||
            state.importSourceUri != null ||
            state.showAlbum ||
            state.showStrengthSlider

    BackHandler(enabled = hasActiveOverlay) {
        when {
            state.showSettings -> vm.closeSettings()
            state.showFilmLibrary -> vm.closeFilmLibrary()
            state.importSourceUri != null -> {
                if (!state.isDevelopingImport) vm.cancelImportPhoto()
            }
            state.showAlbum -> vm.closeViewer()
            state.showStrengthSlider -> vm.dismissStrengthSlider()
        }
    }
    val canHardwareShoot = !hasActiveOverlay && state.settings.volumeKeyShutter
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
            if (cur.countdownValue == null && now - lastTriggerMs > 350L) {
                lastTriggerMs = now
                if (cur.settings.hapticEnabled) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                vm.shoot(context, cameraController)
            }
        }
    }

    // 系统选图器：挑手机旧照进入暗房冲洗
    val galleryPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) vm.startImportPhoto(uri)
    }

    // 前置补光白屏动画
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
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 14.dp),
                    onFocusTap = { nx, ny -> cameraController?.focusAt(nx, ny) },
                    onPinchZoom = { factor -> vm.onPinchZoom(factor, cameraController) },
                    onResetZoom = { vm.resetZoom(cameraController) },
                    onSelectFocal = { preset ->
                        if (state.settings.hapticEnabled) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        vm.selectFocalPreset(preset, cameraController)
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

                androidx.compose.animation.AnimatedVisibility(
                    visible = state.showStrengthSlider,
                    enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
                    exit = fadeOut(tween(150)) + slideOutVertically(tween(180)) { it / 2 },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 24.dp, vertical = 14.dp)
                ) {
                    FilmStrengthOverlayBar(
                        film = state.currentFilm,
                        strength = state.currentStrength,
                        onStrengthChange = vm::setCurrentFilmStrength,
                        onReset = { vm.setCurrentFilmStrength(1f) },
                        onClose = vm::dismissStrengthSlider
                    )
                }
            }

            CameraDeck(
                state = state,
                onOpenAlbum = vm::openLatestShot,
                onShoot = {
                    if (state.settings.hapticEnabled)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.shoot(context, cameraController)
                },
                onFlip = vm::flipCamera,
                onSelectCategory = vm::selectCategory,
                onSelectFilm = { idx ->
                    if (state.settings.hapticEnabled)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    vm.selectFilm(idx)
                },
                onOpenLibrary = vm::openFilmLibrary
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
        //悬浮4 设置页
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
        IconTouchButton(onClick = onSettings) {
            SettingsStrokeIcon(tint = Color(0xFFEEEEEE))
        }

        IconTouchButton(onClick = onFlash) {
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

        IconTouchButton(onClick = onTimer) {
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

        IconTouchButton(onClick = onGrid) {
            GridStrokeIcon(tint = if (state.showGrid) RetroCamColors.ActiveYellow else Color(0xFFEEEEEE))
        }
    }
}

@Composable
private fun IconTouchButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .size(42.dp)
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
    onFocusTap: (Float, Float) -> Unit = { _, _ -> },
    onPinchZoom: (Float) -> Unit = {},
    onResetZoom: () -> Unit = {},
    onSelectFocal: (FocalLengthPreset) -> Unit = {},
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
    LaunchedEffect(focusKey, isDraggingEv) {
        if (focusKey > 0) {
            if (isDraggingEv) {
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

    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val aw = maxWidth
        val ah = maxHeight
        // 半格模式自动锁定经典 18×24mm (3:4) 竖格构图；其余模式跟随画幅（含 XPAN 65:24）
        val r = if (isHalfFrame) 0.75f else state.ratioMode.ratio
        val totalRatio = if (isPol) 1.12f / (1f / r + 0.26f) else r

        val containerW = if (aw / ah > totalRatio) ah * totalRatio else aw
        val containerH = if (aw / ah > totalRatio) ah else aw / totalRatio
        val innerW = if (isPol) containerW / 1.12f else containerW
        val sidePad = if (isPol) innerW * 0.06f else 0.dp
        val bottomPad = if (isPol) innerW * 0.20f else 0.dp
        val outerRadius = if (isPol) 6.dp else 14.dp
        val lensRadius = if (isPol) 2.dp else 14.dp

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
                .padding(start = sidePad, end = sidePad, top = sidePad, bottom = bottomPad)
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
                        detectTapGestures { offset ->
                            focusPoint = offset
                            focusKey++
                            if (size.width > 0 && size.height > 0) {
                                onFocusTap(
                                    offset.x / size.width.toFloat(),
                                    offset.y / size.height.toFloat()
                                )
                            }
                        }
                    }
                    .pointerInput(Unit) {
                        val touchSlop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var wasPinching = false
                            var draggingEv = false
                            var accumY = 0f
                            var accumX = 0f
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
                                        if (!draggingEv) {
                                            accumY += dy
                                            accumX += dx
                                            if (abs(accumY) > touchSlop && abs(accumY) > abs(accumX) * 1.2f) {
                                                draggingEv = true
                                                isDraggingEv = true
                                            }
                                        }
                                        if (draggingEv && abs(dy) > 0.2f) {
                                            latestOnAdjustEv(-dy / 240f)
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

                // 双重曝光：第 1 帧实时半透明叠影构图参考
                val staged = state.stagedFirstBitmap
                if (state.shootingMode == ShootingMode.DOUBLE_EXP && staged != null) {
                    Image(
                        bitmap = staged.asImageBitmap(),
                        contentDescription = "双重曝光第1帧参考",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(0.42f)
                    )
                }

                GridOnlyOverlay(showGrid = state.showGrid, modifier = Modifier.fillMaxSize())

                // 中置陀螺仪水平仪
                SpiritLevelOverlay(
                    enabled = state.settings.showSpiritLevel,
                    hapticEnabled = state.settings.hapticEnabled,
                    modifier = Modifier.fillMaxSize()
                )

                // 右下角日期水印
                val dateAlpha by animateFloatAsState(if (state.showDate) 0.92f else 0f, tween(300), label = "date")
                if (dateAlpha > 0.01f) {
                    val fontSizeSp = (innerW.value * 0.05f).coerceAtLeast(11f).sp
                    Text(
                        text = dateStr,
                        style = TextStyle(
                            color = RetroCamColors.DateOrange.copy(alpha = dateAlpha),
                            fontSize = fontSizeSp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 1.sp,
                            shadow = Shadow(color = RetroCamColors.DateOrange, blurRadius = 12f)
                        ),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = innerW * 0.07f, bottom = innerW * 0.05f)
                    )
                }

                // 左上角胶卷名标签
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.45f))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(film.c2)
                            .border(0.8.dp, Color.White.copy(alpha = 0.5f), CircleShape)
                    )
                    Text(
                        text = film.name,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                }

                // 顶部居中：手动曝光偏移胶囊（非 0 或拖动时显示，轻点归零）
                if (isDraggingEv || abs(state.manualEv) > 0.04f) {
                    val sign = if (state.manualEv > 0.04f) "+" else ""
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 10.dp)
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

                // 右上角：拍摄模式快捷钮（单张 1X / 双曝 2X / 半格 1/2）+ 剩余张数
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val specialMode = state.shootingMode != ShootingMode.NORMAL
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (specialMode) RetroCamColors.ActiveYellow.copy(alpha = 0.22f)
                                else Color.Black.copy(alpha = 0.45f)
                            )
                            .border(
                                1.dp,
                                if (specialMode) RetroCamColors.ActiveYellow.copy(alpha = 0.65f)
                                else Color.White.copy(alpha = 0.14f),
                                RoundedCornerShape(6.dp)
                            )
                            .clickable(onClick = onCycleShootingMode)
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = if (specialMode) "${state.shootingMode.badge} ${state.shootingMode.label}" else state.shootingMode.badge,
                            color = if (specialMode) RetroCamColors.ActiveYellow else Color.White.copy(alpha = 0.85f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = state.remainingExposures.toString().padStart(2, '0'),
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                // 左下角：双曝 / 半格第 1 帧已锁定的状态与重拍按钮
                if (staged != null) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 10.dp, bottom = if (!state.isFrontCamera && !state.showStrengthSlider) 46.dp else 12.dp)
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
                                contentDescription = "半格左格预览",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(width = 28.dp, height = 37.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (isHalfFrame) "左格 1/2" else "双曝 1/2",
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

                // 底部居中：后置经典焦段快捷条（24 / 28 / 35 / 50 / 85mm）+ 自定义捏合倍率胶囊
                if (!state.isFrontCamera && !state.showStrengthSlider) {
                    val matchedPreset = FocalLengthPreset.entries.minByOrNull { abs(it.zoomRatio - state.zoomRatio) }
                    val isNearPreset = matchedPreset != null && abs(matchedPreset.zoomRatio - state.zoomRatio) < 0.08f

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
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.Black.copy(alpha = 0.50f))
                                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 4.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FocalLengthPreset.entries.forEach { preset ->
                                val selected = isNearPreset && matchedPreset == preset
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent)
                                        .clickable { onSelectFocal(preset) }
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = if (selected) "${preset.mm}mm" else "${preset.mm}",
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

                // 点按对焦框 + 联动 EV 太阳滑轨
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
                            }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(70.dp)
                                .border(1.5.dp, RetroCamColors.ActiveYellow, RoundedCornerShape(4.dp))
                        )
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
                            .height(110.dp),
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