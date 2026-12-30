package com.notcherry.lfm3pocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Localized timeline title for the tools whose English wire title would leak
 * into a non-English UI (design-standards: app language everywhere). Other
 * tools keep their stored title until their own batch localizes them.
 */
@Composable
internal fun localizedToolTitle(
    wireName: String?,
    title: String,
): String =
    when {
        wireName == "fs_search" || title == "Search workspace" ->
            stringResource(R.string.tool_title_search_workspace)
        wireName == "set_timer" || title == "Timer request" || title == "Set timer" ->
            stringResource(R.string.tool_title_timer)
        wireName == "set_alarm" || title == "Alarm request" || title == "Set alarm" ->
            stringResource(R.string.tool_title_alarm)
        else -> title
    }

private val TIMER_SUMMARY_REGEX = Regex("^(\\d+)s(?: · (.*))?$")

/** Human timer duration for a stored "300s" / "300s · label" compact summary. */
@Composable
private fun localizedTimerSummary(summary: String): String {
    val match = TIMER_SUMMARY_REGEX.matchEntire(summary)
    if (match == null) return summary
    val parts = ToolCoordinator.durationParts(match.groupValues[1].take(9).toInt())
    val plurals =
        intArrayOf(
            R.plurals.tool_duration_hours,
            R.plurals.tool_duration_minutes,
            R.plurals.tool_duration_seconds,
        )
    val words =
        parts.indices
            .filter { parts[it] > 0 }
            .map { pluralStringResource(plurals[it], parts[it], parts[it]) }
    val duration =
        if (words.isEmpty()) {
            pluralStringResource(R.plurals.tool_duration_seconds, 0, 0)
        } else {
            words.joinToString(" ")
        }
    val label = match.groupValues[2]
    return if (label.isEmpty()) duration else "$duration · $label"
}

/**
 * Antigravity-style collapsible tool call timeline shown above assistant replies in live chat
 * and in saved History. Each step starts collapsed as a crisp one-line summary and smoothly
 * expands on tap to reveal tool wire name, status, arguments, and output.
 */
@Composable
fun ToolCallTimeline(
    toolCalls: List<ChatSnapshot.ToolCall>,
    packageName: String,
    modifier: Modifier = Modifier,
    resultTag: String? = null,
) {
    if (toolCalls.isEmpty()) return
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Column(
        modifier
            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
            .testTag("$packageName:id/tool_call_timeline"),
    ) {
        if (toolCalls.size > 1) {
            Text(
                text = pluralStringResource(R.plurals.tool_calls_count_header, toolCalls.size, toolCalls.size),
                style = type.label,
                color = atlas.inkMuted,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = space.space3, vertical = space.space2),
            )
            HorizontalDivider(color = atlas.border.copy(alpha = 0.7f), thickness = 1.dp)
        }
        toolCalls.forEachIndexed { index, call ->
            ToolCallStepRow(
                call = call,
                packageName = packageName,
                resultTag = resultTag,
            )
            if (index < toolCalls.lastIndex) {
                HorizontalDivider(
                    color = atlas.border.copy(alpha = 0.55f),
                    thickness = 1.dp,
                    modifier = Modifier.padding(horizontal = space.space3),
                )
            }
        }
    }
}

