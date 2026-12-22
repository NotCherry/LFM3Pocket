package com.notcherry.lfm3pocket

import android.content.Context
import android.graphics.ImageFormat
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Keyframe that passed [FrameGate], already converted to packed RGB. */
data class MirageKeyframe(
    val event: FrameGateEvent,
    val rgb: RgbFrame,
    val rotationDegrees: Int,
    val capturedAtMs: Long,
)

/**
 * CameraX session for Mirage perception (issue #583 PR2): Preview +
 * ImageAnalysis (KEEP_ONLY_LATEST, ~640x480, YUV_420_888) on a single-thread
 * executor, as CameraX requires an Executor for the analyzer. Every
 * ImageProxy is closed in finally; planes are copied out before close and
 * RGB conversion runs only on gate-emitted keyframes. No UI here: PR3 owns
 * the camera chat screen and consumes [onKeyframe].
 */
@Suppress("TooGenericExceptionCaught") // CameraX/JNI failures must never kill the analyzer thread.
class MirageCameraSession(
    private val gate: FrameGate = FrameGate(),
    private val onKeyframe: (MirageKeyframe) -> Unit,
    private val onError: (String) -> Unit = { Log.w(TAG, it) },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    // CameraX analyzer API requires an Executor; single thread keeps the gate
    // state machine single-threaded by construction.
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val startGeneration = AtomicLong(0L)
    private val gateLock = Any()
    private var lumaScratch = ByteArray(0)

    @Volatile
    private var closed = false
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var camera: Camera? = null

    @Volatile
    var running: Boolean = false
        private set

    fun start(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView?,
        frontCamera: Boolean = false,
    ) {
        if (closed) return
        val gen = startGeneration.incrementAndGet()
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                if (closed || gen != startGeneration.get()) return@addListener
                try {
                    val cameraProvider = future.get()
                    if (closed || gen != startGeneration.get()) return@addListener
                    provider = cameraProvider
                    val preview = Preview.Builder().build()
                    previewView?.let { preview.setSurfaceProvider(it.surfaceProvider) }
                    val imageAnalysis = ImageAnalysis.Builder()
                        .setTargetResolution(Size(TARGET_WIDTH, TARGET_HEIGHT))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                        .build()
                    imageAnalysis.setAnalyzer(analysisExecutor) { proxy -> analyze(proxy) }
                    analysis = imageAnalysis
                    cameraProvider.unbindAll()
                    camera = cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        if (frontCamera) {
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        } else {
                            CameraSelector.DEFAULT_BACK_CAMERA
                        },
                        preview,
                        imageAnalysis,
                    )
                    running = true
                } catch (failure: Exception) {
                    running = false
                    onError("Mirage camera start failed: " + failure.message)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    /** Torch on/off when the bound camera has a flash unit; no-op otherwise. */
    fun setTorch(on: Boolean) {
        val bound = camera ?: return
        if (bound.cameraInfo.hasFlashUnit()) bound.cameraControl.enableTorch(on)
    }

    /** Tap-to-focus at preview coordinates; failures are reported, never fatal. */
    fun focusAt(previewView: PreviewView, x: Float, y: Float) {
        val bound = camera ?: return
        try {
            val point = previewView.meteringPointFactory.createPoint(x, y)
            bound.cameraControl.startFocusAndMetering(
                FocusMeteringAction.Builder(point).build(),
            )
        } catch (failure: Exception) {
            onError("Mirage focus failed: " + failure.message)
        }
    }

    /** Stops analysis immediately; safe to call repeatedly. */
    fun stop() {
        startGeneration.incrementAndGet()
        running = false
        analysis?.clearAnalyzer()
        provider?.unbindAll()
        analysis = null
        camera = null
        synchronized(gateLock) { gate.reset() }
    }

    fun close() {
        closed = true
        stop()
        analysisExecutor.shutdown()
    }

    internal fun analyze(proxy: ImageProxy) {
        try {
            if (!running) return
            if (proxy.format != ImageFormat.YUV_420_888 || proxy.planes.size < 3) {
                onError("Unexpected analysis format: " + proxy.format)
                return
            }
            val width = proxy.width
            val height = proxy.height
            val rotation = proxy.imageInfo.rotationDegrees
            val lumaSize = width * height
            if (lumaScratch.size != lumaSize) lumaScratch = ByteArray(lumaSize)
            val yProxy = proxy.planes[0]
            val lumaFrame = YuvToRgb.extractLuma(
                yProxy.buffer,
                yProxy.rowStride,
                yProxy.pixelStride,
                width,
                height,
                lumaScratch,
            )
            val decision = synchronized(gateLock) { gate.evaluate(lumaFrame, clockMs()) }
            if (decision is FrameGateDecision.Emit) {
                val rgb = YuvToRgb.convert(
                    YuvPlane(lumaScratch, width, 1),
                    copyPlane(proxy.planes[1]),
                    copyPlane(proxy.planes[2]),
                    width,
                    height,
                    rotation,
                )
                onKeyframe(MirageKeyframe(decision.event, rgb, rotation, clockMs()))
            }
        } catch (failure: Exception) {
            onError("Mirage frame analysis failed: " + failure.message)
        } finally {
            proxy.close()
        }
    }

    private fun copyPlane(plane: ImageProxy.PlaneProxy): YuvPlane {
        val buffer: ByteBuffer = plane.buffer.duplicate()
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        return YuvPlane(bytes, plane.rowStride, plane.pixelStride)
    }

    companion object {
        private const val TAG = "MirageCameraSession"
        const val TARGET_WIDTH = 640
        const val TARGET_HEIGHT = 480
    }
}
