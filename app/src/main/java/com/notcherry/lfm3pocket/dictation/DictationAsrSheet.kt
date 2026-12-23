package com.notcherry.lfm3pocket.dictation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.AppLanguage
import com.notcherry.lfm3pocket.ModelDownloadKind
import com.notcherry.lfm3pocket.ModelDownloadManager
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.SpeechInputMode
import com.notcherry.lfm3pocket.TsttModelManifest
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DictationAsrSheet(
    asrStatus: DictationAsrStatus,
    onDismiss: () -> Unit,
    onSelectEngine: (DictationAsrChoice) -> Unit,
    onDownloadParakeetV3: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelParakeetV3: () -> Unit,
    onRemoveParakeetV3: () -> Unit,
    onDownloadDiarization: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelDiarization: () -> Unit,
    onRemoveDiarization: () -> Unit,
    onDownloadNemotronLiveAsr: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelNemotronLiveAsr: () -> Unit,
    onRemoveNemotronLiveAsr: () -> Unit,
    onDownloadNemotronLiveDiar: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelNemotronLiveDiar: () -> Unit,
    onRemoveNemotronLiveDiar: () -> Unit,
    onDownloadTstt: (TsttModelManifest.Variant, Boolean) -> ModelDownloadManager.StartResult,
    onDownloadWhistle: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelDownload: (ModelDownloadKind) -> Unit,
    onNotice: (String) -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = atlas.surfaceRaised,
        contentColor = atlas.ink,
    ) {
        DictationAsrSheetContent(
            asrStatus = asrStatus,
            onSelectEngine = onSelectEngine,
            onDownloadParakeetV3 = onDownloadParakeetV3,
            onCancelParakeetV3 = onCancelParakeetV3,
            onRemoveParakeetV3 = onRemoveParakeetV3,
            onDownloadDiarization = onDownloadDiarization,
            onCancelDiarization = onCancelDiarization,
            onRemoveDiarization = onRemoveDiarization,
            onDownloadNemotronLiveAsr = onDownloadNemotronLiveAsr,
            onCancelNemotronLiveAsr = onCancelNemotronLiveAsr,
            onRemoveNemotronLiveAsr = onRemoveNemotronLiveAsr,
            onDownloadNemotronLiveDiar = onDownloadNemotronLiveDiar,
            onCancelNemotronLiveDiar = onCancelNemotronLiveDiar,
            onRemoveNemotronLiveDiar = onRemoveNemotronLiveDiar,
            onDownloadTstt = onDownloadTstt,
            onDownloadWhistle = onDownloadWhistle,
            onCancelDownload = onCancelDownload,
            onNotice = onNotice,
        )
    }
}

