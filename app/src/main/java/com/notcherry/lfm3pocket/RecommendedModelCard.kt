@file:Suppress("TooManyFunctions")

package com.notcherry.lfm3pocket

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/** Formats a byte count in GB/MB for user-facing model download prompts. */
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
 * One-tap recommended model download flow using the **2A Pill & Hairline** standard
 * (`docs/design-standards.md`): zero outer card/border, muted kicker + tabular right meta,
 * serif title, single full-width `CircleShape` candle pill CTA, `3dp` rounded progress bar,
 * and quiet `TextButton`s for secondary/destructive actions.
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
    val embeddedInSettings = onOpenSettings == null
    Column(
        modifier
            .fillMaxWidth()
            .padding(vertical = space.space2)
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
        if (!embeddedInSettings) {
            Spacer(Modifier.height(space.space4))
            HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        }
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
private fun StatusHeaderRow(
    dotColor: Color,
    kickerText: String,
    kickerColor: Color,
    trailingText: String?,
    trailingColor: Color? = null,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(space.space2),
            modifier = Modifier.weight(1f),
        ) {
            Box(
                Modifier
                    .size(6.dp)
                    .background(dotColor, CircleShape),
            )
            Text(
                text = kickerText.uppercase(Locale.getDefault()),
                style = type.label,
                color = kickerColor,
            )
        }
        if (!trailingText.isNullOrBlank()) {
            Text(
                text = trailingText,
                style = type.mono,
                color = trailingColor ?: atlas.inkMuted,
            )
        }
    }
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
    val embeddedInSettings = onOpenSettings == null
    IdleVerdictSection(fit, embeddedInSettings)
    if (!inlineNotice.isNullOrBlank()) {
        Spacer(Modifier.height(space.space2))
        Text(text = inlineNotice, style = type.bodySmall, color = atlas.danger)
    }
    Spacer(Modifier.height(space.space3))
    IdleActions(packageName, fit, onDownload, onOpenSettings)
}

@Composable
private fun IdleVerdictSection(fit: FitSnapshot?, embeddedInSettings: Boolean) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    when (val verdict = fit?.verdict) {
        null -> {
            StatusHeaderRow(
                dotColor = atlas.inkMuted,
                kickerText = stringResource(R.string.rec_model_kicker_recommended),
                kickerColor = atlas.inkMuted,
                trailingText = null,
            )
            Spacer(Modifier.height(6.dp))
            Text(text = stringResource(R.string.rec_model_title), style = type.title, color = atlas.ink)
            Spacer(Modifier.height(4.dp))
            Text(text = stringResource(R.string.rec_model_checking), style = type.bodySmall, color = atlas.inkMuted)
        }
        is FitVerdict.Recommended -> ReadyVariantInfo(
            variant = verdict.variant,
            kickerText = stringResource(R.string.rec_model_kicker_recommended),
            dotColor = atlas.ok,
            fitText = stringResource(R.string.rec_model_fit_ok, formatRamGb(fit.totalRamMb)),
            fitColor = atlas.ok,
            detailText = if (verdict.cpuSlowWarning) stringResource(R.string.rec_model_cpu_slow_note) else null,
            embeddedInSettings = embeddedInSettings,
        )
        is FitVerdict.TightRamFallback -> ReadyVariantInfo(
            variant = verdict.variant,
            kickerText = stringResource(R.string.rec_model_kicker_compact),
            dotColor = atlas.warn,
            fitText = stringResource(R.string.rec_model_fit_tight_ram, formatRamGb(fit.totalRamMb)),
            fitColor = atlas.warn,
            detailText = stringResource(R.string.rec_model_tight_ram_detail),
            embeddedInSettings = embeddedInSettings,
        )
        is FitVerdict.TightStorageFallback -> ReadyVariantInfo(
            variant = verdict.variant,
            kickerText = stringResource(R.string.rec_model_kicker_compact),
            dotColor = atlas.warn,
            fitText = stringResource(R.string.rec_model_fit_tight_storage),
            fitColor = atlas.warn,
            detailText = stringResource(
                R.string.rec_model_tight_storage_detail,
                formatModelSize(verdict.requiredBytesForPreferred),
                formatModelSize(verdict.availableBytes),
            ),
            embeddedInSettings = embeddedInSettings,
        )
        is FitVerdict.Blocked -> BlockedVariantInfo(verdict)
    }
}

@Composable
private fun IdleActions(
    packageName: String,
    fit: FitSnapshot?,
    onDownload: (RecommendedModelVariant) -> Unit,
    onOpenSettings: (() -> Unit)?,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val verdict = fit?.verdict
    val targetVariant = targetVariantFor(verdict)
    val hasPartial = (fit?.partialBytes ?: 0L) > 0L
    Column(
        modifier = Modifier.fillMaxWidth(),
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
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 52.dp)
                    .testTag("$packageName:id/chat_empty_download_recommended"),
                shape = CircleShape,
                colors = StillwaterControls.buttonColors(),
            ) {
                Text(stringResource(ctaRes), style = type.body.copy(color = atlas.candleInk))
            }
        }
        IdleFooterRow(packageName, targetVariant, onOpenSettings)
    }
}

