package com.notcherry.lfm3pocket

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * SAF / camera / permission launchers for [MainActivity], extracted verbatim
 * from the thin-host split (batch 56). Request codes stay declared on the host
 * (package-private) so the unique-request-code contract keeps one source.
 */
@Suppress("TooManyFunctions") // One launcher per request code, moved verbatim from MainActivity.
internal class MainActivityPickers(
    private val host: MainActivity,
) {
    fun pickPhoto() {
        if (host.isBusy()) return
        if (host.chatShellSection != null) host.chatShellSection.collapseAttachTray()
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
        pick.addCategory(Intent.CATEGORY_OPENABLE)
        pick.type = "image/*"
        host.startActivityForResult(pick, MainActivity.PICK_PHOTO)
    }

    fun takePhoto() {
        if (host.isBusy()) return
        if (host.chatShellSection != null) host.chatShellSection.collapseAttachTray()
        if (host.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            host.cameraRequested = true
            host.requestPermissions(arrayOf(Manifest.permission.CAMERA), MainActivity.REQUEST_CAMERA)
            return
        }
        launchCameraCapture()
    }

    fun launchCameraCapture() {
        host.startActivityForResult(Intent(host, CameraCaptureActivity::class.java), MainActivity.TAKE_PHOTO)
    }

    /** Camera chat (#583 PR3); permission denial degrades inside the screen. */
    fun openCameraChat() {
        if (host.isBusy()) return
        if (host.chatShellSection != null) host.chatShellSection.collapseAttachTray()
        val intent = Intent(host, CameraChatActivity::class.java)
        intent.putExtra(CameraChatActivity.EXTRA_CONVERSATION_ID, host.historyConversationId)
        host.startActivityForResult(intent, MainActivity.CAMERA_CHAT)
    }

    fun pickDocument() {
        if (host.isBusy()) return
        if (host.chatShellSection != null) host.chatShellSection.collapseAttachTray()
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
        pick.addCategory(Intent.CATEGORY_OPENABLE)
        pick.type = "*/*"
        pick.putExtra(
            Intent.EXTRA_MIME_TYPES,
            arrayOf(
                "text/plain",
                "text/markdown",
                "text/csv",
                "text/html",
                "text/xml",
                "application/json",
                "application/xml",
                "application/pdf",
            ),
        )
        pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        host.startActivityForResult(pick, MainActivity.PICK_DOCUMENT)
    }

    fun pickModel() {
        pickModel(MainActivity.PICK_MODEL)
    }

    fun pickMmproj() {
        host.pendingProjectorTargetModelId = ""
        pickModel(MainActivity.PICK_MMPROJ)
    }

    fun pickModel(requestCode: Int) {
        if (host.isBusy()) return
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
        pick.addCategory(Intent.CATEGORY_OPENABLE)
        pick.type = "*/*"
        host.startActivityForResult(pick, requestCode)
    }

    fun pickExternalModel(requestCode: Int) {
        if (host.isBusy()) return
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
        pick.addCategory(Intent.CATEGORY_OPENABLE)
        pick.type = "*/*"
        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        host.startActivityForResult(pick, requestCode)
    }

    fun pickWhistleModel() {
        if (host.isBusy() || CactusWhistleModelDownloader.isDownloading()) return
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
        pick.addCategory(Intent.CATEGORY_OPENABLE)
        pick.type = "*/*"
        host.startActivityForResult(pick, MainActivity.PICK_WHISTLE_MODEL)
    }

    fun pickMirageModel() {
        if (host.isBusy() || CactusMirageModelDownloader.isDownloading()) return
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
        pick.addCategory(Intent.CATEGORY_OPENABLE)
        pick.type = "*/*"
        host.startActivityForResult(pick, MainActivity.PICK_MIRAGE_MODEL)
    }

    fun pickTsttModel() {
        if (host.isBusy() || TsttModelDownloader.isDownloading()) return
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
        pick.addCategory(Intent.CATEGORY_OPENABLE)
        pick.type = "*/*"
        host.startActivityForResult(pick, MainActivity.PICK_TSTT_MODEL)
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // Verbatim: picker failure is a status line.
    fun pickWorkspaceFolder() {
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        pick.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION
                or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        )
        try {
            host.startActivityForResult(pick, MainActivity.PICK_WORKSPACE_TREE)
        } catch (e: Exception) {
            host.setChatStatus(host.getString(R.string.status_folder_picker_failed))
        }
    }

    fun requestNotificationPermissionForModelDownloadIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) return
        if (host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        host.requestPermissions(
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            MainActivity.REQUEST_POST_NOTIFICATIONS_WHISTLE,
        )
    }
}
