@file:Suppress("TooManyFunctions")

package com.notcherry.lfm3pocket

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private data class FitSnapshot(
    val verdict: FitVerdict,
    val totalRamMb: Long,
    val partialBytes: Long,
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Formats a byte count in GB/MB for user-facing model download cards. */
internal fun formatModelSize(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val gb = safe / 1_000_000_000.0
    return if (gb >= 1.0) {
        String.format(Locale.getDefault(), "%.2f GB", gb)
    } else {
        ModelDownloadDialogs.formatMb(safe)
    }
}

/** Starts, confirms metered network, or cancels the managed recommended LFM3 download. */
internal object RecommendedModelStarter {
    fun start(
        context: Context,
        variant: RecommendedModelVariant,
        onNotice: (String) -> Unit,
    ) {
        val activity = context.findActivity()
        if (activity is MainActivity) {
            activity.requestNotificationPermissionForModelDownloadIfNeeded()
        }
        RuntimePreferences(context).setRecommendedModelVariantId(variant.id)
        RecommendedModelDownloadTask.clearTerminalState()
        val manager = ModelDownloadManager.getInstance(context)
        val outcome = manager.startRecommendedLfm3(false)
        if (outcome == ModelDownloadManager.StartResult.METERED_NEEDS_CONFIRMATION && activity != null) {
            StillwaterUi.showDialog(
                AlertDialog.Builder(activity)
                    .setTitle(R.string.model_download_metered_title)
                    .setMessage(R.string.model_download_metered_message)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        reportStartOutcome(context, manager.startRecommendedLfm3(true), manager, onNotice)
                    }
                    .setNegativeButton(R.string.cancel, null),
            )
            return
        }
        reportStartOutcome(context, outcome, manager, onNotice)
    }

    fun cancel(context: Context) {
        ModelDownloadManager.getInstance(context).cancel(ModelDownloadKind.RECOMMENDED_LFM3)
        RecommendedModelDownloadTask.clearQueuedState()
    }

    fun discardPartials(context: Context, variant: RecommendedModelVariant) {
        RecommendedModelDownloadTask.discardPartials(RecommendedModelDownloadTask.modelsDir(context), variant)
        RecommendedModelDownloadTask.clearTerminalState()
    }

    private fun reportStartOutcome(
        context: Context,
        outcome: ModelDownloadManager.StartResult,
        manager: ModelDownloadManager,
        onNotice: (String) -> Unit,
    ) {
        val message = when (outcome) {
            ModelDownloadManager.StartResult.INSUFFICIENT_SPACE -> context.getString(
                R.string.model_download_insufficient_space,
                formatModelSize(manager.insufficientSpaceRequiredBytes(ModelDownloadKind.RECOMMENDED_LFM3)),
                formatModelSize(manager.insufficientSpaceUsableBytes()),
            )
            ModelDownloadManager.StartResult.ALREADY_RUNNING ->
                context.getString(R.string.model_download_already_running)
            ModelDownloadManager.StartResult.SCHEDULE_FAILED ->
                context.getString(R.string.model_download_schedule_failed)
            else -> null
        }
        if (message != null) onNotice(message)
    }
}

/**
 * One-tap recommended model download card with device-fit verdict, resume-aware
 * progress & ETA, and human-readable errors. Used in [EmptyConversationCards]
 * and [ModelImportSettingsSection].
 */
