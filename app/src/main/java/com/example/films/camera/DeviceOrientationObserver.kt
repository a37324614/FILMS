package com.example.films.camera

import android.content.Context
import android.view.OrientationEventListener
import android.view.Surface

data class DeviceOrientationState(
    val surfaceRotation: Int = Surface.ROTATION_0,
    val uiRotationDeg: Float = 0f
) {
    val isLandscape: Boolean
        get() = surfaceRotation == Surface.ROTATION_90 || surfaceRotation == Surface.ROTATION_270
}

class DeviceOrientationObserver(
    context: Context,
    private val onChanged: (DeviceOrientationState) -> Unit
) : OrientationEventListener(context.applicationContext) {

    private var lastState = DeviceOrientationState()

    override fun onOrientationChanged(orientation: Int) {
        if (orientation == ORIENTATION_UNKNOWN) return

        // 仅在进入各正方向 ±30° 范围内才切换，中间 30° 作为迟滞死区防抖
        val next = when {
            orientation <= 30 || orientation >= 330 ->
                DeviceOrientationState(Surface.ROTATION_0, 0f)
            orientation in 60..120 ->
                DeviceOrientationState(Surface.ROTATION_270, -90f)
            orientation in 150..210 ->
                DeviceOrientationState(Surface.ROTATION_180, 180f)
            orientation in 240..300 ->
                DeviceOrientationState(Surface.ROTATION_90, 90f)
            else -> return
        }

        if (next != lastState) {
            lastState = next
            onChanged(next)
        }
    }
}