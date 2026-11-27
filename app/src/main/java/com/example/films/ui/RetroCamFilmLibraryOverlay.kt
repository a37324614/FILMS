package com.example.films.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.films.data.CubeLutConverter
import com.example.films.model.FilmCategory
import com.example.films.model.FilmSpec
import kotlin.math.roundToInt

private data class CanisterTheme(val c1: Color, val c2: Color, val c3: Color)

private val CANISTER_THEMES = listOf(
    CanisterTheme(Color(0xFF1F1F23), Color(0xFFFF8A2A), Color(0xFFF2F0EA)), // 暖橙暗黑
    CanisterTheme(Color(0xFF0A7D3B), Color(0xFFF2F2F2), Color(0xFF0A7D3B)), // 富士经典绿
    CanisterTheme(Color(0xFFFFCF1F), Color(0xFFE2231A), Color(0xFFFFFFFF)), // 柯达黄红
    CanisterTheme(Color(0xFF1B2838), Color(0xFF38BDF8), Color(0xFFE0F2FE)), // 映画冷蓝
    CanisterTheme(Color(0xFF2D1B2E), Color(0xFFE879F9), Color(0xFFFDF4FF)), // 霓虹紫红
    CanisterTheme(Color(0xFF161616), Color(0xFFE5E5E5), Color(0xFF161616))  // 黑白纪实
)

