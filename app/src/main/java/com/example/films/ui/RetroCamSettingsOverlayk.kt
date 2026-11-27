package com.example.films.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.films.model.DateYearMode
import com.example.films.model.PolaroidFrameMode
import com.example.films.model.RetroCamSettings

@Composable
internal fun RetroCamSettingsOverlay(
    settings: RetroCamSettings,
    onClose: () -> Unit,
    onUpdateSettings: ((RetroCamSettings) -> RetroCamSettings) -> Unit,
    onTestShutterSound: () -> Unit
) {
    val nowTs = remember { System.currentTimeMillis() }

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
                    text = "相机设置",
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
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 卡片 1：复古日期水印年份
                SettingsCard(title = "日期水印年份", subtitle = "开启顶部 DATE 水印时生效，实时同步取景与成片") {
                    // 实时液晶日期预览窗
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF0E0E10))
                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = settings.formatDateStamp(nowTs),
                            style = TextStyle(
                                color = RetroCamColors.DateOrange,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                letterSpacing = 2.sp,
                                shadow = Shadow(color = RetroCamColors.DateOrange, blurRadius = 14f)
                            )
                        )
                    }

                    // 年份快捷胶囊
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        DateYearMode.entries.forEach { mode ->
                            val selected = settings.dateYearMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) RetroCamColors.DateOrange else RetroCamColors.SurfaceElevated)
                                    .border(
                                        1.dp,
                                        if (selected) RetroCamColors.DateOrange else RetroCamColors.HairlineBorder,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { onUpdateSettings { it.copy(dateYearMode = mode) } },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = mode.label,
                                    color = if (selected) Color(0xFF161616) else RetroCamColors.InkPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium
                                )
                            }
                        }
                    }

                    // 选中“自定义”时显示年份步进器
                    if (settings.dateYearMode == DateYearMode.CUSTOM) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(RetroCamColors.SurfaceElevated)
                                .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("自定义年份", color = RetroCamColors.InkSecondary, fontSize = 12.sp)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                YearStepButton("−") {
                                    onUpdateSettings { it.copy(customDateYear = (it.customDateYear - 1).coerceAtLeast(1970)) }
                                }
                                Text(
                                    text = settings.customDateYear.toString(),
                                    color = RetroCamColors.InkPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                                YearStepButton("＋") {
                                    onUpdateSettings { it.copy(customDateYear = (it.customDateYear + 1).coerceAtMost(2099)) }
                                }
                            }
                        }
                    }
                }

                // 卡片 2：拍立得相纸白边模式
                SettingsCard(title = "拍立得相纸白边", subtitle = "控制是否给成片自动加上经典相纸留白与卷名角标") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PolaroidFrameMode.entries.forEach { mode ->
                            val selected = settings.polaroidFrameMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) RetroCamColors.InkPrimary else RetroCamColors.SurfaceElevated)
                                    .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(12.dp))
                                    .clickable { onUpdateSettings { it.copy(polaroidFrameMode = mode) } },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = mode.label,
                                    color = if (selected) Color(0xFF111111) else RetroCamColors.InkPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                // 卡片 3：机身音效与交互体验
                SettingsCard(title = "机身交互与仪式感", subtitle = "取景器支持双指捏合变焦，轻点倍率胶囊可复位 1.0×") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("机械快门与过片音效", color = RetroCamColors.InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("按下快门时播放合成机械叶片与棘轮过片声", color = RetroCamColors.InkSecondary, fontSize = 11.sp)
                        }
                        Box(
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(RetroCamColors.SurfaceElevated)
                                .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(8.dp))
                                .clickable(onClick = onTestShutterSound)
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text("试听", color = RetroCamColors.ActiveYellow, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        DarkroomSwitch(
                            checked = settings.shutterSoundEnabled,
                            onCheckedChange = { checked ->
                                onUpdateSettings { it.copy(shutterSoundEnabled = checked) }
                            }
                        )
                    }

                    HorizontalHairline()

                    SettingsSwitchRow(
                        title = "快门与拨盘触感反馈",
                        desc = "按下快门、切换胶卷时提供轻脆震动反馈",
                        checked = settings.hapticEnabled,
                        onCheckedChange = { checked ->
                            onUpdateSettings { it.copy(hapticEnabled = checked) }
                        }
                    )

                    HorizontalHairline()

                    SettingsSwitchRow(
                        title = "前置自拍镜像保存",
                        desc = "自拍成片与预览保持一致方向（关闭则按物理正向保存）",
                        checked = settings.mirrorFrontCamera,
                        onCheckedChange = { checked ->
                            onUpdateSettings { it.copy(mirrorFrontCamera = checked) }
                        }
                    )
                }

                // 卡片 4：引擎信息
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(RetroCamColors.DeckBg.copy(alpha = 0.65f))
                        .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(18.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("RETROCAM 5-PASS OPTICAL ENGINE", color = RetroCamColors.InkSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp)
                    Text("GPU 实时 HaldCLUT · 双重高光光晕 · 有机颗粒 · EGL 离屏冲洗", color = RetroCamColors.InkSecondary.copy(alpha = 0.7f), fontSize = 11.sp)
                }

                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(RetroCamColors.DeckBg)
            .border(1.dp, RetroCamColors.HairlineBorder, RoundedCornerShape(22.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = RetroCamColors.InkPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = RetroCamColors.InkSecondary, fontSize = 11.sp)
        }
        content()
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = RetroCamColors.InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(desc, color = RetroCamColors.InkSecondary, fontSize = 11.sp)
        }
        DarkroomSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun DarkroomSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color(0xFF141414),
            checkedTrackColor = RetroCamColors.ActiveYellow,
            uncheckedThumbColor = RetroCamColors.InkSecondary,
            uncheckedTrackColor = RetroCamColors.SurfaceElevated,
            uncheckedBorderColor = RetroCamColors.HairlineBorder
        )
    )
}

@Composable
private fun YearStepButton(symbol: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(RetroCamColors.DeckBg)
            .border(1.dp, RetroCamColors.HairlineBorder, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, color = RetroCamColors.InkPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun HorizontalHairline() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Color.White.copy(alpha = 0.06f))
    )
}