/**
 * Sheet content without the modal wrapper, so Paparazzi can render the exact
 * grouping Dawid approves. Two jobs, never mixed: Live (downloaded = on,
 * nothing to select) vs Saved Transcribe (exactly one Selected model),
 * plus Speakers as an automatic add-on.
 */
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun DictationAsrSheetContent(
    asrStatus: DictationAsrStatus,
    onSelectEngine: (DictationAsrChoice) -> Unit,
    onDownloadParakeetV3: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelParakeetV3: () -> Unit,
    onRemoveParakeetV3: () -> Unit,
    onDownloadDiarization: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelDiarization: () -> Unit,
    onRemoveDiarization: () -> Unit,
    onDownloadNemotronLiveAsr: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelNemotronLiveAsr: () -> Unit,
    onRemoveNemotronLiveAsr: () -> Unit,
    onDownloadNemotronLiveDiar: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelNemotronLiveDiar: () -> Unit,
    onRemoveNemotronLiveDiar: () -> Unit,
    onDownloadTstt: (TsttModelManifest.Variant, Boolean) -> ModelDownloadManager.StartResult,
    onDownloadWhistle: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelDownload: (ModelDownloadKind) -> Unit,
    onNotice: (String) -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val typeRoles = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    var pendingMeteredAction by remember { mutableStateOf<(() -> ModelDownloadManager.StartResult)?>(null) }
    var showRemoveParakeetConfirm by remember { mutableStateOf(false) }
    var showRemoveDiarizationConfirm by remember { mutableStateOf(false) }
    var showRemoveLiveAsrConfirm by remember { mutableStateOf(false) }
    var showRemoveLiveDiarConfirm by remember { mutableStateOf(false) }
    // Model choice is the point of this sheet: show the catalog, do not bury it.
    val context = LocalContext.current
    val languageTag = AppLanguage.effectiveLocale(context).toLanguageTag()
    val recommended = DictationRecommendedPack.forLanguage(languageTag)

    val startedMsg = stringResource(R.string.dictation_asr_download_started)
    val spaceMsg = stringResource(R.string.dictation_asr_download_space_error)
    val failedMsg = stringResource(R.string.dictation_asr_download_failed)

    fun handleStart(
        result: ModelDownloadManager.StartResult,
        retryMetered: () -> ModelDownloadManager.StartResult,
    ) {
        when (result) {
            ModelDownloadManager.StartResult.STARTED -> onNotice(startedMsg)
            ModelDownloadManager.StartResult.ALREADY_RUNNING -> onNotice(startedMsg)
            ModelDownloadManager.StartResult.METERED_NEEDS_CONFIRMATION -> pendingMeteredAction = retryMetered
            ModelDownloadManager.StartResult.INSUFFICIENT_SPACE -> onNotice(spaceMsg)
            ModelDownloadManager.StartResult.SCHEDULE_FAILED -> onNotice(failedMsg)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = space.screen, vertical = space.space2),
    ) {
        Text(
            text = stringResource(R.string.dictation_sheet_asr_title),
            style = typeRoles.title,
            color = atlas.ink,
        )
        Spacer(Modifier.height(space.space1))
        Text(
            text = stringResource(R.string.dictation_sheet_asr_hint),
            style = typeRoles.bodySmall,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space2))

        // One honest summary line per job. "Selected" exists only in
        // Saved; Live and Speakers are downloaded = on.
        val savedLabel = when {
            asrStatus.nemotronActive -> stringResource(R.string.dictation_asr_ready_nemotron)
            asrStatus.parakeetV3Active -> stringResource(R.string.dictation_asr_ready_parakeet_v3)
            asrStatus.activeBackend == SpeechInputMode.TSTT_STT -> stringResource(
                R.string.dictation_asr_ready_tstt,
                asrStatus.activeTsttVariant?.wireName ?: "custom",
            )
            asrStatus.activeBackend == SpeechInputMode.CACTUS_WHISTLE_STT ->
                stringResource(R.string.dictation_asr_ready_whistle)
            else -> stringResource(R.string.dictation_asr_not_installed)
        }
        Text(
            text = stringResource(
                if (asrStatus.nemotronLiveAsrReady) {
                    R.string.dictation_live_summary_ready
                } else {
                    R.string.dictation_live_summary_missing
                },
            ),
            style = typeRoles.bodySmall,
            color = if (asrStatus.nemotronLiveAsrReady) atlas.ok else atlas.inkMuted,
        )
        Text(
            text = savedLabel,
            style = typeRoles.bodySmall,
            color = if (asrStatus.hasReadyBackend) atlas.ok else atlas.warn,
        )
        Text(
            text = stringResource(
                if (asrStatus.diarizationAvailable) {
                    R.string.dictation_speakers_summary_ready
                } else {
                    R.string.dictation_speakers_summary_missing
                },
            ),
            style = typeRoles.bodySmall,
            color = if (asrStatus.diarizationAvailable) atlas.ok else atlas.inkMuted,
        )

        // Warnings instead of silent substitution: a selected pack that
        // is gone would fall back to another engine; tstt on a non-English
        // UI transcribes Polish poorly. Say both out loud.
        val selectedPackMissing = when (asrStatus.selectedChoice) {
            DictationAsrChoice.NEMOTRON -> !asrStatus.nemotronLiveAsrReady
            DictationAsrChoice.PARAKEET_V3 -> !asrStatus.parakeetV3Ready
            DictationAsrChoice.TSTT -> !asrStatus.tsttReady
            DictationAsrChoice.WHISTLE -> !asrStatus.whistleReady
            DictationAsrChoice.AUTO -> false
        }
        if (selectedPackMissing && asrStatus.hasReadyBackend) {
            Spacer(Modifier.height(space.space2))
            Text(
                text = stringResource(R.string.dictation_fallback_warning),
                style = typeRoles.bodySmall,
                color = atlas.warn,
                modifier = Modifier.testTag("dictation_fallback_warning"),
            )
        }
        if (asrStatus.activeBackend == SpeechInputMode.TSTT_STT &&
            !languageTag.startsWith("en")
        ) {
            Spacer(Modifier.height(space.space2))
            Text(
                text = stringResource(R.string.dictation_tstt_english_warning),
                style = typeRoles.bodySmall,
                color = atlas.warn,
                modifier = Modifier.testTag("dictation_tstt_english_warning"),
            )
        }
        Spacer(Modifier.height(space.space3))
        HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        Spacer(Modifier.height(space.space3))

        SectionHeader(
            title = stringResource(R.string.dictation_live_section_title),
            hint = stringResource(R.string.dictation_live_section_hint),
            testTag = "dictation_section_live",
        )
        AsrModelCard(
            title = stringResource(R.string.dictation_live_asr_title),
            description = stringResource(R.string.dictation_live_asr_desc),
            isReady = asrStatus.nemotronLiveAsrReady,
            isActive = false,
            isAddon = true,
            testTag = "dictation_model_nemotron_live",
            isDownloading = asrStatus.nemotronLiveAsrDownloading,
            onDownload = {
                handleStart(
                    onDownloadNemotronLiveAsr(false),
                ) { onDownloadNemotronLiveAsr(true) }
            },
            onCancel = onCancelNemotronLiveAsr,
            onSelect = {},
            onRemove = if (asrStatus.nemotronLiveAsrReady) {
                ({ showRemoveLiveAsrConfirm = true })
            } else {
                null
            },
        )
        Spacer(Modifier.height(space.space2))
        AsrModelCard(
            title = stringResource(R.string.dictation_live_diar_title),
            description = stringResource(R.string.dictation_live_diar_desc),
            isReady = asrStatus.nemotronLiveDiarReady,
            isActive = false,
            isAddon = true,
            testTag = "dictation_model_nemotron_diar",
            isDownloading = asrStatus.nemotronLiveDiarDownloading,
            onDownload = {
                handleStart(
                    onDownloadNemotronLiveDiar(false),
                ) { onDownloadNemotronLiveDiar(true) }
            },
            onCancel = onCancelNemotronLiveDiar,
            onSelect = {},
            onRemove = if (asrStatus.nemotronLiveDiarReady) {
                ({ showRemoveLiveDiarConfirm = true })
            } else {
                null
            },
        )
        Spacer(Modifier.height(space.space3))
        HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        Spacer(Modifier.height(space.space3))

        SectionHeader(
            title = stringResource(R.string.dictation_saved_section_title),
            hint = stringResource(R.string.dictation_saved_section_hint),
            testTag = "dictation_section_saved",
        )
        RecommendedPackSection(
            asrStatus = asrStatus,
            languageTag = languageTag,
            onDownload = {
                if (recommended == RecommendedDictationPack.PARAKEET_V3) {
                    handleStart(onDownloadParakeetV3(false)) { onDownloadParakeetV3(true) }
                } else {
                    handleStart(
                        onDownloadTstt(TsttModelManifest.Variant.ACCURATE, false),
                    ) { onDownloadTstt(TsttModelManifest.Variant.ACCURATE, true) }
                }
            },
            onCancel = {
                if (recommended == RecommendedDictationPack.PARAKEET_V3) {
                    onCancelParakeetV3()
                } else {
                    onCancelDownload(ModelDownloadKind.TSTT)
                }
            },
            onSelect = {
                onSelectEngine(
                    if (recommended == RecommendedDictationPack.PARAKEET_V3) {
                        DictationAsrChoice.PARAKEET_V3
                    } else {
                        DictationAsrChoice.TSTT
                    },
                )
            },
        )
        Spacer(Modifier.height(space.space2))
        // Same Nemotron pack as Live, named as such: selecting it here is
        // the only place "Selected" can point at Nemotron.
        AsrModelCard(
            title = stringResource(R.string.dictation_saved_nemotron_title),
            description = stringResource(R.string.dictation_saved_nemotron_desc),
            isReady = asrStatus.nemotronLiveAsrReady,
            isActive = asrStatus.nemotronActive,
            testTag = "dictation_model_nemotron",
            isDownloading = asrStatus.nemotronLiveAsrDownloading,
            onDownload = {
                handleStart(
                    onDownloadNemotronLiveAsr(false),
                ) { onDownloadNemotronLiveAsr(true) }
            },
            onCancel = onCancelNemotronLiveAsr,
            onSelect = { onSelectEngine(DictationAsrChoice.NEMOTRON) },
        )
        Spacer(Modifier.height(space.space2))
        if (recommended != RecommendedDictationPack.PARAKEET_V3) {
            AsrModelCard(
                title = stringResource(R.string.dictation_asr_parakeet_v3_title),
                description = stringResource(R.string.dictation_asr_parakeet_v3_desc),
                isReady = asrStatus.parakeetV3Ready,
                isActive = asrStatus.parakeetV3Active,
                isDownloading = asrStatus.parakeetV3Downloading,
                onDownload = {
                    handleStart(
                        onDownloadParakeetV3(false),
                    ) { onDownloadParakeetV3(true) }
                },
                onCancel = onCancelParakeetV3,
                onSelect = { onSelectEngine(DictationAsrChoice.PARAKEET_V3) },
                onRemove = if (asrStatus.parakeetV3Ready) {
                    ({ showRemoveParakeetConfirm = true })
                } else {
                    null
                },
            )
            Spacer(Modifier.height(space.space2))
        }
        AsrModelCard(
            title = stringResource(R.string.dictation_asr_tstt_tiny_title),
            description = stringResource(R.string.dictation_asr_tstt_tiny_desc),
            isReady = asrStatus.tsttTinyReady,
            isActive = asrStatus.activeBackend == SpeechInputMode.TSTT_STT &&
                asrStatus.activeTsttVariant == TsttModelManifest.Variant.TINY,
            isDownloading = asrStatus.tsttDownloading &&
                asrStatus.downloadingTsttVariant == TsttModelManifest.Variant.TINY,
            onDownload = {
                handleStart(
                    onDownloadTstt(TsttModelManifest.Variant.TINY, false),
                ) { onDownloadTstt(TsttModelManifest.Variant.TINY, true) }
            },
            onCancel = { onCancelDownload(ModelDownloadKind.TSTT) },
            onSelect = { onSelectEngine(DictationAsrChoice.TSTT) },
        )
        Spacer(Modifier.height(space.space2))
        if (recommended != RecommendedDictationPack.TSTT_ACCURATE) {
            AsrModelCard(
                title = stringResource(R.string.dictation_asr_tstt_accurate_title),
                description = stringResource(R.string.dictation_asr_tstt_accurate_desc),
                isReady = asrStatus.tsttAccurateReady,
                isActive = asrStatus.activeBackend == SpeechInputMode.TSTT_STT &&
                    asrStatus.activeTsttVariant == TsttModelManifest.Variant.ACCURATE,
                isDownloading = asrStatus.tsttDownloading &&
                    asrStatus.downloadingTsttVariant == TsttModelManifest.Variant.ACCURATE,
                onDownload = {
                    handleStart(
                        onDownloadTstt(TsttModelManifest.Variant.ACCURATE, false),
                    ) { onDownloadTstt(TsttModelManifest.Variant.ACCURATE, true) }
                },
                onCancel = { onCancelDownload(ModelDownloadKind.TSTT) },
                onSelect = { onSelectEngine(DictationAsrChoice.TSTT) },
            )
            Spacer(Modifier.height(space.space2))
        }
        AsrModelCard(
            title = stringResource(R.string.dictation_asr_whistle_title),
            description = stringResource(R.string.dictation_asr_whistle_desc),
            isReady = asrStatus.whistleReady,
            isActive = asrStatus.activeBackend == SpeechInputMode.CACTUS_WHISTLE_STT,
            isDownloading = asrStatus.whistleDownloading,
            onDownload = {
                handleStart(
                    onDownloadWhistle(false),
                ) { onDownloadWhistle(true) }
            },
            onCancel = { onCancelDownload(ModelDownloadKind.CACTUS_WHISTLE) },
            onSelect = { onSelectEngine(DictationAsrChoice.WHISTLE) },
        )
        Spacer(Modifier.height(space.space3))
        HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        Spacer(Modifier.height(space.space3))

        SectionHeader(
            title = stringResource(R.string.dictation_speakers_section_title),
            hint = stringResource(R.string.dictation_speakers_section_hint),
            testTag = "dictation_section_speakers",
        )
        AsrModelCard(
            title = stringResource(R.string.dictation_diarization_title),
            description = stringResource(R.string.dictation_diarization_desc),
            isReady = asrStatus.diarizationReady,
            isActive = false,
            isAddon = true,
            testTag = "dictation_model_diarization",
            isDownloading = asrStatus.diarizationDownloading,
            onDownload = {
                handleStart(
                    onDownloadDiarization(false),
                ) { onDownloadDiarization(true) }
            },
            onCancel = onCancelDiarization,
            onSelect = {},
            onRemove = if (asrStatus.diarizationReady) {
                ({ showRemoveDiarizationConfirm = true })
            } else {
                null
            },
        )
        Spacer(Modifier.height(space.space3))
        Text(
            text = stringResource(R.string.dictation_asr_attribution),
            style = typeRoles.bodySmall,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space5))
    }


    if (showRemoveParakeetConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveParakeetConfirm = false },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_asr_remove_confirm_title)) },
            text = { Text(stringResource(R.string.dictation_asr_remove_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveParakeetConfirm = false
                        onRemoveParakeetV3()
                    },
                ) {
                    Text(stringResource(R.string.dictation_asr_remove), color = atlas.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveParakeetConfirm = false }) {
                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                }
            },
        )
    }

    if (showRemoveDiarizationConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveDiarizationConfirm = false },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_diarization_remove_confirm_title)) },
            text = { Text(stringResource(R.string.dictation_diarization_remove_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveDiarizationConfirm = false
                        onRemoveDiarization()
                    },
                ) {
                    Text(stringResource(R.string.dictation_asr_remove), color = atlas.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveDiarizationConfirm = false }) {
                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                }
            },
        )
    }

    if (showRemoveLiveAsrConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveLiveAsrConfirm = false },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_live_asr_remove_confirm_title)) },
            text = { Text(stringResource(R.string.dictation_live_asr_remove_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveLiveAsrConfirm = false
                        onRemoveNemotronLiveAsr()
                    },
                ) {
                    Text(stringResource(R.string.dictation_asr_remove), color = atlas.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveLiveAsrConfirm = false }) {
                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                }
            },
        )
    }

    if (showRemoveLiveDiarConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveLiveDiarConfirm = false },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_live_diar_remove_confirm_title)) },
            text = { Text(stringResource(R.string.dictation_live_diar_remove_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveLiveDiarConfirm = false
                        onRemoveNemotronLiveDiar()
                    },
                ) {
                    Text(stringResource(R.string.dictation_asr_remove), color = atlas.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveLiveDiarConfirm = false }) {
                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                }
            },
        )
    }

    if (pendingMeteredAction != null) {
        AlertDialog(
            onDismissRequest = { pendingMeteredAction = null },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_asr_metered_title)) },
            text = { Text(stringResource(R.string.dictation_asr_metered_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val action = pendingMeteredAction
                        pendingMeteredAction = null
                        if (action != null) {
                            handleStart(action(), action)
                        }
                    },
                ) {
                    Text(stringResource(R.string.dictation_asr_metered_confirm), color = atlas.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingMeteredAction = null }) {
                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                }
            },
        )
    }
}

