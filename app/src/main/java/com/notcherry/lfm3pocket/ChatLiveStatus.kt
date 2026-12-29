package com.notcherry.lfm3pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Display mapping for chat status (design-standards: app language everywhere).
 * Producers in ChatSession keep one stable English wire status; only the
 * rendered line is localized here, so tests and diagnostics stay stable.
 * Unknown statuses pass through unchanged: they are already localized copy
 * from settings surfaces, or carry a detail this mapping must not hide.
 */
@Suppress("LongMethod", "CyclomaticComplexMethod") // one flat display mapping table
@Composable
internal fun localizedChatStatus(status: String): String {
    val webFailed = status.substringAfter(" · web search failed: ", "")
        .substringBefore(" · history save failed")
    val base = when {
        status.startsWith("Searching web") -> stringResource(R.string.chat_status_searching_web)
        status.startsWith("Generating locally · using web results") ->
            stringResource(R.string.chat_status_generating_web_results)
        status.startsWith("Generating locally · web search unavailable") ->
            stringResource(R.string.chat_status_generating_web_unavailable)
        status.startsWith("Generating locally · web search ready") ->
            stringResource(R.string.chat_status_generating_web_ready)
        status.startsWith("Generating locally · streaming") ||
            status.startsWith("Generating · streaming") ->
            stringResource(R.string.chat_status_generating_streaming)
        status.startsWith("Generating · ") -> stringResource(
            R.string.chat_status_generating_rate, status.removePrefix("Generating · "))
        status.startsWith("Generating locally") ->
            stringResource(R.string.chat_status_generating_offline)
        status.startsWith("Prefilling prompt · ") -> stringResource(
            R.string.chat_status_prefilling, status.removePrefix("Prefilling prompt · "))
        status.startsWith("Prompt near context limit · ") -> stringResource(
            R.string.chat_status_prompt_near_limit,
            status.removePrefix("Prompt near context limit · "))
        status.startsWith("Stopping local generation · web search") ->
            stringResource(R.string.chat_status_stopping_web)
        status.startsWith("Stopping local generation") ->
            stringResource(R.string.chat_status_stopping_offline)
        status.startsWith("Transcribing speech") ->
            stringResource(R.string.chat_status_transcribing)
        status.startsWith("Speech transcript ready") ->
            stringResource(R.string.chat_status_speech_ready)
        status.startsWith("Speech transcript unavailable") ->
            stringResource(R.string.chat_status_speech_unavailable)
        status.startsWith("Stopping conversation compaction") ->
            stringResource(R.string.chat_status_stopping_compaction)
        status.startsWith("Compacting conversation") ->
            stringResource(R.string.chat_status_compacting)
        status.startsWith("Compaction stopped") ->
            stringResource(R.string.chat_status_compaction_stopped)
        status.startsWith("Conversation compacted") ->
            stringResource(R.string.chat_status_compacted)
        status.startsWith("Not enough conversation to compact") ->
            stringResource(R.string.chat_status_not_enough_to_compact)
        status.startsWith("Could not compact conversation: ") -> stringResource(
            R.string.chat_status_could_not_compact,
            status.removePrefix("Could not compact conversation: "))
        status.startsWith("Could not save this message: ") -> stringResource(
            R.string.chat_status_could_not_save,
            status.removePrefix("Could not save this message: "))
        status.startsWith("Conversation cleared") ->
            stringResource(R.string.chat_status_conversation_cleared)
        status.startsWith("Conversation restored · summary") ->
            stringResource(R.string.chat_status_conversation_restored_summary)
        status.startsWith("Conversation restored") ->
            stringResource(R.string.chat_status_conversation_restored)
        status.startsWith("Last reply was interrupted") ->
            stringResource(R.string.chat_status_interrupted_retry)
        status.startsWith("Response complete") -> stringResource(
            if (status.contains("web search +")) R.string.chat_status_response_complete_web
            else R.string.chat_status_response_complete_local)
        status.startsWith("Response stopped") -> stringResource(
            if (status.contains("web search +")) R.string.chat_status_response_stopped_web
            else R.string.chat_status_response_stopped_local)
        status.startsWith("Response failed") -> stringResource(
            R.string.chat_status_response_failed,
            status.removePrefix("Response failed · "))
        status.startsWith("Running multimodal projector") ->
            stringResource(R.string.chat_status_running_projector)
        status.startsWith("Running ") -> stringResource(
            R.string.chat_status_running_tool,
            localizedToolTitle(null, status.removePrefix("Running ").removeSuffix("…")))
        status.startsWith("Extracting ") -> stringResource(
            R.string.chat_status_extracting, status.removePrefix("Extracting "))
        else -> status
    }
    if (!status.startsWith("Response complete")) return base
    var out = base
    if (webFailed.isNotEmpty()) {
        out += " · " + stringResource(R.string.chat_status_web_search_failed, webFailed)
    }
    if (status.contains(" · history save failed")) {
        out += " · " + stringResource(R.string.chat_status_history_save_failed)
    }
    return out
}

