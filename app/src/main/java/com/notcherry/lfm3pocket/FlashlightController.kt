package com.notcherry.lfm3pocket

/** Capability and permission checked flashlight operation, independent of Android camera APIs. */
class FlashlightController(camera: Camera?, permission: Permission?) {
    interface Camera {
        @Throws(Exception::class)
        fun flashCameraIds(): List<String>?

        @Throws(Exception::class)
        fun setTorchMode(cameraId: String, enabled: Boolean)
    }

    fun interface Permission {
        fun isGranted(): Boolean
    }

    private val camera: Camera
    private val permission: Permission

    init {
        require(camera != null && permission != null) { "Missing flashlight dependency" }
        this.camera = camera
        this.permission = permission
    }

    @Suppress("TooGenericExceptionCaught")
    fun setEnabled(enabled: Boolean): AndroidActionExecutor.ActionResult =
        if (!hasPermission()) {
            permissionDenied()
        } else {
            try {
                applyTorch(camera.flashCameraIds(), enabled)
            } catch (_: SecurityException) {
                permissionDenied()
            } catch (_: Exception) {
                unavailable()
            }
        }

    @Suppress("TooGenericExceptionCaught")
    private fun applyTorch(cameraIds: List<String>?, enabled: Boolean): AndroidActionExecutor.ActionResult =
        when {
            cameraIds.isNullOrEmpty() ->
                result(false, "UNSUPPORTED_DEVICE", "This device has no available camera flash.")
            !hasPermission() -> permissionDenied()
            else -> try {
                camera.setTorchMode(cameraIds[0], enabled)
                result(
                    true,
                    if (enabled) "FLASHLIGHT_ON" else "FLASHLIGHT_OFF",
                    if (enabled) "Flashlight turned on." else "Flashlight turned off.",
                )
            } catch (_: SecurityException) {
                permissionDenied()
            } catch (_: Exception) {
                unavailable()
            }
        }

    @Suppress("TooGenericExceptionCaught")
    private fun hasPermission(): Boolean =
        try {
            permission.isGranted()
        } catch (_: RuntimeException) {
            false
        }

    companion object {
        private fun permissionDenied(): AndroidActionExecutor.ActionResult =
            result(
                false,
                "PERMISSION_DENIED",
                "Grant Camera permission in Android app settings to control the flashlight.",
            )

        private fun unavailable(): AndroidActionExecutor.ActionResult =
            result(
                false,
                "CAMERA_UNAVAILABLE",
                "The flashlight could not be changed; another camera task may be using it.",
            )

        private fun result(
            succeeded: Boolean,
            status: String,
            message: String,
        ): AndroidActionExecutor.ActionResult = AndroidActionExecutor.ActionResult(succeeded, status, message)
    }
}
