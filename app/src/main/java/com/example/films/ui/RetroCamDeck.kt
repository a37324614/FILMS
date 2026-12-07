package com.example.films.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.films.model.FilmCategory
import com.example.films.model.FilmSpec
import com.example.films.model.RetroCamUiState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 极简可折叠机身底盘（类 Dazz 风格）：
 * 默认只保留「胶卷抽屉胶囊 + 相册/快门/翻转」三键，最大化取景框视野；
 * 轻点胶卷胶囊或上滑底盘即可浮出胶卷抽屉，不挤压重建 OpenGL 取景器。
 */
@Composable
internal fun CameraDeck(
    state: RetroCamUiState,
    iconRotation: () -> Float = { 0f },
    isFilmDrawerOpen: Boolean = false,
    onToggleFilmDrawer: () -> Unit = {},
    onOpenFilmDrawer: () -> Unit = {},
    onCloseFilmDrawer: () -> Unit = {},
    onOpenAlbum: () -> Unit,
    onShoot: () -> Unit,
    onFlip: () -> Unit
) {
    val film = state.currentFilm
    val c1Anim by animateColorAsState(film.c1, tween(400), label = "c1")
    val c2Anim by animateColorAsState(film.c2, tween(400), label = "c2")
    val btnAnim by animateColorAsState(film.activeShutterColor, tween(400), label = "btn")
    val chevronRot by animateFloatAsState(
        targetValue = if (isFilmDrawerOpen) 180f else 0f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "drawerChevron"
    )

    val flipIconRotState = animateFloatAsState(
        targetValue = state.flipTrigger * 180f,
        animationSpec = tween(500, easing = FastOutSlowInEasing),
        label = "flipIcon"
    )

    val thumbScale = remember { Animatable(1f) }
    LaunchedEffect(state.shots.size) {
        if (state.shots.isNotEmpty()) {
            thumbScale.animateTo(1.15f, tween(180))
            thumbScale.animateTo(1f, tween(220))
        }
    }

    val latestOpen by rememberUpdatedState(onOpenFilmDrawer)
    val latestClose by rememberUpdatedState(onCloseFilmDrawer)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .background(RetroCamColors.DeckBg)
            .drawBehind {
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.08f),
                        0.35f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.24f)
                    )
                )
            }
            .pointerInput(Unit) {
                var totalDragY = 0f
                detectVerticalDragGestures(
                    onDragStart = { totalDragY = 0f },
                    onVerticalDrag = { _, dragAmount -> totalDragY += dragAmount },
                    onDragEnd = {
                        if (totalDragY < -36f) latestOpen()
                        else if (totalDragY > 36f) latestClose()
                    }
                )
            }
            .navigationBarsPadding()
            .padding(bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 顶部双色胶卷指示条
        Row(
            modifier = Modifier
                .width(104.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(bottomStart = 3.dp, bottomEnd = 3.dp))
        ) {
            Box(Modifier.weight(1f).fillMaxHeight().background(c1Anim))
            Box(Modifier.weight(1f).fillMaxHeight().background(c2Anim))
        }

        Spacer(Modifier.height(8.dp))

        // 折叠抽屉快捷胶囊：显示当前胶卷名，轻点或上滑即可展开/收起胶卷抽屉
        val pct = (state.currentStrength * 100f).roundToInt()
        Row(
            modifier = Modifier
                .height(28.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    if (isFilmDrawerOpen) Color.White.copy(alpha = 0.11f)
                    else Color.White.copy(alpha = 0.055f)
                )
                .border(
                    width = 1.dp,
                    color = if (isFilmDrawerOpen) Color.White.copy(alpha = 0.26f) else Color.White.copy(alpha = 0.11f),
                    shape = RoundedCornerShape(14.dp)
                )
                .clickable(onClick = onToggleFilmDrawer)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(btnAnim)
            )
            Text(
                text = film.name,
                color = RetroCamColors.InkPrimary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 0.6.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (pct < 100) {
                Text(
                    text = "$pct%",
                    color = btnAnim,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
            Text(
                text = "⌃",
                color = RetroCamColors.InkSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.graphicsLayer { rotationZ = chevronRot }
            )
        }

        Spacer(Modifier.height(4.dp))

        // 主操作栏：相册缩略图 | 机械快门 | 翻转镜头
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(94.dp)
                .padding(horizontal = 34.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 左下角相册缩略图（后台异步冲洗时叠加轻量进度环）
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .graphicsLayer {
                        scaleX = thumbScale.value
                        scaleY = thumbScale.value
                        rotationZ = iconRotation()
                    }
                    .shadow(4.dp, RoundedCornerShape(12.dp))
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.35f))
                    .border(2.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .clickable(onClick = onOpenAlbum),
                contentAlignment = Alignment.Center
            ) {
                val latestThumb = state.shots.firstOrNull()?.thumbBitmap
                if (latestThumb != null) {
                    Image(
                        bitmap = latestThumb.asImageBitmap(),
                        contentDescription = "最新照片",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                if (state.pendingDevelopCount > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.38f)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = RetroCamColors.ActiveYellow,
                            strokeWidth = 2.dp
                        )
                    }
                }
            }

            // 中央金属滚花快门键
            MechanicalShutterButton(
                centerColor = btnAnim,
                onClick = onShoot
            )

            // 右下角前后摄切换
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.30f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                    .clickable(onClick = onFlip),
                contentAlignment = Alignment.Center
            ) {
                FlipCameraStrokeIcon(
                    tint = RetroCamColors.InkPrimary,
                    modifier = Modifier
                        .size(26.dp)
                        .graphicsLayer { rotationZ = flipIconRotState.value + iconRotation() }
                )
            }
        }
    }
}

