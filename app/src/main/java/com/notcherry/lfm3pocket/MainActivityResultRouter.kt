package com.notcherry.lfm3pocket

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import java.io.File

/**
 * `onActivityResult` / `onRequestPermissionsResult` routing for [MainActivity],
 * extracted verbatim from the thin-host split (batch 56). The host keeps the
 * lifecycle overrides and the request-code constants; every branch, order, and
 * status string is unchanged.
 */
internal class MainActivityResultRouter(
    private val host: MainActivity,
) {
    @Suppress("CyclomaticComplexMethod", "ReturnCount") // Verbatim branch routing from MainActivity.
    fun onRequestPermissionsResult(
        requestCode: Int,
        grantResults: IntArray,
    ) {
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (requestCode == MainActivity.REQUEST_CAMERA && host.cameraRequested) {
            host.cameraRequested = false
            if (granted && !host.destroyed && !host.isBusy()) {
                host.launchCameraCapture()
            } else {
                host.setChatStatus(host.getString(R.string.status_camera_access_needed))
            }
            host.updateControls()
            return
        }
        if (requestCode == MainActivity.REQUEST_AUDIO) {
            host.voiceCoordinator.onAudioPermissionResult(granted)
            return
        }
        if (requestCode == MainActivity.REQUEST_READ_CALENDAR) {
            var allGranted = grantResults.isNotEmpty()
            for (result in grantResults) {
                if (result != PackageManager.PERMISSION_GRANTED) {
                    allGranted = false
                    break
                }
            }
            host.calendarPickerHelper.onPermissionResult(allGranted)
            return
        }
        if (requestCode == MainActivity.REQUEST_READ_CONTACTS) {
            if (host.externalToolsSection != null) host.externalToolsSection.refreshStatus()
            host.setChatStatus(if (granted) R.string.contacts_status_ready else R.string.contacts_status_off)
        }
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "ComplexCondition", "ReturnCount") // Verbatim routing.
    fun onActivityResult(
        code: Int,
        result: Int,
        data: Intent?,
    ) {
        if (code == MainActivity.PICK_WORKSPACE_TREE && result == Activity.RESULT_OK && data?.data != null) {
            if (host.workspaceSettingsSection != null) {
                host.workspaceSettingsSection.onFolderPicked(data.data, data.flags)
            }
            return
        }
        if (code == MainActivity.PICK_PHOTO && result == Activity.RESULT_OK && data?.data != null) {
            host.attachmentCoordinator.copySelectedPhoto(data.data)
            return
        }
        if (code == MainActivity.TAKE_PHOTO && result == Activity.RESULT_OK && data != null) {
            val path = data.getStringExtra(CameraCaptureActivity.EXTRA_PHOTO_PATH)
            if (path != null && File(path).isFile) {
                host.attachmentCoordinator.prepareCapturedPhoto(path)
            } else {
                host.setChatStatus(host.getString(R.string.status_camera_no_photo))
            }
            return
        }
        if (code == MainActivity.TAKE_PHOTO && result != Activity.RESULT_OK) {
            host.setChatStatus(host.getString(R.string.status_camera_closed_no_photo))
            return
        }
        if (code == MainActivity.PICK_DOCUMENT && result == Activity.RESULT_OK && data != null) {
            host.attachmentCoordinator.importSelectedDocuments(data)
            return
        }
        if ((code == MainActivity.OPEN_MODEL_URI || code == MainActivity.OPEN_MMPROJ_URI) &&
            result == Activity.RESULT_OK &&
            data?.data != null
        ) {
            val targetId = if (code == MainActivity.OPEN_MMPROJ_URI) host.pendingProjectorTargetModelId else ""
            if (code == MainActivity.OPEN_MMPROJ_URI) host.pendingProjectorTargetModelId = ""
            host.modelImportCoordinator.openExternalDocument(
                data.data,
                code == MainActivity.OPEN_MMPROJ_URI,
                targetId,
            )
            return
        }
        if (code == MainActivity.PICK_WHISTLE_MODEL && result == Activity.RESULT_OK && data?.data != null) {
            host.modelImportCoordinator.importWhistleModel(data.data)
            return
        }
        if (code == MainActivity.PICK_TSTT_MODEL && result == Activity.RESULT_OK && data?.data != null) {
            host.modelImportCoordinator.importTsttModel(data.data)
            return
        }
        if (code == MainActivity.PICK_MIRAGE_MODEL && result == Activity.RESULT_OK && data?.data != null) {
            host.modelImportCoordinator.importMirageModel(data.data)
            return
        }
        if (code == MainActivity.PICK_DRAFT_MODEL && result == Activity.RESULT_OK && data?.data != null) {
            host.modelImportCoordinator.importDraftGguf(data.data)
            return
        }
        if ((code == MainActivity.PICK_MODEL || code == MainActivity.PICK_MMPROJ) &&
            result == Activity.RESULT_OK &&
            data?.data != null
        ) {
            val targetId = if (code == MainActivity.PICK_MMPROJ) host.pendingProjectorTargetModelId else ""
            if (code == MainActivity.PICK_MMPROJ) host.pendingProjectorTargetModelId = ""
            host.modelImportCoordinator.importPickedGguf(data.data, code == MainActivity.PICK_MMPROJ, targetId)
        }
    }
}
