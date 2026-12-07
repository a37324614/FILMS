package com.example.films.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CaptureRequest
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.Log
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.films.model.FilmSpec
import com.example.films.model.FlashMode
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.roundToInt

/** 相机控制器：供快门按钮触发高清拍照、供取景框触发硬件对焦/AF-AE锁/曝光补偿与超广角变焦 */
class RetroCameraController {
    internal var imageCapture: ImageCapture? = null
    internal var camera: Camera? = null

    internal var currentTargetRotation: Int = Surface.ROTATION_0

    var minZoomRatio: Float = 1f
        internal set
    var maxZoomRatio: Float = 8f
        internal set
    var onZoomRangeChanged: ((minZoom: Float, maxZoom: Float) -> Unit)? = null

    fun setTargetRotation(surfaceRotation: Int) {
        currentTargetRotation = surfaceRotation
        imageCapture?.targetRotation = surfaceRotation
    }

    fun capturePhoto(
        context: Context,
        flashMode: FlashMode,
        onCaptured: (ImageProxy) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        val capture = imageCapture
        if (capture == null) {
            onError(IllegalStateException("相机尚未就绪"))
            return
        }
        capture.flashMode = when (flashMode) {
            FlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
            FlashMode.ON -> ImageCapture.FLASH_MODE_ON
            FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
        }
        capture.targetRotation = currentTargetRotation
        capture.takePicture(
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    onCaptured(image)
                }

                override fun onError(exception: ImageCaptureException) {
                    onError(exception)
                }
            }
        )
    }

    /** 点按对焦测光：3 秒后恢复连续对焦 */
    fun focusAt(nx: Float, ny: Float) {
        val cam = camera ?: return
        val factory = SurfaceOrientedMeteringPointFactory(1f, 1f)
        val point = factory.createPoint(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    /** 长按锁定 AF/AE：禁用自动取消，直至手动解锁或重新点按 */
    fun lockFocusAndExposure(nx: Float, ny: Float) {
        val cam = camera ?: return
        val factory = SurfaceOrientedMeteringPointFactory(1f, 1f)
        val point = factory.createPoint(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .disableAutoCancel()
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    /** 解除 AF/AE 锁定，恢复自动连续对焦与测光 */
    fun unlockFocusAndExposure() {
        camera?.cameraControl?.cancelFocusAndMetering()
    }

    fun setZoomRatio(targetRatio: Float): Float {
        val cam = camera ?: return 1f
        val zs = cam.cameraInfo.zoomState.value
        val minZ = zs?.minZoomRatio ?: minZoomRatio
        val maxZ = (zs?.maxZoomRatio ?: maxZoomRatio).coerceAtMost(10f)
        val clamped = targetRatio.coerceIn(minZ, maxZ)
        cam.cameraControl.setZoomRatio(clamped)
        return clamped
    }

    internal var baseFilmEv: Float = 0f
    internal var manualEv: Float = 0f
    internal var lastEvIndex: Int? = null

    /** 由预览层同步当前胶卷的基础曝光偏移 */
    fun setExposureBias(ev: Float) {
        baseFilmEv = ev
        applyCombinedExposure()
    }

    /** 由取景器手势调整手动曝光补偿 (-2.0 ~ +2.0 EV) */
    fun setManualEv(ev: Float): Float {
        manualEv = ev.coerceIn(-2.0f, 2.0f)
        applyCombinedExposure()
        return manualEv
    }

    internal fun applyCombinedExposure() {
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) return
        val step = state.exposureCompensationStep.toFloat()
        if (step <= 0f) return
        val range = state.exposureCompensationRange
        val index = ((baseFilmEv + manualEv) / step).roundToInt().coerceIn(range.lower, range.upper)
        if (index == lastEvIndex) return
        lastEvIndex = index
        cam.cameraControl.setExposureCompensationIndex(index)
    }

    internal fun updateZoomBounds(minZ: Float, maxZ: Float) {
        val clampedMin = minZ.coerceAtLeast(0.4f)
        val clampedMax = maxZ.coerceIn(1f, 10f)
        if (abs(clampedMin - minZoomRatio) > 0.01f || abs(clampedMax - maxZoomRatio) > 0.05f) {
            minZoomRatio = clampedMin
            maxZoomRatio = clampedMax
            onZoomRangeChanged?.invoke(clampedMin, clampedMax)
        }
    }
}

@OptIn(ExperimentalCamera2Interop::class)
@Composable
fun RealCameraPreview(
    film: FilmSpec,
    strength: Float = 1f,
    isFrontCamera: Boolean,
    controller: RetroCameraController,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    if (!hasPermission) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable { permissionLauncher.launch(Manifest.permission.CAMERA) },
            contentAlignment = Alignment.Center
        ) {
            Text("点击授予相机权限", color = Color(0xFFF2F0EA), fontSize = 14.sp)
        }
        return
    }

    var surfaceTexture by remember { mutableStateOf<SurfaceTexture?>(null) }
    val renderer = remember {
        CameraOpticalRenderer(context.applicationContext, film, strength) { st -> surfaceTexture = st }
    }
    val glSurfaceView = remember {
        GLSurfaceView(context).apply {
            keepScreenOn = true
            setEGLContextClientVersion(3)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            renderer.bindView(this)
        }
    }

    val latestEvBias by rememberUpdatedState(film.evBias * strength)

    LaunchedEffect(film, strength) {
        renderer.updateFilm(film, strength)
        controller.setExposureBias(film.evBias * strength)
        glSurfaceView.requestRender()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glSurfaceView.onResume()
                Lifecycle.Event.ON_PAUSE -> glSurfaceView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(isFrontCamera, surfaceTexture, lifecycleOwner) {
        val st = surfaceTexture ?: return@DisposableEffect onDispose {}
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        var providerRef: ProcessCameraProvider? = null
        var boundCameraRef: Camera? = null

        val zoomObserver = Observer<ZoomState> { zs ->
            controller.updateZoomBounds(zs.minZoomRatio, zs.maxZoomRatio)
        }

        cameraProviderFuture.addListener({
            try {
                val provider = cameraProviderFuture.get()
                providerRef = provider

                // 统一预览与拍照优先使用传感器原生 4:3 比例，避免各品牌默认 16:9 / 4:3 不一致导致裁切偏移
                val ratio43Selector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .build()

                fun buildUseCases(useCamera2Tuning: Boolean): Pair<Preview, ImageCapture> {
                    val previewBuilder = Preview.Builder()
                        .setResolutionSelector(ratio43Selector)
                    val imageCaptureBuilder = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .setResolutionSelector(ratio43Selector)

                    if (useCamera2Tuning) {
                        Camera2Interop.Extender(previewBuilder)
                            .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
                            .setCaptureRequestOption(
                                CaptureRequest.NOISE_REDUCTION_MODE,
                                CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL
                            )
                        Camera2Interop.Extender(imageCaptureBuilder)
                            .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
                            .setCaptureRequestOption(
                                CaptureRequest.NOISE_REDUCTION_MODE,
                                CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL
                            )
                    }

                    val p = previewBuilder.build().apply {
                        setSurfaceProvider { request ->
                            val res = request.resolution
                            renderer.setCameraBufferSize(res.width, res.height)
                            st.setDefaultBufferSize(res.width, res.height)
                            val surface = Surface(st)
                            request.provideSurface(surface, mainExecutor) {
                                surface.release()
                            }
                        }
                    }
                    return p to imageCaptureBuilder.build()
                }

                val preferredSelector = if (isFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }
                val selector = when {
                    provider.hasCamera(preferredSelector) -> preferredSelector
                    provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                    else -> CameraSelector.DEFAULT_FRONT_CAMERA
                }

                // 优先尝试关锐化/降噪绑定；遇极少数老旧/特殊 HAL 不兼容时自动降级重试标准绑定
                var imageCapture: ImageCapture
                val boundCamera = try {
                    val (preview, capture) = buildUseCases(useCamera2Tuning = true)
                    imageCapture = capture
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                } catch (c2Err: Exception) {
                    Log.w("RetroCam", "Camera2 扩展参数绑定失败，降级为标准 CameraX 绑定", c2Err)
                    val (preview, capture) = buildUseCases(useCamera2Tuning = false)
                    imageCapture = capture
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                }
                boundCameraRef = boundCamera

                controller.imageCapture = imageCapture
                imageCapture.targetRotation = controller.currentTargetRotation
                controller.lastEvIndex = null
                controller.manualEv = 0f
                controller.camera = boundCamera
                controller.setExposureBias(latestEvBias)

                boundCamera.cameraInfo.zoomState.value?.let { zs ->
                    controller.updateZoomBounds(zs.minZoomRatio, zs.maxZoomRatio)
                }
                boundCamera.cameraInfo.zoomState.observe(lifecycleOwner, zoomObserver)
            } catch (e: Exception) {
                Log.e("RetroCam", "CameraX 绑定失败", e)
            }
        }, mainExecutor)

        onDispose {
            boundCameraRef?.cameraInfo?.zoomState?.removeObserver(zoomObserver)
            controller.imageCapture = null
            controller.lastEvIndex = null
            controller.camera = null
            providerRef?.unbindAll()
        }
    }

    AndroidView(
        factory = { glSurfaceView },
        modifier = modifier.fillMaxSize()
    )
}

/** 预览渲染器：将 CameraX SurfaceTexture 喂给 5-Pass 光学管线 */
private class CameraOpticalRenderer(
    context: Context,
    initialFilm: FilmSpec,
    initialStrength: Float,
    private val onSurfaceTextureReady: (SurfaceTexture) -> Unit
) : GLSurfaceView.Renderer {

    private val pipeline = RetroFilmGlPipeline(context, isExternalOes = true)
    private var hostView: GLSurfaceView? = null
    private var cameraTexId = 0
    private var surfaceTexture: SurfaceTexture? = null

    private val frameAvailable = AtomicBoolean(false)
    private val texMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    @Volatile private var currentFilm: FilmSpec = initialFilm
    @Volatile private var currentStrength: Float = initialStrength
    @Volatile private var viewW = 1
    @Volatile private var viewH = 1
    @Volatile private var bufW = 1
    @Volatile private var bufH = 1

    private var frameCounter = 0

    fun bindView(view: GLSurfaceView) { hostView = view }
    fun updateFilm(film: FilmSpec, strength: Float) {
        currentFilm = film
        currentStrength = strength
    }
    fun setCameraBufferSize(width: Int, height: Int) {
        bufW = width.coerceAtLeast(1)
        bufH = height.coerceAtLeast(1)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        pipeline.init()

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        cameraTexId = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(cameraTexId).apply {
            setOnFrameAvailableListener {
                frameAvailable.set(true)
                hostView?.requestRender()
            }
        }
        surfaceTexture = st
        hostView?.post { onSurfaceTextureReady(st) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
        pipeline.resize(viewW, viewH)
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = surfaceTexture ?: return
        if (frameAvailable.compareAndSet(true, false)) {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
        }

        val isRotated = abs(texMatrix[0]) < 0.5f
        val camW = if (isRotated) bufH.toFloat() else bufW.toFloat()
        val camH = if (isRotated) bufW.toFloat() else bufH.toFloat()
        val camRatio = camW / camH
        val viewRatio = viewW.toFloat() / viewH.toFloat()
        val scaleX = if (camRatio > viewRatio) camRatio / viewRatio else 1f
        val scaleY = if (camRatio < viewRatio) viewRatio / camRatio else 1f

        frameCounter++
        val grainSeed = ((frameCounter / 3) % 97).toFloat()

        pipeline.draw(
            inputTexId = cameraTexId,
            texMatrix = texMatrix,
            scaleX = scaleX,
            scaleY = scaleY,
            film = currentFilm,
            grainSeed = grainSeed,
            strength = currentStrength,
            outputFbo = 0
        )
    }
}