/**
 * 浮层式胶卷抽屉（覆盖在取景框底部边缘，不改变 GLSurfaceView 高度，零闪烁零重建）
 */
@Composable
internal fun FilmDrawerPanel(
    state: RetroCamUiState,
    iconRotation: () -> Float = { 0f },
    onSelectCategory: (FilmCategory) -> Unit,
    onSelectFilm: (Int) -> Unit,
    onScrollSelectFilm: (Int) -> Unit = onSelectFilm,
    onOpenLibrary: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val latestClose by rememberUpdatedState(onClose)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .shadow(16.dp, RoundedCornerShape(22.dp))
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xF01B1B1D))
            .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(22.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .pointerInput(Unit) {
                var dragY = 0f
                detectVerticalDragGestures(
                    onDragStart = { dragY = 0f },
                    onVerticalDrag = { _, amount -> dragY += amount },
                    onDragEnd = { if (dragY > 42f) latestClose() }
                )
            }
            .padding(top = 6.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 顶部下滑收起抓手
        Box(
            modifier = Modifier
                .width(34.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color.White.copy(alpha = 0.24f))
                .clickable(onClick = onClose)
        )

        // 分类标签栏（支持窄屏/折叠屏外屏横向滚动防截断）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilmCategory.entries.forEach { cat ->
                val selected = state.selectedCategory == cat
                Box(
                    modifier = Modifier
                        .graphicsLayer { rotationZ = iconRotation() }
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) RetroCamColors.InkPrimary else Color.Transparent)
                        .clickable { onSelectCategory(cat) }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = cat.label,
                        color = if (selected) Color(0xFF111111) else RetroCamColors.InkSecondary,
                        fontSize = 10.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1
                    )
                }
            }
        }

        // 横向吸附胶卷条（支持滑停自动切卷）
        FilmStrip(
            films = state.allFilms,
            selectedCategory = state.selectedCategory,
            selectedFilmIndex = state.selectedFilmIndex,
            filmStrengths = state.filmStrengths,
            iconRotation = iconRotation,
            onSelectFilm = onSelectFilm,
            onScrollSelectFilm = onScrollSelectFilm,
            onOpenLibrary = onOpenLibrary
        )
    }
}