@Composable
internal fun RetroCamFilmLibraryOverlay(
    customFilms: List<FilmSpec>,
    isImporting: Boolean,
    onClose: () -> Unit,
    onImportCube: (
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
    ) -> Unit,
    onSelectCustomFilm: (String) -> Unit,
    onDeleteCustomFilm: (String) -> Unit
) {
    val context = LocalContext.current

    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var pickedFileName by remember { mutableStateOf<String?>(null) }
    var filmName by remember { mutableStateOf("") }
    var brandName by remember { mutableStateOf("CUSTOM") }
    var category by remember { mutableStateOf(FilmCategory.NEG) }
    var themeIdx by remember { mutableIntStateOf(0) }

    var halation by remember { mutableFloatStateOf(0.22f) }
    var bloom by remember { mutableFloatStateOf(0.22f) }
    var grain by remember { mutableFloatStateOf(0.22f) }
    var leak by remember { mutableFloatStateOf(0.10f) }
    var vignette by remember { mutableFloatStateOf(0.30f) }
    var evBias by remember { mutableFloatStateOf(-0.2f) }

    // Android 对 .cube 无标准 MIME，必须传 */* 才能在文件管理器中可选
    val cubePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pickedUri = uri
            val base = CubeLutConverter.readDisplayName(context, uri)
            pickedFileName = "$base.cube"
            filmName = base.uppercase().take(16)
        }
    }

    val theme = CANISTER_THEMES[themeIdx]

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFA0A0A0C))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 顶栏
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
                    Text("‹", color = RetroCamColors.InkPrimary, fontSize = 22.sp, fontWeight = FontWeight.Light)
                }

                Text(
                    text = "胶卷库 · .CUBE 导入",
                    color = RetroCamColors.InkPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp
                )

                Spacer(Modifier.size(40.dp))
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 卡片 1：导入 .cube 并定制光学配方
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(RetroCamColors.DeckBg)
                        .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(22.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("制作自定义胶卷", color = RetroCamColors.InkPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text("支持 3D / 1D .cube，自动转为 64³ 硬件级色表", color = RetroCamColors.InkSecondary, fontSize = 11.sp)
                        }
                        // 实时预览定制中的胶卷筒外观
                        FilmCanisterIcon(
                            film = FilmSpec(
                                lutId = "preview",
                                brand = brandName.ifBlank { "CUSTOM" },
                                name = filmName.ifBlank { "LUT" },
                                iso = 400,
                                category = category,
                                c1 = theme.c1, c2 = theme.c2, c3 = theme.c3,
                                grain = grain, leak = leak, vignette = vignette
                            )
                        )
                    }

                    // 选择 .cube 文件按钮
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(RetroCamColors.SurfaceElevated)
                            .border(
                                1.dp,
                                if (pickedUri != null) theme.c2.copy(alpha = 0.7f) else RetroCamColors.HairlineBorder,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable(enabled = !isImporting) { cubePicker.launch(arrayOf("*/*")) }
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = pickedFileName ?: "选择手机里的 .cube 滤镜文件…",
                            color = if (pickedFileName != null) RetroCamColors.InkPrimary else RetroCamColors.InkSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.10f))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(if (pickedUri != null) "重选" else "浏览", color = RetroCamColors.InkPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    // 名称与品牌输入
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DarkroomTextField(
                            label = "胶卷名称",
                            value = filmName,
                            placeholder = "例如 CINESTILL 800T",
                            onValueChange = { filmName = it.take(18) },
                            modifier = Modifier.weight(1.4f)
                        )
                        DarkroomTextField(
                            label = "品牌标记",
                            value = brandName,
                            placeholder = "CUSTOM",
                            onValueChange = { brandName = it.take(10) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // 分类与筒身配色
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(FilmCategory.NEG, FilmCategory.SLIDE, FilmCategory.BW, FilmCategory.CREATIVE).forEach { cat ->
                                val selected = category == cat
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (selected) RetroCamColors.InkPrimary else RetroCamColors.SurfaceElevated)
                                        .clickable { category = cat }
                                        .padding(horizontal = 9.dp, vertical = 5.dp)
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

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CANISTER_THEMES.forEachIndexed { idx, t ->
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(t.c2)
                                        .border(
                                            width = if (idx == themeIdx) 2.dp else 1.dp,
                                            color = if (idx == themeIdx) RetroCamColors.InkPrimary else Color.White.copy(alpha = 0.25f),
                                            shape = CircleShape
                                        )
                                        .clickable { themeIdx = idx }
                                )
                            }
                        }
                    }

                    // 光学配方滑块
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        RecipeSliderRow("红晕 Halation", halation, 0f..1f, theme.c2, "${(halation * 100).roundToInt()}%") { halation = it }
                        RecipeSliderRow("黑柔 Bloom", bloom, 0f..1f, theme.c2, "${(bloom * 100).roundToInt()}%") { bloom = it }
                        RecipeSliderRow("胶片颗粒", grain, 0f..1f, theme.c2, "${(grain * 100).roundToInt()}%") { grain = it }
                        RecipeSliderRow("暖色漏光", leak, 0f..1f, theme.c2, "${(leak * 100).roundToInt()}%") { leak = it }
                        RecipeSliderRow("镜头暗角", vignette, 0f..1f, theme.c2, "${(vignette * 100).roundToInt()}%") { vignette = it }
                        val evText = String.format("%+.1f EV", evBias)
                        RecipeSliderRow("曝光补偿", evBias, -1.0f..1.0f, theme.c2, evText) { evBias = it }
                    }

                    // 导入提交按钮
                    val canSubmit = pickedUri != null && !isImporting
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (canSubmit) theme.c2 else RetroCamColors.SurfaceElevated)
                            .border(
                                1.dp,
                                if (canSubmit) Color.White.copy(alpha = 0.25f) else RetroCamColors.HairlineBorder,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable(enabled = canSubmit) {
                                val uri = pickedUri ?: return@clickable
                                onImportCube(
                                    uri,
                                    filmName.ifBlank { pickedFileName?.substringBeforeLast('.') ?: "CUSTOM" },
                                    brandName.ifBlank { "CUSTOM" }.uppercase(),
                                    category,
                                    theme.c1, theme.c2, theme.c3,
                                    halation, bloom, grain, leak, vignette, evBias
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isImporting) "正在转换 .cube 色彩表…" else "生成胶卷并立即装机",
                            color = if (canSubmit) Color(0xFF111111) else RetroCamColors.InkSecondary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }

                // 卡片 2：已导入的自定义胶卷列表
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(RetroCamColors.DeckBg)
                        .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(22.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("已导入的胶卷", color = RetroCamColors.InkPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text("${customFilms.size} 卷", color = RetroCamColors.InkSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }

                    if (customFilms.isEmpty()) {
                        Text(
                            text = "还没有导入自定义胶卷，点击上方“浏览”选择任意 .cube 文件即可。",
                            color = RetroCamColors.InkSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    } else {
                        customFilms.forEach { spec ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(RetroCamColors.SurfaceElevated)
                                    .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(14.dp))
                                    .clickable { onSelectCustomFilm(spec.lutId) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                FilmCanisterIcon(film = spec)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(spec.name, color = RetroCamColors.InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        text = "${spec.brand} · ${spec.category.label} · 红晕${(spec.halation * 100).roundToInt()}%",
                                        color = RetroCamColors.InkSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF2B191A))
                                        .border(1.dp, Color(0x4DFF5A52), RoundedCornerShape(10.dp))
                                        .clickable { onDeleteCustomFilm(spec.lutId) }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text("删除", color = RetroCamColors.DangerRed, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun DarkroomTextField(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = RetroCamColors.InkSecondary, fontSize = 10.sp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(RetroCamColors.SurfaceElevated)
                .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            if (value.isEmpty()) {
                Text(placeholder, color = RetroCamColors.InkSecondary.copy(alpha = 0.45f), fontSize = 12.sp, maxLines = 1)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = RetroCamColors.InkPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                cursorBrush = SolidColor(RetroCamColors.ActiveYellow),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun RecipeSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    displayValue: String,
    onChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(34.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(label, color = RetroCamColors.InkSecondary, fontSize = 11.sp, modifier = Modifier.width(82.dp))
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = RetroCamColors.InkPrimary,
                activeTrackColor = accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f)
            )
        )
        Text(
            text = displayValue,
            color = RetroCamColors.InkPrimary,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.width(50.dp)
        )
    }
}