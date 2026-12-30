package com.notcherry.lfm3pocket

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** In-app CameraX preview and full-size still capture. Stillwater chrome only. */
class CameraCaptureActivity : ComponentActivity() {
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private lateinit var previewView: PreviewView
    private lateinit var status: TextView
    private lateinit var captureButton: Button
    private var imageCapture: ImageCapture? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var captureStarted = false
    private var attachedInterfaceScale = InterfaceSize.DEFAULT
    private var attachedLanguageTag: String? = null

    override fun attachBaseContext(newBase: Context) {
        attachedInterfaceScale = InterfaceSize.read(newBase)
        attachedLanguageTag = AppLanguage.selectedTag(newBase)
        super.attachBaseContext(AppLanguage.wrap(InterfaceSize.wrap(newBase)))
    }

    override fun onResume() {
        super.onResume()
        InterfaceSize.recreateIfChanged(this, attachedInterfaceScale)
        AppLanguage.recreateIfChanged(this, attachedLanguageTag)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        buildUi()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            status.setText(R.string.camera_permission_needed)
            status.setTextColor(StillwaterUi.DANGER)
            captureButton.isEnabled = false
            return
        }
        bindCamera()
    }

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density + 0.5f).toInt()

    private fun buildUi() {
        val minTouch = InterfaceSize.minTouchPx(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(StillwaterUi.SURFACE)
        StillwaterUi.applySystemAndImeInsets(this, root, 0, 0, 0, 0)

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(12), dp(6), dp(12), dp(6))

        val cancelButton = Button(this)
        cancelButton.id = R.id.camera_cancel
        cancelButton.setText(R.string.cancel)
        StillwaterUi.outlined(cancelButton)
        cancelButton.minimumWidth = minTouch
        cancelButton.minimumHeight = minTouch
        StillwaterReadable.prepareWrappingControl(cancelButton, minTouch)
        cancelButton.setOnClickListener { finish() }

        val title = TextView(this)
        title.setText(R.string.camera)
        title.textSize = 20f
        title.setTextColor(StillwaterUi.INK)
        title.gravity = Gravity.CENTER
        title.typeface = StillwaterUi.serif(this)

        title.setPadding(dp(8), 0, dp(8), 0)

        if (StillwaterReadable.shouldStack(this)) {
            top.addView(
                cancelButton,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            top.addView(
                title,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
        } else {
            val cancelSlot = FrameLayout(this)
            cancelSlot.addView(
                cancelButton,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.START or Gravity.CENTER_VERTICAL,
                ),
            )
            top.addView(
                cancelSlot,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            top.addView(
                title,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        }
        root.addView(top)

        val topDivider = View(this)
        topDivider.setBackgroundColor(StillwaterUi.LINE)
        root.addView(
            topDivider,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                maxOf(1, dp(1)),
            ),
        )

        val stage = FrameLayout(this)
        previewView = PreviewView(this)
        previewView.id = R.id.camera_preview
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        previewView.setBackgroundColor(StillwaterUi.RAISED)
        stage.addView(
            previewView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        status = TextView(this)
        status.id = R.id.camera_status
        status.setTextColor(StillwaterUi.INK)
        status.textSize = 12f
        status.letterSpacing = 0.06f
        status.typeface = StillwaterUi.sansMedium(this)
        status.setText(R.string.camera_starting)
        val statusChip = GradientDrawable()
        statusChip.setColor(StillwaterUi.OVERLAY)
        statusChip.setStroke(maxOf(1, dp(1)), StillwaterUi.LINE)
        statusChip.cornerRadius = dp(8).toFloat()
        status.background = statusChip
        status.setPadding(dp(14), dp(8), dp(14), dp(8))
        val statusParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START,
        )
        statusParams.setMargins(dp(16), dp(12), dp(16), dp(16))
        stage.addView(status, statusParams)
        root.addView(
            stage,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        val bottomDivider = View(this)
        bottomDivider.setBackgroundColor(StillwaterUi.LINE)
        root.addView(
            bottomDivider,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                maxOf(1, dp(1)),
            ),
        )

        val shutterRow = LinearLayout(this)
        shutterRow.gravity = Gravity.CENTER
        shutterRow.setPadding(0, dp(16), 0, dp(16))
        captureButton = Button(this)
        captureButton.id = R.id.camera_capture
        captureButton.text = ""
        captureButton.contentDescription = getString(R.string.camera_capture_cd)
        captureButton.isAllCaps = false
        captureButton.backgroundTintList = null
        captureButton.background = buildShutterDrawable()
        captureButton.isEnabled = false
        captureButton.setOnClickListener { captureStill() }
        shutterRow.addView(captureButton, LinearLayout.LayoutParams(dp(72), dp(72)))
        root.addView(shutterRow)
        setContentView(root)
    }

    private fun buildShutterDrawable(): Drawable {
        val states = StateListDrawable()
        states.addState(
            intArrayOf(-android.R.attr.state_enabled),
            dualRing(StillwaterUi.LINE, StillwaterUi.RAISED),
        )
        states.addState(
            intArrayOf(android.R.attr.state_pressed),
            dualRing(StillwaterUi.CANDLE, StillwaterUi.CANDLE_PRESSED),
        )
        states.addState(
            intArrayOf(),
            dualRing(StillwaterUi.CANDLE, StillwaterUi.INK),
        )
        return states
    }

    private fun dualRing(outerStrokeColor: Int, innerFillColor: Int): Drawable {
        val outer = GradientDrawable()
        outer.shape = GradientDrawable.OVAL
        outer.setColor(Color.TRANSPARENT)
        outer.setStroke(dp(2), outerStrokeColor)

        val inner = GradientDrawable()
        inner.shape = GradientDrawable.OVAL
        inner.setColor(innerFillColor)

        val layered = LayerDrawable(arrayOf<Drawable>(outer, inner))
        val inset = dp(6)
        layered.setLayerInset(1, inset, inset, inset, inset)
        return layered
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    private fun bindCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener(
            {
                if (!isFinishing && !isDestroyed) {
                    try {
                        val provider = cameraProviderFuture.get()
                        cameraProvider = provider
                        val preview = Preview.Builder().build()
                        val capture = ImageCapture.Builder()
                            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                            .build()
                        imageCapture = capture
                        preview.setSurfaceProvider(previewView.surfaceProvider)
                        provider.unbindAll()
                        provider.bindToLifecycle(
                            this,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            capture,
                        )
                        status.setText(R.string.camera_ready)
                        status.setTextColor(StillwaterUi.INK)
                        captureButton.isEnabled = true
                    } catch (failure: Throwable) {
                        status.text = getString(R.string.status_camera_start_failed, failure.message)
                        status.setTextColor(StillwaterUi.DANGER)
                        captureButton.isEnabled = false
                    }
                }
            },
            ContextCompat.getMainExecutor(this),
        )
    }

    private fun captureStill() {
        val capture = imageCapture
        if (capture == null || captureStarted || isFinishing) return
        captureStarted = true
        captureButton.isEnabled = false
        status.setText(R.string.camera_capturing)
        status.setTextColor(StillwaterUi.INK)
        val photo = File(cacheDir, "camera-" + System.currentTimeMillis() + ".jpg")
        val output = ImageCapture.OutputFileOptions.Builder(photo).build()
        capture.takePicture(
            output,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    val dimensions = BitmapFactory.Options()
                    dimensions.inJustDecodeBounds = true
                    BitmapFactory.decodeFile(photo.absolutePath, dimensions)
                    if (photo.length() < 1024 || dimensions.outWidth < 320 ||
                        dimensions.outHeight < 240
                    ) {
                        photo.delete()
                        this@CameraCaptureActivity.runOnUiThread {
                            showFailure("Camera returned an invalid or thumbnail-sized image.")
                        }
                        return
                    }
                    this@CameraCaptureActivity.runOnUiThread {
                        if (isFinishing || isDestroyed) {
                            photo.delete()
                            return@runOnUiThread
                        }
                        setResult(
                            RESULT_OK,
                            Intent().putExtra(EXTRA_PHOTO_PATH, photo.absolutePath),
                        )
                        finish()
                    }
                }

                override fun onError(failure: ImageCaptureException) {
                    photo.delete()
                    this@CameraCaptureActivity.runOnUiThread {
                        showFailure("Photo capture failed: " + failure.message)
                    }
                }
            },
        )
    }

    private fun showFailure(message: String) {
        captureStarted = false
        status.text = message
        status.setTextColor(StillwaterUi.DANGER)
        captureButton.isEnabled = imageCapture != null
    }

    override fun onStart() {
        super.onStart()
        val hasCamera = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (imageCapture == null && hasCamera) {
            bindCamera()
        }
    }

    override fun onDestroy() {
        cameraProvider?.unbindAll()
        cameraExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PHOTO_PATH = "camera_photo_path"
    }
}
