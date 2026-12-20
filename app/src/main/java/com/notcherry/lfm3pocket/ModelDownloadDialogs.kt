package com.notcherry.lfm3pocket

import android.app.Activity
import android.app.AlertDialog
import java.util.Locale
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * Triggers background downloads for optional packs (Tiny Voca, Cactus Whistle,
 * Cactus Mirage), handles metered-network confirmation dialogs, and maps start
 * results to chat status (#322).
 */
internal class ModelDownloadDialogs(private val deps: Deps) {
    @Suppress("LongParameterList") // One paint callback per downloadable pack.
    class Deps(
        @JvmField val activity: Activity,
        @JvmField val requestNotificationPermission: Runnable,
        @JvmField val isChatShellReady: BooleanSupplier,
        @JvmField val setChatStatus: Consumer<CharSequence>,
        @JvmField val paintTinyVocaStatus: Runnable,
        @JvmField val paintWhistleStatus: Runnable,
        @JvmField val paintMirageStatus: Runnable,
    )

    fun downloadTinyVocaPack() {
        deps.requestNotificationPermission.run()
        val manager = ModelDownloadManager.getInstance(deps.activity)
        val outcome = manager.startTinyVoca(false)
        if (outcome == ModelDownloadManager.StartResult.METERED_NEEDS_CONFIRMATION) {
            StillwaterUi.showDialog(
                AlertDialog.Builder(deps.activity)
                    .setTitle(R.string.model_download_metered_title)
                    .setMessage(R.string.model_download_metered_message)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val retry = manager.startTinyVoca(true)
                        handleStart(retry, manager, ModelDownloadKind.TINY_VOCA, deps.paintTinyVocaStatus)
                    }
                    .setNegativeButton(R.string.cancel, null),
            )
            return
        }
        handleStart(outcome, manager, ModelDownloadKind.TINY_VOCA, deps.paintTinyVocaStatus)
    }

    fun downloadCactusWhistleModel() {
        deps.requestNotificationPermission.run()
        val manager = ModelDownloadManager.getInstance(deps.activity)
        val outcome = manager.startWhistle(false)
        if (outcome == ModelDownloadManager.StartResult.METERED_NEEDS_CONFIRMATION) {
            StillwaterUi.showDialog(
                AlertDialog.Builder(deps.activity)
                    .setTitle(R.string.model_download_metered_title)
                    .setMessage(R.string.model_download_metered_message)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val retry = manager.startWhistle(true)
                        handleStart(retry, manager, ModelDownloadKind.CACTUS_WHISTLE, deps.paintWhistleStatus)
                    }
                    .setNegativeButton(R.string.cancel, null),
            )
            return
        }
        handleStart(outcome, manager, ModelDownloadKind.CACTUS_WHISTLE, deps.paintWhistleStatus)
    }

    fun downloadMirageModel() {
        deps.requestNotificationPermission.run()
        val manager = ModelDownloadManager.getInstance(deps.activity)
        val outcome = manager.startMirage(false)
        if (outcome == ModelDownloadManager.StartResult.METERED_NEEDS_CONFIRMATION) {
            StillwaterUi.showDialog(
                AlertDialog.Builder(deps.activity)
                    .setTitle(R.string.model_download_metered_title)
                    .setMessage(R.string.model_download_metered_message)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val retry = manager.startMirage(true)
                        handleStart(retry, manager, ModelDownloadKind.MIRAGE, deps.paintMirageStatus)
                    }
                    .setNegativeButton(R.string.cancel, null),
            )
            return
        }
        handleStart(outcome, manager, ModelDownloadKind.MIRAGE, deps.paintMirageStatus)
    }

    fun downloadTsttModel() {
        val items = arrayOf<CharSequence>(
            deps.activity.getString(R.string.speech_input_tstt_variant_tiny),
            deps.activity.getString(R.string.speech_input_tstt_variant_accurate),
        )
        StillwaterUi.showDialog(
            AlertDialog.Builder(deps.activity)
                .setTitle(R.string.speech_input_tstt_choose_title)
                .setItems(items) { _, which ->
                    val chosen = if (which == 1) {
                        TsttModelManifest.Variant.ACCURATE
                    } else {
                        TsttModelManifest.Variant.TINY
                    }
                    RuntimePreferences(deps.activity).setTsttModelVariant(chosen)
                    startTsttDownload()
                }
                .setNegativeButton(R.string.cancel, null),
        )
    }

    private fun startTsttDownload() {
        deps.requestNotificationPermission.run()
        val manager = ModelDownloadManager.getInstance(deps.activity)
        val outcome = manager.startTstt(false)
        if (outcome == ModelDownloadManager.StartResult.METERED_NEEDS_CONFIRMATION) {
            StillwaterUi.showDialog(
                AlertDialog.Builder(deps.activity)
                    .setTitle(R.string.model_download_metered_title)
                    .setMessage(R.string.model_download_metered_message)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val retry = manager.startTstt(true)
                        handleStart(retry, manager, ModelDownloadKind.TSTT, deps.paintWhistleStatus)
                    }
                    .setNegativeButton(R.string.cancel, null),
            )
            return
        }
        handleStart(outcome, manager, ModelDownloadKind.TSTT, deps.paintWhistleStatus)
    }

    private fun handleStart(
        outcome: ModelDownloadManager.StartResult,
        manager: ModelDownloadManager,
        kind: ModelDownloadKind,
        onRunningOrStarted: Runnable,
    ) {
        if (!deps.isChatShellReady.asBoolean) return
        when (outcome) {
            ModelDownloadManager.StartResult.INSUFFICIENT_SPACE -> deps.setChatStatus.accept(
                deps.activity.getString(
                    R.string.model_download_insufficient_space,
                    formatMb(manager.insufficientSpaceRequiredBytes(kind)),
                    formatMb(manager.insufficientSpaceUsableBytes()),
                ),
            )
            ModelDownloadManager.StartResult.ALREADY_RUNNING -> deps.setChatStatus.accept(
                deps.activity.getString(R.string.model_download_already_running),
            )
            ModelDownloadManager.StartResult.SCHEDULE_FAILED -> deps.setChatStatus.accept(
                deps.activity.getString(R.string.model_download_schedule_failed),
            )
            else -> {}
        }
        if (outcome == ModelDownloadManager.StartResult.STARTED ||
            outcome == ModelDownloadManager.StartResult.ALREADY_RUNNING
        ) {
            onRunningOrStarted.run()
        }
    }

    companion object {
        @JvmStatic
        fun formatMb(bytes: Long): String =
            String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}
