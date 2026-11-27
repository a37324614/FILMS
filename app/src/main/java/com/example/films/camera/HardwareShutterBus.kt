package com.example.films.camera

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** 实体音量键快门总线：仅在主取景器处于前台且无浮层时拦截音量键 */
object HardwareShutterBus {
    @Volatile
    var isCaptureEnabled: Boolean = false

    private val _triggers = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val triggers: SharedFlow<Unit> = _triggers.asSharedFlow()

    fun trigger() {
        _triggers.tryEmit(Unit)
    }
}