package com.example.films.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CaptureRequest
import android.opengl.GLES11Ext
import android.opengl.GLES20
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.films.model.FilmSpec
import com.example.films.model.FlashMode
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.roundToInt

/** 相机控制器：供快门按钮触发高清拍照、供取景框触发硬件对焦与曝光补偿 */
class RetroCameraController {
    internal var imageCapture: ImageCapture? = null
    internal var camera: Camera? = null

    internal var currentTargetRotation: Int = Surface.ROTATION_0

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

    /** nx, ny 为取景框内的归一化坐标 (0f..1f) */
    fun focusAt(nx: Float, ny: Float) {
        val cam = camera ?: return
        val factory = SurfaceOrientedMeteringPointFactory(1f, 1f)
        val point = factory.createPoint(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    fun setZoomRatio(targetRatio: Float): Float {
        val cam = camera ?: return 1f
        val zs = cam.cameraInfo.zoomState.value
        val minZ = zs?.minZoomRatio ?: 1f
        val maxZ = (zs?.maxZoomRatio ?: 8f).coerceAtMost(10f)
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
            setEGLContextClientVersion(2)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            renderer.bindView(this)
        }
    }

    val latestEvBias by rememberUpdatedState(film.evBias * strength)

    // 切胶卷时，同步把完整光学配方传给 5-Pass 管线 + 调整硬件曝光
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

        cameraProviderFuture.addListener({
            try {
                val provider = cameraProviderFuture.get()
                providerRef = provider

                val previewBuilder = Preview.Builder()
                Camera2Interop.Extender(previewBuilder)
                    .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
                    .setCaptureRequestOption(
                        CaptureRequest.NOISE_REDUCTION_MODE,
                        CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL
                    )

                val preview = previewBuilder.build().apply {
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

                val imageCaptureBuilder = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                Camera2Interop.Extender(imageCaptureBuilder)
                    .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
                    .setCaptureRequestOption(
                        CaptureRequest.NOISE_REDUCTION_MODE,
                        CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL
                    )
                val imageCapture = imageCaptureBuilder.build()

                val selector = if (isFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                provider.unbindAll()
                val boundCamera = provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture)
                controller.imageCapture = imageCapture
                imageCapture.targetRotation = controller.currentTargetRotation
                controller.lastEvIndex = null
                controller.manualEv = 0f
                controller.camera = boundCamera
                controller.setExposureBias(latestEvBias)
            } catch (e: Exception) {
                Log.e("RetroCam", "CameraX 绑定失败", e)
            }
        }, mainExecutor)

        onDispose {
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
        GLES20.glGenTextures(1, ids, 0)
        cameraTexId = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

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

        // 每 3 帧微动一次颗粒种子，模拟 12~16fps 胶片颗粒呼吸感且不闪眼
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