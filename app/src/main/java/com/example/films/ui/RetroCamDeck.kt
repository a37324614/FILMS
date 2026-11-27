package com.example.films.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
internal fun CameraDeck(
    state: RetroCamUiState,
    onOpenAlbum: () -> Unit,
    onShoot: () -> Unit,
    onFlip: () -> Unit,
    onSelectCategory: (FilmCategory) -> Unit,
    onSelectFilm: (Int) -> Unit,
    onOpenLibrary: () -> Unit
) {
    val film = state.currentFilm
    val c1Anim by animateColorAsState(film.c1, tween(400), label = "c1")
    val c2Anim by animateColorAsState(film.c2, tween(400), label = "c2")
    val btnAnim by animateColorAsState(film.activeShutterColor, tween(400), label = "btn")

    val flipIconRot by animateFloatAsState(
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp))
            .background(RetroCamColors.DeckBg)
            .drawBehind {
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.08f),
                        0.3f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.22f)
                    )
                )
            }
            .navigationBarsPadding()
            .padding(bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 顶部双色胶卷指示条
        Row(
            modifier = Modifier
                .width(110.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(bottomStart = 3.dp, bottomEnd = 3.dp))
        ) {
            Box(Modifier.weight(1f).fillMaxHeight().background(c1Anim))
            Box(Modifier.weight(1f).fillMaxHeight().background(c2Anim))
        }

        Spacer(Modifier.height(10.dp))

        // 主操作栏：相册缩略图 | 机械快门 | 翻转镜头
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(98.dp)
                .padding(horizontal = 34.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 左下角相册缩略图
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .graphicsLayer {
                        scaleX = thumbScale.value
                        scaleY = thumbScale.value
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
                if (state.shots.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(Color(0xFFFF3B30))
                            .padding(horizontal = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = state.shots.size.toString(),
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold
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
                        .graphicsLayer { rotationZ = flipIconRot }
                )
            }
        }

        // 单行极简胶卷标题
        Row(
            modifier = Modifier.height(24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = film.brand,
                color = RetroCamColors.InkSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.sp
            )
            Text(
                text = film.name,
                color = RetroCamColors.InkPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp
            )
        }

        // 分类标签栏
        Row(
            modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FilmCategory.entries.forEach { cat ->
                val selected = state.selectedCategory == cat
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) RetroCamColors.InkPrimary else Color.Transparent)
                        .clickable { onSelectCategory(cat) }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = cat.label,
                        color = if (selected) Color(0xFF111111) else RetroCamColors.InkSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }

        // 横向吸附胶卷条
        FilmStrip(
            films = state.allFilms,
            selectedCategory = state.selectedCategory,
            selectedFilmIndex = state.selectedFilmIndex,
            filmStrengths = state.filmStrengths,
            onSelectFilm = onSelectFilm,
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
    onSelectFilm: (Int) -> Unit,
    onOpenLibrary: () -> Unit
) {
    val visibleEntries = remember(films, selectedCategory) {
        films.mapIndexedNotNull { idx, spec ->
            if (selectedCategory == FilmCategory.ALL || spec.category == selectedCategory) idx to spec else null
        }
    }
    val listState = rememberLazyListState()
    val snapBehavior = rememberSnapFlingBehavior(lazyListState = listState)

    LaunchedEffect(selectedFilmIndex, selectedCategory) {
        val pos = visibleEntries.indexOfFirst { it.first == selectedFilmIndex }
        if (pos >= 0) {
            listState.animateScrollToItem(pos)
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
                        FilmCanisterIcon(film = spec)
                        if (isSelected) {
                            val pct = ((filmStrengths[spec.lutId] ?: 1f) * 100f).roundToInt()
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(3.dp)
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
                        Text("＋", color = RetroCamColors.InkPrimary, fontSize = 22.sp, fontWeight = FontWeight.Light)
                    }
                    Text("胶卷库", color = RetroCamColors.InkPrimary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}