/**
 * One quiet status line above the composer pill (design-standards:
 * status once, one line). There is no permanent "Mode · Local /
 * offline" strip (#567): local is the default state of the app, and
 * web search — the one mode that changes where data goes — already
 * shows in the chat header. The Trace toggle lives in the composer
 * overflow; this only renders the panel when [traceExpanded] is on.
 */
@Composable
internal fun ChatLiveStatus(
    status: String,
    packageName: String,
    traceLines: List<String> = emptyList(),
    traceExpanded: Boolean = false,
) {
    fun tag(name: String) = "$packageName:id/$name"

    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography

    if (status.isNotBlank()) {
        val announcedStatus = localizedChatStatus(status)
        val localizedActivePrefixes = listOf(
            stringResource(R.string.loading_model),
            stringResource(R.string.loading_short),
            stringResource(R.string.status_unloading_model),
            stringResource(R.string.model_unloading_status),
        ).map { it.trimEnd('…', '.', ' ') }.filter { it.isNotEmpty() }
        val active = isActiveChatStatus(status, localizedActivePrefixes)
        Row(Modifier.fillMaxWidth().padding(top = 3.dp)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    stateDescription = announcedStatus
                }.testTag(tag("chat_live_announcer")),
            verticalAlignment = Alignment.CenterVertically) {
            if (active) CircularProgressIndicator(
                Modifier.size(16.dp).testTag(tag("chat_live_progress")),
                color = atlas.accent,
                trackColor = atlas.border,
                strokeWidth = 1.8.dp,
            )
            Text(
                announcedStatus,
                style = MaterialTheme.typography.bodyMedium,
                color = atlas.ink,
                modifier = Modifier
                    .padding(start = if (active) 8.dp else 0.dp)
                    .weight(1f, fill = false)
                    .testTag(tag("chat_live_status")),
            )
        }
    }
    if (traceExpanded && traceLines.isNotEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .heightIn(max = 160.dp)
                .background(atlas.surface, MaterialTheme.shapes.small)
                .border(1.dp, atlas.border, MaterialTheme.shapes.small)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag(tag("chat_live_trace_panel")),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            traceLines.forEach { line ->
                Text(
                    text = line,
                    style = type.mono,
                    color = atlas.inkMuted,
                )
            }
        }
    }
}

private val ACTIVE_STATUS_PREFIXES = listOf(
    "Searching", "Generating", "Stopping", "Extracting", "Running ", "Prefilling",
    "Transcribing", "Compacting", "Loading", "Ładowanie", "Unloading", "Rozładowywanie",
)

internal fun isActiveChatStatus(
    status: String,
    localizedPrefixes: List<String> = emptyList(),
): Boolean = ACTIVE_STATUS_PREFIXES.any { status.startsWith(it) } ||
    localizedPrefixes.any { status.startsWith(it) }