@Composable
fun RecommendedModelCard(
    packageName: String,
    onOpenSettings: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val downloadState by RecommendedModelDownloadTask.state.collectAsState()
    var refreshTick by remember { mutableIntStateOf(0) }
    var fit by remember { mutableStateOf<FitSnapshot?>(null) }
    var inlineNotice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(refreshTick, downloadState is RecommendedDownloadState.Idle) {
        fit = withContext(Dispatchers.IO) { sampleFit(context) }
    }

    val atlas = MaterialTheme.atlasColors
    val space = MaterialTheme.atlasSpacing
    val borderColor = when (downloadState) {
        is RecommendedDownloadState.Downloading, is RecommendedDownloadState.Queued -> atlas.accent
        is RecommendedDownloadState.Failed -> atlas.danger
        else -> atlas.borderStrong
    }
    Column(
        modifier
            .fillMaxWidth()
            .background(atlas.surfaceRaised, MaterialTheme.shapes.large)
            .border(1.dp, borderColor, MaterialTheme.shapes.large)
            .padding(space.space4)
            .testTag("$packageName:id/recommended_model_card"),
    ) {
        CardStateBody(
            packageName = packageName,
            state = downloadState,
            fit = fit,
            inlineNotice = inlineNotice,
            onDownload = { variant ->
                inlineNotice = null
                RecommendedModelStarter.start(context, variant) { inlineNotice = it }
            },
            onCancel = { RecommendedModelStarter.cancel(context) },
            onDiscard = { variant ->
                scope.launch {
                    withContext(Dispatchers.IO) { RecommendedModelStarter.discardPartials(context, variant) }
                    refreshTick++
                }
            },
            onOpenSettings = onOpenSettings,
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun CardStateBody(
    packageName: String,
    state: RecommendedDownloadState,
    fit: FitSnapshot?,
    inlineNotice: String?,
    onDownload: (RecommendedModelVariant) -> Unit,
    onCancel: () -> Unit,
    onDiscard: (RecommendedModelVariant) -> Unit,
    onOpenSettings: (() -> Unit)?,
) {
    when (state) {
        is RecommendedDownloadState.Queued -> QueuedBody(packageName, state.displayName, onCancel)
        is RecommendedDownloadState.Downloading -> DownloadingBody(packageName, state, onCancel)
        is RecommendedDownloadState.Completed -> CompletedBody(state.displayName)
        is RecommendedDownloadState.Failed -> {
            val variant = RecommendedModelManifest.byId(state.variantId) ?: RecommendedModelManifest.OMNI_Q4_K_M
            FailedBody(
                packageName = packageName,
                state = state,
                onRetry = { onDownload(variant) },
                onDiscard = { onDiscard(variant) },
                onOpenSettings = onOpenSettings,
            )
        }
        RecommendedDownloadState.Idle -> IdleBody(packageName, fit, inlineNotice, onDownload, onOpenSettings)
    }
}

private fun sampleFit(context: Context): FitSnapshot {
    val dir = RecommendedModelDownloadTask.modelsDir(context)
    val savedId = RuntimePreferences(context).recommendedModelVariantId()
    val probe = RecommendedModelManifest.byId(savedId) ?: RecommendedModelManifest.OMNI_Q4_K_M
    val partial = RecommendedModelDownloadTask.existingPartialBytes(dir, probe)
    val caps = DeviceCapabilitiesReader.read(context, partial)
    return FitSnapshot(DeviceFitEvaluator.evaluate(caps), caps.totalRamMb, partial)
}

@Composable
private fun IdleBody(
    packageName: String,
    fit: FitSnapshot?,
    inlineNotice: String?,
    onDownload: (RecommendedModelVariant) -> Unit,
    onOpenSettings: (() -> Unit)?,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Text(text = stringResource(R.string.rec_model_title), style = type.title, color = atlas.ink)
    Spacer(Modifier.height(space.space1))
    IdleVerdictSection(fit)
    if (!inlineNotice.isNullOrBlank()) {
        Spacer(Modifier.height(space.space2))
        Text(text = inlineNotice, style = type.bodySmall, color = atlas.danger)
    }
    Spacer(Modifier.height(space.space3))
    IdleActions(packageName, fit, onDownload, onOpenSettings)
}

@Composable
private fun IdleVerdictSection(fit: FitSnapshot?) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    when (val verdict = fit?.verdict) {
        null -> Text(text = stringResource(R.string.rec_model_checking), style = type.bodySmall, color = atlas.inkSoft)
        is FitVerdict.Recommended -> ReadyVariantInfo(
            variant = verdict.variant,
            badgeText = stringResource(R.string.rec_model_fit_ok, formatRamGb(fit.totalRamMb)),
            badgeColor = atlas.ok,
            detailText = if (verdict.cpuSlowWarning) stringResource(R.string.rec_model_cpu_slow_note) else null,
        )
        is FitVerdict.TightRamFallback -> ReadyVariantInfo(
            variant = verdict.variant,
            badgeText = stringResource(R.string.rec_model_fit_tight_ram, formatRamGb(fit.totalRamMb)),
            badgeColor = atlas.warn,
            detailText = stringResource(R.string.rec_model_tight_ram_detail),
        )
        is FitVerdict.TightStorageFallback -> ReadyVariantInfo(
            variant = verdict.variant,
            badgeText = stringResource(R.string.rec_model_fit_tight_storage),
            badgeColor = atlas.warn,
            detailText = stringResource(
                R.string.rec_model_tight_storage_detail,
                formatModelSize(verdict.requiredBytesForPreferred),
                formatModelSize(verdict.availableBytes),
            ),
        )
        is FitVerdict.Blocked -> BlockedVariantInfo(verdict)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IdleActions(
    packageName: String,
    fit: FitSnapshot?,
    onDownload: (RecommendedModelVariant) -> Unit,
    onOpenSettings: (() -> Unit)?,
) {
    val atlas = MaterialTheme.atlasColors
    val space = MaterialTheme.atlasSpacing
    val verdict = fit?.verdict
    val targetVariant = when (verdict) {
        is FitVerdict.Recommended -> verdict.variant
        is FitVerdict.TightRamFallback -> verdict.variant
        is FitVerdict.TightStorageFallback -> verdict.variant
        else -> null
    }
    val hasPartial = (fit?.partialBytes ?: 0L) > 0L
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(space.space2),
        verticalArrangement = Arrangement.spacedBy(space.space2),
    ) {
        if (targetVariant != null) {
            val ctaRes = when {
                hasPartial -> R.string.rec_model_cta_resume
                verdict is FitVerdict.TightRamFallback -> R.string.rec_model_cta_download_smaller
                else -> R.string.rec_model_cta_download
            }
            Button(
                onClick = { onDownload(targetVariant) },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 42.dp)
                    .testTag("$packageName:id/chat_empty_download_recommended"),
                shape = MaterialTheme.shapes.medium,
                colors = StillwaterControls.buttonColors(),
            ) {
                Text(stringResource(ctaRes))
            }
        }
        if (onOpenSettings != null) {
            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 42.dp)
                    .testTag("$packageName:id/chat_empty_open_settings"),
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, atlas.borderStrong),
                colors = StillwaterControls.outlinedColors(),
            ) {
                Text(stringResource(R.string.chat_empty_open_settings))
            }
        }
    }
}

