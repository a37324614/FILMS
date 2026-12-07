package com.example.films

import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.example.films.camera.HardwareShutterBus
import com.example.films.camera.RealCameraPreview
import com.example.films.camera.RetroCameraController
import com.example.films.ui.RetroCamScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 全屏沉浸 + 强制状态栏/导航栏图标为浅色（适配暗色取景界面）
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        setContent {
            val baseDensity = LocalDensity.current
            // 锁定相机界面的字体缩放为 1f，避免各品牌“大号/老年字体”撑爆紧凑焦段钮与胶囊
            val fixedDensity = remember(baseDensity.density) {
                Density(density = baseDensity.density, fontScale = 1f)
            }
            CompositionLocalProvider(LocalDensity provides fixedDensity) {
                val cameraController = remember { RetroCameraController() }
                RetroCamScreen(
                    cameraController = cameraController,
                    cameraPreviewSlot = { film, strength, isFrontCamera ->
                        RealCameraPreview(
                            film = film,
                            strength = strength,
                            isFrontCamera = isFrontCamera,
                            controller = cameraController
                        )
                    }
                )
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (HardwareShutterBus.isCaptureEnabled) {
                if (event?.repeatCount == 0) {
                    HardwareShutterBus.trigger()
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (HardwareShutterBus.isCaptureEnabled) {
                return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }
}