@Composable
private fun SectionHeader(title: String, hint: String, testTag: String) {
    val atlas = MaterialTheme.atlasColors
    val typeRoles = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Column(modifier = Modifier.fillMaxWidth().testTag(testTag)) {
        Text(text = title, style = typeRoles.label, color = atlas.ink)
        Spacer(Modifier.height(space.space1))
        Text(text = hint, style = typeRoles.bodySmall, color = atlas.inkMuted)
    }
    Spacer(Modifier.height(space.space2))
}

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
private fun AsrModelCard(
    title: String,
    description: String,
    isReady: Boolean,
    isActive: Boolean,
    isDownloading: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onSelect: () -> Unit,
    onRemove: (() -> Unit)? = null,
    isAddon: Boolean = false,
    testTag: String? = null,
) {
    val atlas = MaterialTheme.atlasColors
    val typeRoles = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .padding(vertical = space.space2),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = typeRoles.body,
                color = atlas.ink,
                modifier = Modifier.weight(1f),
            )
            if (isActive || (isAddon && isReady)) {
                Text(
                    text = stringResource(
                        if (isActive) {
                            R.string.dictation_asr_selected_badge
                        } else {
                            R.string.dictation_asr_ready_badge
                        },
                    ),
                    style = typeRoles.label,
                    color = atlas.ok,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = description,
            style = typeRoles.bodySmall,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space2))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(space.space2),
        ) {
            if (isDownloading) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, atlas.danger),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(stringResource(R.string.dictation_asr_cancel_download), style = typeRoles.bodySmall)
                }
            } else if (!isReady) {
                OutlinedButton(
                    onClick = onDownload,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, atlas.borderStrong),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(stringResource(R.string.dictation_asr_download), style = typeRoles.bodySmall)
                }
            }
            if (isReady && !isActive && !isAddon) {
                OutlinedButton(
                    onClick = onSelect,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .then(
                            if (testTag != null) Modifier.testTag("${testTag}_use") else Modifier,
                        ),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, atlas.borderStrong),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(stringResource(R.string.dictation_asr_use_engine), style = typeRoles.bodySmall)
                }
            }
            if (isReady && !isDownloading && onRemove != null) {
                OutlinedButton(
                    onClick = onRemove,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, atlas.border),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(
                        stringResource(R.string.dictation_asr_remove),
                        style = typeRoles.bodySmall,
                        color = atlas.danger,
                    )
                }
            }
        }
    }
}