@Composable
private fun ToolCallStepRow(
    call: ChatSnapshot.ToolCall,
    packageName: String,
    resultTag: String?,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    var expanded by remember(call.id, call.toolName) { mutableStateOf(false) }
    val rawResult =
        remember(call.resultText) {
            ToolCoordinator.stripUntrustedPrefix(call.resultText)
        }
    // Stored rows carry English wire labels; render known ones localized.
    val cleanResult =
        when {
            rawResult == "Awaiting user approval" -> stringResource(R.string.tool_call_pending)
            call.status == "DECLINED" -> stringResource(R.string.tool_result_not_executed)
            else -> rawResult
        }
    val displaySummary =
        if (call.toolName == "set_timer") {
            localizedTimerSummary(call.summary)
        } else {
            call.summary
        }
    val displayTitle =
        localizedToolTitle(
            call.toolName,
            call.title.ifBlank { ToolCoordinator.titleForWireName(call.toolName) },
        )
    val statusColor =
        when {
            call.running -> atlas.accent
            call.pending -> atlas.warn
            call.succeeded -> atlas.ok
            else -> atlas.danger
        }
    val durationLabel =
        remember(call.durationMs, call.running) {
            when {
                call.running || call.durationMs <= 0L -> ""
                call.durationMs < 1000L -> "${call.durationMs}ms"
                else -> String.format(java.util.Locale.getDefault(), "%.1fs", call.durationMs / 1000.0)
            }
        }
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("$packageName:id/tool_call_row"),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { expanded = !expanded }
                .heightIn(min = 48.dp)
                .padding(horizontal = space.space3, vertical = space.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (call.running) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    color = atlas.accent,
                    trackColor = atlas.border,
                    strokeWidth = 1.7.dp,
                )
            } else {
                Text(
                    text =
                        when {
                            call.pending -> "⋯"
                            call.succeeded -> "✓"
                            else -> "✕"
                        },
                    style = type.mono,
                    color = statusColor,
                )
            }
            Spacer(Modifier.width(space.space2))
            Text(
                text = displayTitle,
                style = type.bodySmall,
                color = atlas.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val inlineDetail =
                when {
                    call.pending && displaySummary.isNotBlank() ->
                        displaySummary + " · " + stringResource(R.string.tool_call_pending)
                    displaySummary.isNotBlank() -> displaySummary
                    call.running -> stringResource(R.string.tool_call_running)
                    call.pending -> stringResource(R.string.tool_call_pending)
                    else -> ""
                }
            if (inlineDetail.isNotBlank()) {
                Text(
                    text = " · $inlineDetail",
                    style = type.mono,
                    color = atlas.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f)
                            .then(if (resultTag != null) Modifier.testTag("$packageName:id/$resultTag") else Modifier)
                            .semantics {
                                if (cleanResult.isNotBlank()) contentDescription = cleanResult
                            },
                )
            } else {
                Spacer(
                    Modifier
                        .weight(1f)
                        .then(if (resultTag != null) Modifier.testTag("$packageName:id/$resultTag") else Modifier)
                        .semantics {
                            if (cleanResult.isNotBlank()) contentDescription = cleanResult
                        },
                )
            }
            if (durationLabel.isNotBlank()) {
                Spacer(Modifier.width(space.space2))
                Text(
                    text = durationLabel,
                    style = type.mono,
                    color = atlas.inkMuted,
                )
            }
            Spacer(Modifier.width(space.space2))
            Text(
                text = if (expanded) "▾" else "▸",
                style = type.bodySmall,
                color = atlas.accent,
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = space.space3, end = space.space3, bottom = space.space2),
                verticalArrangement = Arrangement.spacedBy(space.space2),
            ) {
                HorizontalDivider(color = atlas.border, thickness = 1.dp)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = call.toolName.ifBlank { displayTitle },
                        style = type.mono,
                        color = atlas.inkSoft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (call.status.isNotBlank()) {
                        Spacer(Modifier.width(space.space2))
                        Text(
                            text = call.status,
                            style = type.mono,
                            color = statusColor,
                        )
                    }
                }
                if (call.argumentsJson.isNotBlank() && call.argumentsJson != "{}") {
                    ToolCodeSection(
                        label = stringResource(R.string.tool_call_arguments),
                        rawText = call.argumentsJson,
                        forceJson = true,
                        textColor = atlas.inkSoft,
                    )
                }
                if (cleanResult.isNotBlank()) {
                    ToolCodeSection(
                        label = stringResource(R.string.tool_call_output),
                        rawText = cleanResult,
                        forceJson = false,
                        textColor = atlas.ink,
                    )
                } else if (call.running) {
                    Text(
                        text = stringResource(R.string.tool_call_running),
                        style = type.bodySmall,
                        color = atlas.inkMuted,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolCodeSection(
    label: String,
    rawText: String,
    forceJson: Boolean,
    textColor: androidx.compose.ui.graphics.Color,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val isJson = remember(rawText, forceJson) { forceJson || CodeSyntaxHighlighter.isLikelyJson(rawText) }
    val displayText = remember(rawText, isJson) {
        if (isJson) CodeSyntaxHighlighter.prettyPrintJson(rawText) else rawText
    }
    val highlighted =
        remember(displayText, isJson, atlas) {
            if (isJson) highlightCodeToAnnotatedString(displayText, "JSON", atlas) else null
        }
    val hScroll = rememberScrollState()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DisableSelection {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    label,
                    style = type.label,
                    color = atlas.inkMuted,
                    modifier = Modifier.padding(end = 8.dp, top = 8.dp, bottom = 4.dp),
                )
                CopyActionText(textToCopy = if (forceJson) displayText else rawText, clipLabel = label)
            }
        }
        SelectionContainer {
            androidx.compose.foundation.layout.Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(atlas.surface, MaterialTheme.shapes.small)
                        .border(1.dp, atlas.border, MaterialTheme.shapes.small)
                        .then(if (isJson) Modifier.horizontalScroll(hScroll) else Modifier)
                        .padding(horizontal = space.space2, vertical = space.space2),
            ) {
                if (highlighted != null) {
                    Text(text = highlighted, style = type.mono, color = textColor, softWrap = false)
                } else {
                    Text(text = displayText, style = type.mono, color = textColor)
                }
            }
        }
    }
}

private fun reasoningPreview(reasoning: String): String {
    val firstLine =
        reasoning
            .lineSequence()
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
            .trim()
    if (firstLine.isEmpty()) return ""
    return MarkdownParser
        .plainText(MarkdownParser.parse(firstLine))
        .replace('\n', ' ')
        .trim()
        .take(120)
}

@Composable
private fun ReasoningRailBody(
    reasoning: String,
    streaming: Boolean,
) {
    val atlas = MaterialTheme.atlasColors
    val space = MaterialTheme.atlasSpacing
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = space.space4, end = space.space4, bottom = space.space3),
    ) {
        HorizontalDivider(
            color = atlas.border,
            thickness = 1.dp,
            modifier = Modifier.padding(bottom = space.space2),
        )
        SelectionContainer {
            MarkdownBody(
                markdown = reasoning,
                compact = true,
                streaming = streaming,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun ReasoningRail(
    reasoning: String,
    modifier: Modifier = Modifier,
    streaming: Boolean = false,
    key: Any? = null,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    var expanded by remember(key) { mutableStateOf(false) }
    val preview = remember(reasoning) { reasoningPreview(reasoning) }
    Column(
        modifier
            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.border, MaterialTheme.shapes.medium),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { expanded = !expanded }
                .heightIn(min = 48.dp)
                .padding(horizontal = space.space4, vertical = space.space3),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (expanded) "▾ " else "▸ ",
                    style = type.bodySmall,
                    color = atlas.accent,
                )
                Text(
                    text =
                        stringResource(
                            if (streaming) R.string.chat_reasoning_streaming else R.string.chat_reasoning,
                        ),
                    style = type.bodySmall,
                    color = if (streaming) atlas.accent else atlas.ink,
                )
            }
            if (!expanded && preview.isNotBlank()) {
                Spacer(Modifier.width(space.space3))
                Text(
                    text = preview,
                    style = type.bodySmall,
                    color = atlas.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            ReasoningRailBody(reasoning = reasoning, streaming = streaming)
        }
    }
}
