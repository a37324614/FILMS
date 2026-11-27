package com.example.films.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.films.data.RetroCamPhotoProcessor
import com.example.films.model.AspectRatioMode
import com.example.films.model.FilmSpec
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
internal fun RetroCamImportOverlay(
    uri: Uri,
    allFilms: List<FilmSpec>,
    initialFilmIndex: Int,
    initialStrength: Float,
    initialShowDate: Boolean,
    isSaving: Boolean,
    onClose: () -> Unit,
    onConfirmSave: (
        film: FilmSpec,
        strength: Float,
        ratioMode: AspectRatioMode?,
        showDate: Boolean
    ) -> Unit
) {
    val context = LocalContext.current

    var selectedIdx by remember(uri) { mutableIntStateOf(initialFilmIndex.coerceIn(allFilms.indices)) }
    var strength by remember(uri) { mutableFloatStateOf(initialStrength) }
    var ratioMode by remember(uri) { mutableStateOf<AspectRatioMode?>(null) } // null = 保持原图比例
    var showDate by remember(uri) { mutableStateOf(initialShowDate) }
    val previewTimestamp = remember(uri) { System.currentTimeMillis() }

    var sourceBitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var renderedBitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var isRendering by remember(uri) { mutableStateOf(false) }

    val film = allFilms[selectedIdx.coerceIn(allFilms.indices)]

    // 1. 解码轻量预览底图
    LaunchedEffect(uri) {
        sourceBitmap = RetroCamPhotoProcessor.decodeOrientedFromUri(context, uri, maxEdge = 960)
    }

    // 2. 任意参数变化时防抖 45ms 后走 5-Pass GPU 管线实时渲染预览
    LaunchedEffect(sourceBitmap, film, strength, ratioMode, showDate) {
        val src = sourceBitmap ?: return@LaunchedEffect
        isRendering = true
        delay(45)
        renderedBitmap = RetroCamPhotoProcessor.renderImportPreview(
            context = context,
            sourceBitmap = src,
            film = film,
            strength = strength,
            ratioMode = ratioMode,
            showDate = showDate,
            timestamp = previewTimestamp
        )
        isRendering = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFA09090B))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .statusBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 顶栏：取消 | 标题 | 冲洗保存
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
                        .height(36.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(RetroCamColors.SurfaceElevated)
                        .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(18.dp))
                        .clickable(enabled = !isSaving, onClick = onClose)
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("取消", color = RetroCamColors.InkPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }

                Text(
                    text = "暗房冲洗",
                    color = RetroCamColors.InkPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp
                )

                val canSave = sourceBitmap != null && !isSaving
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (canSave) film.activeShutterColor else RetroCamColors.SurfaceElevated)
                        .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(18.dp))
                        .clickable(enabled = canSave) {
                            onConfirmSave(film, strength, ratioMode, showDate)
                        }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isSaving) "冲洗中…" else "冲洗保存",
                        color = if (canSave) Color(0xFF111111) else RetroCamColors.InkSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            // 中央预览画布
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                val bmp = renderedBitmap ?: sourceBitmap
                if (bmp != null) {
                    val imgRatio = (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.4f, 2.5f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(imgRatio, matchHeightConstraintsFirst = imgRatio < 1f)
                            .shadow(24.dp, RoundedCornerShape(8.dp))
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "旧照冲洗预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    Text("正在读取原图…", color = RetroCamColors.InkSecondary, fontSize = 13.sp)
                }

                if (isRendering || isSaving) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (isSaving) "高清冲洗中…" else "渲染中…",
                            color = RetroCamColors.InkPrimary,
                            fontSize = 10.sp
                        )
                    }
                }
            }

            // 底部暗房调参底座
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                    .background(RetroCamColors.DeckBg)
                    .border(
                        1.dp,
                        Color.White.copy(alpha = 0.08f),
                        RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
                    )
                    .navigationBarsPadding()
                    .padding(top = 12.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 画幅裁切 + 日期水印行
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val ratioOptions: List<Pair<String, AspectRatioMode?>> = listOf(
                            "原图" to null,
                            "3:4" to AspectRatioMode.R3_4,
                            "1:1" to AspectRatioMode.R1_1,
                            "9:16" to AspectRatioMode.R9_16,
                            "4:3" to AspectRatioMode.R4_3
                        )
                        ratioOptions.forEach { (label, mode) ->
                            val selected = ratioMode == mode
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) RetroCamColors.InkPrimary else RetroCamColors.SurfaceElevated)
                                    .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(10.dp))
                                    .clickable { ratioMode = mode }
                                    .padding(horizontal = 9.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) Color(0xFF111111) else RetroCamColors.InkSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (showDate) RetroCamColors.DateOrange else RetroCamColors.SurfaceElevated)
                            .border(
                                1.dp,
                                if (showDate) RetroCamColors.DateOrange else RetroCamColors.HairlineBorder,
                                RoundedCornerShape(12.dp)
                            )
                            .clickable { showDate = !showDate }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "DATE",
                            color = if (showDate) Color(0xFF1A1A1A) else RetroCamColors.InkPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.8.sp
                        )
                    }
                }

                // 影响度滑块
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "影响度 ${(strength * 100f).roundToInt()}%",
                        color = film.activeShutterColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.width(74.dp)
                    )
                    Slider(
                        value = strength,
                        onValueChange = { strength = it },
                        valueRange = 0f..1f,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = RetroCamColors.InkPrimary,
                            activeTrackColor = film.activeShutterColor,
                            inactiveTrackColor = Color.White.copy(alpha = 0.16f)
                        )
                    )
                }

                // 全部胶卷选择条（含导入的 .cube 自定义卷）
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(allFilms, key = { _, s -> s.lutId }) { idx, spec ->
                        val isSelected = idx == selectedIdx
                        Column(
                            modifier = Modifier
                                .width(64.dp)
                                .alpha(if (isSelected) 1f else 0.55f)
                                .clickable { selectedIdx = idx },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(width = 56.dp, height = 60.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isSelected) Color.White.copy(alpha = 0.08f) else Color.Transparent)
                                    .then(
                                        if (isSelected) Modifier.border(2.dp, RetroCamColors.InkPrimary, RoundedCornerShape(14.dp))
                                        else Modifier
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                FilmCanisterIcon(film = spec)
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
                }
            }
        }
    }
}