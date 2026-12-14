package com.notcherry.lfm3pocket

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

/** CameraManager adapter. It only uses torch mode and never opens or captures from a camera. */
class AndroidFlashlightCamera(context: Context?) : FlashlightController.Camera {
    private val manager: CameraManager?

    init {
        var found: CameraManager? = null
        @Suppress("TooGenericExceptionCaught")
        try {
            found = context?.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        } catch (_: RuntimeException) {
            // An unattached Application is also used by a default-deny contract test.
        }
        manager = found
    }

    @Throws(Exception::class)
    override fun flashCameraIds(): List<String> {
        val currentManager = manager ?: return emptyList()
        val available = ArrayList<String>()
        for (id in currentManager.cameraIdList) {
            val characteristics = currentManager.getCameraCharacteristics(id)
            val hasFlash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)
            if (hasFlash == true) available.add(id)
        }
        return available
    }

    @Throws(Exception::class)
    override fun setTorchMode(cameraId: String, enabled: Boolean) {
        val currentManager = checkNotNull(manager) { "Camera service is unavailable" }
        currentManager.setTorchMode(cameraId, enabled)
    }
}
