package com.notcherry.lfm3pocket.dictation

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Offline diagnostic details dialog explaining which ASR model ran, whether it fell back,
 * and why speaker diarization succeeded, skipped, or fell back to single-speaker mode.
 */
@Composable
internal fun DictationDiarizationDetailsDialog(
    asrStatus: DictationAsrStatus,
    summary: DictationSessionController.SessionDiarizationSummary?,
    onDismiss: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    val summaryText = buildDiarizationSummaryText(asrStatus, summary)
    val copiedMsg = stringResource(R.string.dictation_diag_copied)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = atlas.surfaceOverlay,
        titleContentColor = atlas.ink,
        textContentColor = atlas.inkSoft,
        title = { Text(stringResource(R.string.dictation_diag_dialog_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = summaryText,
                    style = type.mono,
                    color = atlas.inkSoft,
                )
                Spacer(Modifier.height(space.space2))
                Text(
                    text = stringResource(R.string.dictation_diag_dialog_hint),
                    style = type.bodySmall,
                    color = atlas.inkMuted,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    clipboard.setText(AnnotatedString(summaryText))
                    Toast.makeText(context, copiedMsg, Toast.LENGTH_SHORT).show()
                    onDismiss()
                },
            ) {
                Text(stringResource(R.string.dictation_diag_copy), color = atlas.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
            }
        },
    )
}

private fun buildDiarizationSummaryText(
    asrStatus: DictationAsrStatus,
    summary: DictationSessionController.SessionDiarizationSummary?,
): String {
    val offRes = asrStatus.offlineResolution
    val diarSummary = if (summary != null) "${summary.code} (${summary.detail})" else "NONE"
    return buildString {
        appendLine("requested=${offRes?.requestedPackId ?: asrStatus.selectedChoice.wireName}")
        appendLine("resolved=${offRes?.resolvedPackId ?: "none"}")
        appendLine("fallback=${offRes?.isFallback ?: false} (${offRes?.reasonCode ?: "n/a"})")
        append("diarization=$diarSummary")
    }
}
