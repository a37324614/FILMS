package com.example.films.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.films.data.RetroCamPhotoProcessor
import com.example.films.model.CapturedShot
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler

@Composable
internal fun RetroCamAlbumOverlay(
    shots: List<CapturedShot>,
    initialShotId: Long?,
    onClose: () -> Unit,
    onImportPhoto: () -> Unit,
    onToggleFavorite: (Long) -> Unit,
    onShare: (CapturedShot) -> Unit,
    onDelete: (Long) -> Unit
) {
    if (shots.isEmpty()) {
        // 空相册暗房引导：直接提供导入旧照入口
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xF709090B))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(RetroCamColors.SurfaceElevated)
                        .border(1.dp, RetroCamColors.HairlineBorder, CircleShape)
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center
                ) {
                    BackChevronIcon(tint = RetroCamColors.InkPrimary)
                }
                Text("暗房相册", color = RetroCamColors.InkPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.size(40.dp))
            }

            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("还没有冲洗过的胶片照片", color = RetroCamColors.InkSecondary, fontSize = 13.sp)
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(RetroCamColors.SurfaceElevated)
                        .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(16.dp))
                        .clickable(onClick = onImportPhoto)
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                ) {
                    Text("＋ 从手机相册导入旧照冲洗", color = RetroCamColors.InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        return
    }
    val startIdx = remember(initialShotId) {
        shots.indexOfFirst { it.id == initialShotId }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = startIdx) { shots.size }
    val stripState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val safeIndex = pagerState.currentPage.coerceIn(0, shots.lastIndex)
    val currentShot = shots[safeIndex]
    var pendingDeleteId by remember { mutableStateOf<Long?>(null) }

    BackHandler(enabled = pendingDeleteId != null) {
        pendingDeleteId = null
    }

    // 翻页时同步滚动底部缩略条
    LaunchedEffect(safeIndex) {
        if (shots.size > 1) {
            stripState.animateScrollToItem(safeIndex)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xF709090B))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .statusBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. 顶栏：边框返回键 | 胶卷信息胶囊 | 页码胶囊
            AlbumTopBar(
                shot = currentShot,
                onClose = onClose,
                onImportPhoto = onImportPhoto
            )

            // 2. 中间可左右滑动的高清成片画布
            HorizontalPager(
                state = pagerState,
                pageSpacing = 16.dp,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) { page ->
                val shot = shots.getOrNull(page)
                if (shot != null) {
                    AlbumPhotoPage(
                        shot = shot,
                        playDevelopAnim = (page == startIdx)
                    )
                }
            }

            // 3. 底部暗房控制底座（与相机机身保持同一套设计语言）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                    .background(RetroCamColors.DeckBg)
                    .border(
                        width = 1.dp,
                        color = Color.White.copy(alpha = 0.08f),
                        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
                    )
                    .navigationBarsPadding()
                    .padding(top = 12.dp, bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // 底部缩略图胶片条（超过 1 张时展示，点选快速跳页）
                if (shots.size > 1) {
                    LazyRow(
                        state = stripState,
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                    ) {
                        itemsIndexed(shots, key = { _, s -> s.id }) { idx, item ->
                            val selected = idx == safeIndex
                            Box(
                                modifier = Modifier
                                    .size(width = 44.dp, height = 54.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF121214))
                                    .border(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) currentShot.film.activeShutterColor else Color.White.copy(alpha = 0.16f),
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable {
                                        scope.launch { pagerState.animateScrollToPage(idx) }
                                    }
                            ) {
                                item.thumbBitmap?.let { bmp ->
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                if (item.isFavorite) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(3.dp)
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(RetroCamColors.DangerRed)
                                    )
                                }
                            }
                        }
                    }
                }

                // 状态提示条（画幅 · 拍摄时间 · 已存相册标记）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${(safeIndex + 1).toString().padStart(2, '0')}/${shots.size.toString().padStart(2, '0')} · ${currentShot.ratioMode.label} · ISO ${currentShot.film.iso} · ${currentShot.formattedTime()}",
                        color = RetroCamColors.InkSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1B2B1F))
                            .border(1.dp, Color(0x446EE787), RoundedCornerShape(10.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF6EE787))
                        )
                        Text(
                            text = if (currentShot.savedUri != null) "已存系统相册" else "临时缓存",
                            color = Color(0xFFB7F4C4),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // 带边框与矢量图标的操作按钮行
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val isFav = currentShot.isFavorite
                    AlbumActionButton(
                        label = if (isFav) "已收藏" else "收藏",
                        containerColor = if (isFav) Color(0xFF2D1B1C) else RetroCamColors.SurfaceElevated,
                        borderColor = if (isFav) Color(0x66FF5A52) else RetroCamColors.HairlineBorder,
                        contentColor = if (isFav) RetroCamColors.DangerRed else RetroCamColors.InkPrimary,
                        modifier = Modifier.weight(1f),
                        onClick = { onToggleFavorite(currentShot.id) }
                    ) { tint ->
                        HeartStrokeIcon(filled = isFav, tint = tint)
                    }

                    AlbumActionButton(
                        label = "分享",
                        containerColor = RetroCamColors.SurfaceElevated,
                        borderColor = RetroCamColors.HairlineBorder,
                        contentColor = RetroCamColors.InkPrimary,
                        modifier = Modifier.weight(1f),
                        onClick = { onShare(currentShot) }
                    ) { tint ->
                        ShareStrokeIcon(tint = tint)
                    }

                    AlbumActionButton(
                        label = "删除",
                        containerColor = Color(0xFF26191A),
                        borderColor = Color(0x4DFF5A52),
                        contentColor = RetroCamColors.DangerRed,
                        modifier = Modifier.weight(1f),
                        onClick = { pendingDeleteId = currentShot.id }
                    ) { tint ->
                        TrashStrokeIcon(tint = tint)
                    }
                }
            }
        }

        // 暗房风格防误删确认弹窗
        AnimatedVisibility(
            visible = pendingDeleteId != null,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.65f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { pendingDeleteId = null }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .width(290.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(RetroCamColors.DeckBg)
                        .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(20.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "删除这张胶片照片？",
                        color = RetroCamColors.InkPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "将同时从系统相册中移除，操作不可撤销。",
                        color = RetroCamColors.InkSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(18.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(RetroCamColors.SurfaceElevated)
                                .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(12.dp))
                                .clickable { pendingDeleteId = null },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("取消", color = RetroCamColors.InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF3A1B1C))
                                .border(1.dp, Color(0x80FF5A52), RoundedCornerShape(12.dp))
                                .clickable {
                                    val id = pendingDeleteId
                                    pendingDeleteId = null
                                    if (id != null) onDelete(id)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("确认删除", color = RetroCamColors.DangerRed, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumTopBar(
    shot: CapturedShot,
    onClose: () -> Unit,
    onImportPhoto: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(RetroCamColors.SurfaceElevated)
                .border(1.dp, RetroCamColors.HairlineBorder, CircleShape)
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center
        ) {
            BackChevronIcon(tint = RetroCamColors.InkPrimary)
        }

        Row(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(horizontal = 10.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(RetroCamColors.SurfaceElevated.copy(alpha = 0.85f))
                .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(16.dp))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(shot.film.c2)
                    .border(0.8.dp, Color.White.copy(alpha = 0.5f), CircleShape)
            )
            Text(
                text = "${shot.film.brand} ${shot.film.name}",
                color = RetroCamColors.InkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // 右上角：导入旧照重新冲洗
        Box(
            modifier = Modifier
                .height(34.dp)
                .clip(RoundedCornerShape(17.dp))
                .background(RetroCamColors.SurfaceElevated)
                .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(17.dp))
                .clickable(onClick = onImportPhoto)
                .padding(horizontal = 11.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "＋ 导入",
                color = RetroCamColors.InkPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun AlbumPhotoPage(
    shot: CapturedShot,
    playDevelopAnim: Boolean
) {
    val context = LocalContext.current
    var highResBitmap by remember(shot.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(shot.id, shot.savedUri) {
        highResBitmap = shot.savedUri?.let { RetroCamPhotoProcessor.loadPreviewBitmap(context, it) }
    }

    val devProgress = remember(shot.id) { Animatable(if (playDevelopAnim) 0f else 1f) }
    LaunchedEffect(shot.id) {
        if (playDevelopAnim) {
            devProgress.animateTo(1f, tween(850, easing = FastOutSlowInEasing))
        }
    }

    val displayBmp = highResBitmap ?: shot.thumbBitmap

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        if (displayBmp != null) {
            val imgRatio = (displayBmp.width.toFloat() / displayBmp.height.toFloat()).coerceIn(0.4f, 2.5f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(imgRatio, matchHeightConstraintsFirst = imgRatio < 1f)
                    .graphicsLayer { alpha = 0.45f + 0.55f * devProgress.value }
                    .shadow(24.dp, RoundedCornerShape(8.dp))
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
            ) {
                Image(
                    bitmap = displayBmp.asImageBitmap(),
                    contentDescription = "胶片成片",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
                if (devProgress.value < 0.99f) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(Color(0xFFFFE4B5).copy(alpha = (1f - devProgress.value) * 0.55f))
                    )
                }
            }
        } else {
            Text("正在显影…", color = RetroCamColors.InkSecondary, fontSize = 13.sp)
        }
    }
}

@Composable
private fun AlbumActionButton(
    label: String,
    containerColor: Color,
    borderColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit
) {
    Row(
        modifier = modifier
            .height(46.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(containerColor)
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon(contentColor)
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            color = contentColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

/* ==================== 相册专用矢量图标 ==================== */

@Composable
private fun BackChevronIcon(tint: Color, modifier: Modifier = Modifier.size(18.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.62f, h * 0.20f)
            lineTo(w * 0.32f, h * 0.50f)
            lineTo(w * 0.62f, h * 0.80f)
        }
        drawPath(path, tint, style = Stroke(w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun HeartStrokeIcon(filled: Boolean, tint: Color, modifier: Modifier = Modifier.size(17.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.50f, h * 0.84f)
            cubicTo(w * 0.12f, h * 0.60f, w * 0.08f, h * 0.28f, w * 0.30f, h * 0.20f)
            cubicTo(w * 0.42f, h * 0.16f, w * 0.50f, h * 0.28f, w * 0.50f, h * 0.32f)
            cubicTo(w * 0.50f, h * 0.28f, w * 0.58f, h * 0.16f, w * 0.70f, h * 0.20f)
            cubicTo(w * 0.92f, h * 0.28f, w * 0.88f, h * 0.60f, w * 0.50f, h * 0.84f)
            close()
        }
        drawPath(
            path = path,
            color = tint,
            style = if (filled) Fill else Stroke(w * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun ShareStrokeIcon(tint: Color, modifier: Modifier = Modifier.size(17.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sw = w * 0.10f
        val stroke = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // 向上分享箭头
        drawLine(tint, Offset(w * 0.50f, h * 0.62f), Offset(w * 0.50f, h * 0.14f), sw, StrokeCap.Round)
        val arrow = Path().apply {
            moveTo(w * 0.30f, h * 0.34f)
            lineTo(w * 0.50f, h * 0.14f)
            lineTo(w * 0.70f, h * 0.34f)
        }
        drawPath(arrow, tint, style = stroke)
        // 底部托盘框
        val tray = Path().apply {
            moveTo(w * 0.18f, h * 0.54f)
            lineTo(w * 0.18f, h * 0.84f)
            lineTo(w * 0.82f, h * 0.84f)
            lineTo(w * 0.82f, h * 0.54f)
        }
        drawPath(tray, tint, style = stroke)
    }
}

@Composable
private fun TrashStrokeIcon(tint: Color, modifier: Modifier = Modifier.size(17.dp)) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sw = w * 0.10f
        val stroke = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // 盖子与提手
        drawLine(tint, Offset(w * 0.16f, h * 0.26f), Offset(w * 0.84f, h * 0.26f), sw, StrokeCap.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.36f, h * 0.13f),
            size = Size(w * 0.28f, h * 0.13f),
            cornerRadius = CornerRadius(w * 0.05f),
            style = stroke
        )
        // 桶身
        val body = Path().apply {
            moveTo(w * 0.24f, h * 0.26f)
            lineTo(w * 0.30f, h * 0.86f)
            lineTo(w * 0.70f, h * 0.86f)
            lineTo(w * 0.76f, h * 0.26f)
        }
        drawPath(body, tint, style = stroke)
        drawLine(tint, Offset(w * 0.42f, h * 0.44f), Offset(w * 0.44f, h * 0.72f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.58f, h * 0.44f), Offset(w * 0.56f, h * 0.72f), sw, StrokeCap.Round)
    }
}