@Composable
private fun ReadyVariantInfo(
    variant: RecommendedModelVariant,
    badgeText: String,
    badgeColor: Color,
    detailText: String?,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val summaryRes = if (variant.isOmni) R.string.rec_model_summary_omni else R.string.rec_model_summary_text
    Text(
        text = "${variant.displayName} · ${formatModelSize(variant.totalBytes)}",
        style = type.mono,
        color = atlas.accent,
    )
    Spacer(Modifier.height(space.space1))
    Text(text = stringResource(summaryRes), style = type.bodySmall, color = atlas.inkSoft)
    Spacer(Modifier.height(space.space1))
    Text(text = badgeText, style = type.label, color = badgeColor)
    if (!detailText.isNullOrBlank()) {
        Spacer(Modifier.height(space.space1))
        Text(text = detailText, style = type.bodySmall, color = atlas.inkSoft)
    }
    Spacer(Modifier.height(space.space2))
    Text(
        text = stringResource(R.string.rec_model_privacy_note, variant.licenseName),
        style = type.bodySmall,
        color = atlas.inkMuted,
    )
}

@Composable
private fun BlockedVariantInfo(verdict: FitVerdict.Blocked) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val message = when (verdict.reason) {
        BlockReason.UNSUPPORTED_ARCH -> stringResource(R.string.rec_model_blocked_arch)
        BlockReason.INSUFFICIENT_RAM -> stringResource(
            R.string.rec_model_blocked_ram,
            formatRamGb(verdict.totalRamMb),
        )
        BlockReason.INSUFFICIENT_STORAGE -> stringResource(
            R.string.rec_model_blocked_storage,
            formatModelSize(verdict.requiredStorageBytes),
            formatModelSize(verdict.availableStorageBytes),
        )
    }
    Text(text = message, style = type.bodySmall, color = atlas.danger)
}

@Composable
private fun QueuedBody(packageName: String, displayName: String, onCancel: () -> Unit) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Text(text = stringResource(R.string.rec_model_downloading_title), style = type.title, color = atlas.ink)
    Spacer(Modifier.height(space.space1))
    Text(text = displayName, style = type.mono, color = atlas.accent)
    Spacer(Modifier.height(space.space2))
    LinearProgressIndicator(
        modifier = Modifier.fillMaxWidth(),
        color = atlas.accent,
        trackColor = atlas.border,
    )
    Spacer(Modifier.height(space.space2))
    Text(text = stringResource(R.string.model_download_starting), style = type.bodySmall, color = atlas.inkSoft)
    Spacer(Modifier.height(space.space2))
    CancelButton(packageName, onCancel)
}