private fun targetVariantFor(verdict: FitVerdict?): RecommendedModelVariant? = when (verdict) {
    is FitVerdict.Recommended -> verdict.variant
    is FitVerdict.TightRamFallback -> verdict.variant
    is FitVerdict.TightStorageFallback -> verdict.variant
    else -> null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IdleFooterRow(
    packageName: String,
    targetVariant: RecommendedModelVariant?,
    onOpenSettings: (() -> Unit)?,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    if (onOpenSettings == null) {
        if (targetVariant != null) {
            Text(
                text = stringResource(R.string.rec_model_privacy_note, targetVariant.licenseName),
                style = type.bodySmall,
                color = atlas.inkMuted,
            )
        }
        return
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
    ) {
        if (targetVariant != null) {
            Text(
                text = stringResource(R.string.rec_model_privacy_note, targetVariant.licenseName),
                style = type.bodySmall,
                color = atlas.inkMuted,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(end = space.space2, top = space.space1),
            )
        }
        val labelRes = if (targetVariant != null) {
            R.string.rec_model_cta_choose_manually
        } else {
            R.string.chat_empty_open_settings
        }
        TextButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .heightIn(min = 48.dp)
                .testTag("$packageName:id/chat_empty_open_settings"),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
            colors = StillwaterControls.textButtonColors(),
        ) {
            Text(stringResource(labelRes) + " ›", color = atlas.inkSoft)
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ReadyVariantInfo(
    variant: RecommendedModelVariant,
    kickerText: String,
    dotColor: Color,
    fitText: String,
    fitColor: Color,
    detailText: String?,
    embeddedInSettings: Boolean,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val summaryRes = if (variant.isOmni) R.string.rec_model_summary_omni else R.string.rec_model_summary_text
    StatusHeaderRow(
        dotColor = dotColor,
        kickerText = kickerText,
        kickerColor = atlas.inkMuted,
        trailingText = formatModelSize(variant.totalBytes),
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = variant.displayName,
        style = if (embeddedInSettings) type.title else type.headline,
        color = atlas.ink,
    )
    Spacer(Modifier.height(space.space1))
    Text(text = stringResource(summaryRes), style = type.bodySmall, color = atlas.inkSoft)
    Spacer(Modifier.height(space.space1))
    Text(text = fitText, style = type.bodySmall, color = fitColor)
    if (!detailText.isNullOrBlank()) {
        Spacer(Modifier.height(space.space1))
        Text(text = detailText, style = type.bodySmall, color = atlas.inkMuted)
    }
}

@Composable
private fun BlockedVariantInfo(verdict: FitVerdict.Blocked) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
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
    val trailing = if (verdict.reason == BlockReason.INSUFFICIENT_RAM) {
        "${formatRamGb(verdict.totalRamMb)} GB"
    } else {
        null
    }
    StatusHeaderRow(
        dotColor = atlas.danger,
        kickerText = stringResource(R.string.rec_model_kicker_unavailable),
        kickerColor = atlas.danger,
        trailingText = trailing,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = stringResource(R.string.rec_model_blocked_title),
        style = type.title,
        color = atlas.ink,
    )
    Spacer(Modifier.height(space.space1))
    Text(text = message, style = type.bodySmall, color = atlas.inkSoft)
}

@Composable
private fun QueuedBody(packageName: String, displayName: String, onCancel: () -> Unit) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    StatusHeaderRow(
        dotColor = atlas.accent,
        kickerText = stringResource(R.string.rec_model_kicker_downloading),
        kickerColor = atlas.inkSoft,
        trailingText = null,
    )
    Spacer(Modifier.height(6.dp))
    Text(text = displayName, style = type.title, color = atlas.ink)
    Spacer(Modifier.height(space.space3))
    LinearProgressIndicator(
        modifier = Modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(CircleShape),
        color = atlas.accent,
        trackColor = atlas.border,
    )
    Spacer(Modifier.height(space.space2))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.model_download_starting),
            style = type.bodySmall,
            color = atlas.inkMuted,
            modifier = Modifier.weight(1f),
        )
        CancelButton(packageName, onCancel)
    }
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
    val stepText = downloadStepText(state)
    StatusHeaderRow(
        dotColor = atlas.accent,
        kickerText = stringResource(R.string.rec_model_kicker_downloading),
        kickerColor = atlas.inkSoft,
        trailingText = "${(fraction * 100f).toInt()}%",
        trailingColor = atlas.ink,
    )
    Spacer(Modifier.height(6.dp))
    Text(text = state.displayName, style = type.title, color = atlas.ink)
    Spacer(Modifier.height(2.dp))
    Text(text = stepText, style = type.bodySmall, color = atlas.inkMuted)
    Spacer(Modifier.height(space.space3))
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
        color = atlas.accent,
        trackColor = atlas.border,
    )
    Spacer(Modifier.height(space.space2))
    DownloadingMetaRow(packageName, state, onCancel)
}

