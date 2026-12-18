package com.notcherry.lfm3pocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Chat composer as one pill (docs/design-standards.md, batch 2): the field,
 * the conversation overflow (Compact / Clear / Trace) and Send live in a
 * single rounded surface. Send is the one gold action and stays quiet until
 * there is something to send — text, or a pending attachment the session
 * already accepts on its own. Attach and voice stay in the media dock below
 * until their own batch; nothing here duplicates them.
 */
internal data class ChatComposerState(
    val input: String,
    val hostCanSend: Boolean,
    val hasPendingAttachment: Boolean = false,
    val modelLoading: Boolean = false,
    val showStop: Boolean = false,
    val showCompact: Boolean = false,
    val showClear: Boolean = false,
    val clearEnabled: Boolean = true,
    val traceAvailable: Boolean = false,
    val traceExpanded: Boolean = false,
)

internal data class ChatComposerActions(
    val onInputChange: (String) -> Unit,
    val onSend: () -> Unit,
    val onStop: () -> Unit = {},
    val onCompact: () -> Unit = {},
    val onClear: () -> Unit = {},
    val onToggleTrace: () -> Unit = {},
)

/** Send earns the gold only when the host is ready and there is a payload. */
internal fun chatComposerSendEnabled(state: ChatComposerState): Boolean =
    state.hostCanSend && (state.input.isNotBlank() || state.hasPendingAttachment)

@Composable
internal fun ChatComposer(
    state: ChatComposerState,
    actions: ChatComposerActions,
    tag: (String) -> String,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val space = MaterialTheme.atlasSpacing
    val pill = RoundedCornerShape(28.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(atlas.surfaceRaised, pill)
            .border(width = 1.dp, color = atlas.border, shape = pill)
            .padding(horizontal = space.space2, vertical = 6.dp)
            .testTag(tag("chat_composer")),
        verticalAlignment = Alignment.Bottom,
    ) {
        if (state.showCompact || state.showClear || state.traceAvailable) {
            ConversationOverflow(state, actions, tag)
        }
        ComposerField(state, actions, tag, Modifier.weight(1f))
        if (state.showStop) {
            Button(
                onClick = actions.onStop,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(tag("chat_stop")),
                shape = RoundedCornerShape(24.dp),
                contentPadding = PaddingValues(horizontal = space.space3),
                colors = ButtonDefaults.buttonColors(
                    containerColor = atlas.surfaceOverlay,
                    contentColor = atlas.danger,
                ),
            ) {
                Text(
                    stringResource(R.string.stop),
                    style = MaterialTheme.atlasTypography.bodySmall,
                )
            }
        }
        SendButton(state, actions, tag)
    }
}

@Composable
private fun ComposerField(
    state: ChatComposerState,
    actions: ChatComposerActions,
    tag: (String) -> String,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val selection = TextSelectionColors(
        handleColor = atlas.accent,
        backgroundColor = atlas.accent.copy(alpha = 0.35f),
    )
    CompositionLocalProvider(LocalTextSelectionColors provides selection) {
        BasicTextField(
            value = state.input,
            onValueChange = actions.onInputChange,
            textStyle = type.body.copy(color = atlas.ink),
            cursorBrush = SolidColor(atlas.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            minLines = 1,
            maxLines = 5,
            modifier = modifier
                .heightIn(min = 48.dp)
                .padding(horizontal = 8.dp, vertical = 12.dp)
                .testTag(tag("chat_input")),
            decorationBox = { inner ->
                Box {
                    if (state.input.isEmpty()) {
                        Text(
                            stringResource(R.string.chat_write_message),
                            style = type.body,
                            color = atlas.inkDisabled,
                        )
                    }
                    inner()
                }
            },
        )
    }
}

@Composable
private fun SendButton(
    state: ChatComposerState,
    actions: ChatComposerActions,
    tag: (String) -> String,
) {
    val atlas = MaterialTheme.atlasColors
    val enabled = chatComposerSendEnabled(state)
    val label = stringResource(
        if (state.modelLoading && !state.hostCanSend) R.string.loading_short else R.string.send,
    )
    Button(
        onClick = actions.onSend,
        enabled = enabled,
        shape = CircleShape,
        contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = atlas.accent,
            contentColor = atlas.candleInk,
            disabledContainerColor = atlas.surfaceOverlay,
            disabledContentColor = atlas.inkDisabled,
        ),
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = label }
            .testTag(tag("chat_send")),
    ) {
        if (state.modelLoading && !state.hostCanSend) {
            CircularProgressIndicator(
                Modifier.size(18.dp),
                color = atlas.accent,
                trackColor = atlas.border,
                strokeWidth = 1.8.dp,
            )
        } else {
            SendArrow(if (enabled) atlas.candleInk else atlas.inkDisabled)
        }
    }
}

/** Thin line arrow, matching the attach/mic stroke; no glyph, no emoji. */
@Composable
private fun SendArrow(color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val stroke = 1.8.dp.toPx()
        drawLine(color, Offset(size.width / 2, size.height * 0.82f),
            Offset(size.width / 2, size.height * 0.18f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.22f, size.height * 0.46f),
            Offset(size.width / 2, size.height * 0.18f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.78f, size.height * 0.46f),
            Offset(size.width / 2, size.height * 0.18f), stroke, StrokeCap.Round)
    }
}

@Composable
private fun ConversationOverflow(
    state: ChatComposerState,
    actions: ChatComposerActions,
    tag: (String) -> String,
) {
    val atlas = MaterialTheme.atlasColors
    var expanded by remember { mutableStateOf(false) }
    val label = stringResource(R.string.chat_conversation_options)
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = label }
                .testTag(tag("chat_conversation_options")),
        ) {
            OverflowDots(atlas.inkMuted)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = atlas.surfaceOverlay,
            // The popup is its own semantics tree: without this the menu
            // items lose their resource ids (UiAutomator/TalkBack tags).
            modifier = Modifier.semantics { testTagsAsResourceId = true },
        ) {
            val itemColors = MenuDefaults.itemColors(
                textColor = atlas.ink,
                disabledTextColor = atlas.inkDisabled,
            )
            if (state.showCompact) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.compact_short)) },
                    onClick = { expanded = false; actions.onCompact() },
                    colors = itemColors,
                    modifier = Modifier.testTag(tag("chat_compact")),
                )
            }
            if (state.traceAvailable) {
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(R.string.chat_status_trace) +
                                if (state.traceExpanded) " ▴" else " ▾",
                        )
                    },
                    onClick = { expanded = false; actions.onToggleTrace() },
                    colors = itemColors,
                    modifier = Modifier.testTag(tag("chat_live_trace_toggle")),
                )
            }
            if (state.showClear) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.clear_conversation)) },
                    onClick = { expanded = false; actions.onClear() },
                    enabled = state.clearEnabled,
                    colors = itemColors,
                    modifier = Modifier.testTag(tag("chat_clear")),
                )
            }
        }
    }
}

@Composable
private fun OverflowDots(color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val r = 1.6.dp.toPx()
        for (fraction in listOf(0.22f, 0.5f, 0.78f)) {
            drawCircle(color, r, Offset(size.width / 2, size.height * fraction))
        }
    }
}