@Composable
private fun DownloadingBody(
    packageName: String,
    state: RecommendedDownloadState.Downloading,
    onCancel: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val fraction = if (state.totalBytes > 0L) {
        (state.downloadedBytes.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val percent = (fraction * 100f).toInt()
    val etaLabel = formatEta(state.etaSeconds)
    Text(text = stringResource(R.string.rec_model_downloading_title), style = type.title, color = atlas.ink)
    Spacer(Modifier.height(space.space1))
    val stepSuffix = if (state.fileCount > 1) " (${state.fileIndex}/${state.fileCount})" else ""
    Text(text = "${state.displayName}$stepSuffix", style = type.mono, color = atlas.accent)
    Spacer(Modifier.height(space.space2))
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier.fillMaxWidth(),
        color = atlas.accent,
        trackColor = atlas.border,
    )
    Spacer(Modifier.height(space.space1))
    val progressLine = buildString {
        append("$percent% · ${formatModelSize(state.downloadedBytes)} / ${formatModelSize(state.totalBytes)}")
        if (etaLabel != null) append(" · $etaLabel")
    }
    Text(text = progressLine, style = type.bodySmall, color = atlas.inkSoft)
    Spacer(Modifier.height(space.space1))
    Text(text = stringResource(R.string.rec_model_background_note), style = type.bodySmall, color = atlas.inkMuted)
    Spacer(Modifier.height(space.space2))
    CancelButton(packageName, onCancel)
}

@Composable
private fun CompletedBody(displayName: String) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Text(text = stringResource(R.string.chat_empty_loading_model_title), style = type.title, color = atlas.ink)
    Spacer(Modifier.height(space.space1))
    Text(text = displayName, style = type.mono, color = atlas.ok)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FailedBody(
    packageName: String,
    state: RecommendedDownloadState.Failed,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
    onOpenSettings: (() -> Unit)?,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val messageRes = when (state.kind) {
        DownloadErrorKind.NO_NETWORK -> R.string.rec_model_err_no_network
        DownloadErrorKind.INSUFFICIENT_SPACE -> R.string.rec_model_err_no_space
        DownloadErrorKind.SHA_MISMATCH -> R.string.rec_model_err_sha_mismatch
        DownloadErrorKind.HTTP_ERROR -> R.string.rec_model_err_server
        DownloadErrorKind.INTERRUPTED -> R.string.rec_model_err_interrupted
        DownloadErrorKind.UNKNOWN -> R.string.rec_model_err_unknown
    }
    Text(text = stringResource(R.string.rec_model_err_title), style = type.title, color = atlas.danger)
    Spacer(Modifier.height(space.space1))
    Text(text = stringResource(messageRes), style = type.bodySmall, color = atlas.inkSoft)
    Spacer(Modifier.height(space.space3))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(space.space2),
        verticalArrangement = Arrangement.spacedBy(space.space2),
    ) {
        Button(
            onClick = onRetry,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .heightIn(min = 42.dp)
                .testTag("$packageName:id/chat_empty_download_retry"),
            shape = MaterialTheme.shapes.medium,
            colors = StillwaterControls.buttonColors(),
        ) {
            val labelRes = if (state.hasPartialFiles) R.string.rec_model_cta_resume else R.string.rec_model_cta_retry
            Text(stringResource(labelRes))
        }
        if (state.hasPartialFiles) {
            TextButton(
                onClick = onDiscard,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("$packageName:id/chat_empty_download_discard"),
                colors = ButtonDefaults.textButtonColors(contentColor = atlas.danger),
            ) {
                Text(stringResource(R.string.rec_model_cta_discard))
            }
        }
        if (onOpenSettings != null) {
            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 42.dp)
                    .testTag("$packageName:id/chat_empty_open_settings"),
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, atlas.borderStrong),
                colors = StillwaterControls.outlinedColors(),
            ) {
                Text(stringResource(R.string.chat_empty_open_settings))
            }
        }
    }
}

@Composable
private fun CancelButton(packageName: String, onCancel: () -> Unit) {
    val atlas = MaterialTheme.atlasColors
    OutlinedButton(
        onClick = onCancel,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 42.dp)
            .testTag("$packageName:id/chat_empty_download_cancel"),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, atlas.danger),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = atlas.danger),
    ) {
        Text(stringResource(R.string.model_download_cancel))
    }
}

@Composable
private fun formatEta(seconds: Long?): String? {
    if (seconds == null || seconds <= 0L) return null
    return if (seconds >= 60L) {
        val minutes = ((seconds + 30L) / 60L).toInt().coerceAtLeast(1)
        pluralStringResource(R.plurals.rec_model_eta_minutes, minutes, minutes)
    } else {
        val secs = seconds.toInt().coerceAtLeast(1)
        pluralStringResource(R.plurals.rec_model_eta_seconds, secs, secs)
    }
}

private fun formatRamGb(totalRamMb: Long): String =
    String.format(Locale.getDefault(), "%.1f", totalRamMb / 1024.0)