@Composable
private fun MechanicalShutterButton(
    centerColor: Color,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val innerScale by animateFloatAsState(if (pressed) 0.88f else 1f, tween(110), label = "shutterScale")

    Box(
        modifier = Modifier
            .size(86.dp)
            .shadow(10.dp, CircleShape)
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.sweepGradient(
                    listOf(
                        Color(0xFF8D8D8D), Color(0xFFEEEEEE), Color(0xFF7A7A7A),
                        Color(0xFFDCDCDC), Color(0xFF6F6F6F), Color(0xFFF2F2F2), Color(0xFF8D8D8D)
                    )
                )
            )
            val outerR = size.minDimension / 2f - 6.dp.toPx()
            drawCircle(Color(0xFF222222), radius = outerR)
            val tickCount = 45
            for (i in 0 until tickCount) {
                val angle = (i * (360f / tickCount)) * (PI / 180.0)
                val rIn = outerR - 9.dp.toPx()
                drawLine(
                    color = Color(0xFF424242),
                    start = Offset(center.x + (cos(angle) * rIn).toFloat(), center.y + (sin(angle) * rIn).toFloat()),
                    end = Offset(center.x + (cos(angle) * outerR).toFloat(), center.y + (sin(angle) * outerR).toFloat()),
                    strokeWidth = 2.dp.toPx()
                )
            }
        }

        Box(
            modifier = Modifier
                .size(56.dp)
                .graphicsLayer {
                    scaleX = innerScale
                    scaleY = innerScale
                }
                .shadow(4.dp, CircleShape)
                .clip(CircleShape)
                .background(centerColor)
                .drawBehind {
                    drawCircle(
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = 0.45f),
                            0.35f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.30f)
                        )
                    )
                }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FilmStrip(
    films: List<FilmSpec>,
    selectedCategory: FilmCategory,
    selectedFilmIndex: Int,
    filmStrengths: Map<String, Float>,
    iconRotation: () -> Float = { 0f },
    onSelectFilm: (Int) -> Unit,
    onScrollSelectFilm: (Int) -> Unit,
    onOpenLibrary: () -> Unit
) {
    val visibleEntries = remember(films, selectedCategory) {
        films.mapIndexedNotNull { idx, spec ->
            if (selectedCategory == FilmCategory.ALL || spec.category == selectedCategory) idx to spec else null
        }
    }
    val listState = rememberLazyListState()
    val snapBehavior = rememberSnapFlingBehavior(lazyListState = listState)

    val latestEntries by rememberUpdatedState(visibleEntries)
    val latestSelectedIndex by rememberUpdatedState(selectedFilmIndex)
    val latestOnScrollSelect by rememberUpdatedState(onScrollSelectFilm)

    // 首次展开抽屉时直接定位到当前胶卷，避免每次打开都从第 1 卷滚一遍
    var initialScrolled by remember { mutableStateOf(false) }

    var userDragged by remember { mutableStateOf(false) }
    LaunchedEffect(listState.interactionSource) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                userDragged = true
            }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { inProgress ->
                if (!inProgress && userDragged) {
                    userDragged = false
                    val layoutInfo = listState.layoutInfo
                    val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2
                    val centered = layoutInfo.visibleItemsInfo.minByOrNull { item ->
                        abs((item.offset + item.size / 2) - viewportCenter)
                    }
                    val idx = centered?.index
                    if (idx != null && idx in latestEntries.indices) {
                        val realIdx = latestEntries[idx].first
                        if (realIdx != latestSelectedIndex) {
                            latestOnScrollSelect(realIdx)
                        }
                    }
                }
            }
    }

    LaunchedEffect(selectedFilmIndex, selectedCategory) {
        val pos = visibleEntries.indexOfFirst { it.first == selectedFilmIndex }
        if (pos >= 0) {
            if (!initialScrolled) {
                initialScrolled = true
                listState.scrollToItem(pos)
            } else {
                listState.animateScrollToItem(pos)
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val sidePadding = (maxWidth - 66.dp) / 2
        LazyRow(
            state = listState,
            flingBehavior = snapBehavior,
            contentPadding = PaddingValues(horizontal = sidePadding, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            itemsIndexed(visibleEntries, key = { _, pair -> pair.second.lutId }) { _, (realIndex, spec) ->
                val isSelected = realIndex == selectedFilmIndex
                val yOffset by animateDpAsState(if (isSelected) (-3).dp else 0.dp, tween(220), label = "lift")
                val itemAlpha by animateFloatAsState(if (isSelected) 1f else 0.55f, tween(220), label = "alpha")

                Column(
                    modifier = Modifier
                        .width(66.dp)
                        .offset(y = yOffset)
                        .alpha(itemAlpha)
                        .clickable { onSelectFilm(realIndex) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 58.dp, height = 62.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isSelected) Color.White.copy(alpha = 0.08f) else Color.Transparent)
                            .then(
                                if (isSelected) Modifier.border(2.dp, RetroCamColors.InkPrimary, RoundedCornerShape(14.dp))
                                else Modifier
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(modifier = Modifier.graphicsLayer { rotationZ = iconRotation() }) {
                            FilmCanisterIcon(film = spec)
                        }
                        val pct = ((filmStrengths[spec.lutId] ?: 1f) * 100f).roundToInt()
                        if (isSelected && pct < 100) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(3.dp)
                                    .graphicsLayer { rotationZ = iconRotation() }
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(Color.Black.copy(alpha = 0.72f))
                                    .padding(horizontal = 3.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = "$pct%",
                                    color = spec.activeShutterColor,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                    Text(
                        text = spec.name,
                        color = RetroCamColors.InkPrimary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Clip
                    )
                }
            }

            item(key = "film_library") {
                Column(
                    modifier = Modifier
                        .width(66.dp)
                        .alpha(0.6f)
                        .clickable(onClick = onOpenLibrary),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .padding(3.dp)
                            .size(width = 52.dp, height = 56.dp)
                            .drawBehind {
                                drawRoundRect(
                                    color = RetroCamColors.InkSecondary,
                                    cornerRadius = CornerRadius(14.dp.toPx()),
                                    style = Stroke(
                                        width = 1.5.dp.toPx(),
                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                                    )
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "＋",
                            color = RetroCamColors.InkPrimary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Light,
                            modifier = Modifier.graphicsLayer { rotationZ = iconRotation() }
                        )
                    }
                    Text("胶卷库", color = RetroCamColors.InkPrimary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