@Composable
private fun downloadStepText(state: RecommendedDownloadState.Downloading): String =
    if (state.fileCount > 1) {
        val stepRes = if (state.fileIndex >= 2) {
            R.string.rec_model_step_projector
        } else {
            R.string.rec_model_step_model
        }
        stringResource(stepRes, state.fileIndex, state.fileCount)
    } else {
        stringResource(R.string.rec_model_downloading_title)
    }

@Composable
private fun DownloadingMetaRow(
    packageName: String,
    state: RecommendedDownloadState.Downloading,
    onCancel: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val etaLabel = formatEta(state.etaSeconds)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "${formatModelSize(state.downloadedBytes)} / ${formatModelSize(state.totalBytes)}",
            style = type.mono,
            color = atlas.inkMuted,
        )
        if (etaLabel != null) {
            Text(text = etaLabel, style = type.bodySmall, color = atlas.inkMuted)
        }
    }
    Spacer(Modifier.height(space.space1))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.rec_model_background_note),
            style = type.bodySmall,
            color = atlas.inkMuted,
            modifier = Modifier.weight(1f).padding(end = space.space2),
        )
        CancelButton(packageName, onCancel)
    }
}

@Composable
private fun CompletedBody(displayName: String) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    StatusHeaderRow(
        dotColor = atlas.ok,
        kickerText = stringResource(R.string.model_status_loaded),
        kickerColor = atlas.ok,
        trailingText = null,
    )
    Spacer(Modifier.height(6.dp))
    Text(text = stringResource(R.string.chat_empty_loading_model_title), style = type.title, color = atlas.ink)
    Spacer(Modifier.height(space.space1))
    Text(text = displayName, style = type.bodySmall, color = atlas.inkSoft)
}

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
    val messageRes = downloadErrorMessageRes(state.kind)
    StatusHeaderRow(
        dotColor = atlas.danger,
        kickerText = stringResource(R.string.rec_model_kicker_paused),
        kickerColor = atlas.danger,
        trailingText = if (state.hasPartialFiles) stringResource(R.string.rec_model_progress_saved) else null,
    )
    Spacer(Modifier.height(6.dp))
    Text(text = state.displayName, style = type.title, color = atlas.ink)
    Spacer(Modifier.height(space.space1))
    Text(text = stringResource(messageRes), style = type.bodySmall, color = atlas.inkSoft)
    Spacer(Modifier.height(space.space3))
    Button(
        onClick = onRetry,
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .heightIn(min = 52.dp)
            .testTag("$packageName:id/chat_empty_download_retry"),
        shape = CircleShape,
        colors = StillwaterControls.buttonColors(),
    ) {
        val labelRes = if (state.hasPartialFiles) R.string.rec_model_cta_resume else R.string.rec_model_cta_retry
        Text(stringResource(labelRes), style = type.body.copy(color = atlas.candleInk))
    }
    FailedSecondaryRow(packageName, state.hasPartialFiles, onDiscard, onOpenSettings)
}

private fun downloadErrorMessageRes(kind: DownloadErrorKind): Int = when (kind) {
    DownloadErrorKind.NO_NETWORK -> R.string.rec_model_err_no_network
    DownloadErrorKind.INSUFFICIENT_SPACE -> R.string.rec_model_err_no_space
    DownloadErrorKind.SHA_MISMATCH -> R.string.rec_model_err_sha_mismatch
    DownloadErrorKind.HTTP_ERROR -> R.string.rec_model_err_server
    DownloadErrorKind.INTERRUPTED -> R.string.rec_model_err_interrupted
    DownloadErrorKind.UNKNOWN -> R.string.rec_model_err_unknown
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FailedSecondaryRow(
    packageName: String,
    hasPartialFiles: Boolean,
    onDiscard: () -> Unit,
    onOpenSettings: (() -> Unit)?,
) {
    if (!hasPartialFiles && onOpenSettings == null) return
    val atlas = MaterialTheme.atlasColors
    Spacer(Modifier.height(MaterialTheme.atlasSpacing.space1))
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
    ) {
        if (hasPartialFiles) {
            TextButton(
                onClick = onDiscard,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 48.dp)
                    .testTag("$packageName:id/chat_empty_download_discard"),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                colors = StillwaterControls.dangerTextColors(),
            ) {
                Text(stringResource(R.string.rec_model_cta_discard))
            }
        }
        if (onOpenSettings != null) {
            TextButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 48.dp)
                    .testTag("$packageName:id/chat_empty_open_settings"),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                colors = StillwaterControls.textButtonColors(),
            ) {
                Text(stringResource(R.string.chat_empty_open_settings) + " ›", color = atlas.inkSoft)
            }
        }
    }
}

@Composable
private fun CancelButton(packageName: String, onCancel: () -> Unit) {
    TextButton(
        onClick = onCancel,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 48.dp)
            .testTag("$packageName:id/chat_empty_download_cancel"),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        colors = StillwaterControls.dangerTextColors(),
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
