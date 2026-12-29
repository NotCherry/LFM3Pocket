package com.notcherry.lfm3pocket

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HistoryScreen(
    packageName: String,
    conversations: List<HistoryPreview>,
    selected: HistoryTranscript?,
    loading: Boolean,
    error: String?,
    searchQuery: String,
    searchResults: List<HistorySearchHit>,
    searchLoading: Boolean,
    scrollToMessageId: String?,
    onSearchQueryChange: (String) -> Unit,
    onOpen: (String) -> Unit,
    onOpenSearchHit: (HistorySearchHit) -> Unit,
    onContinueChat: (HistoryConversation) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onDeleteAll: () -> Unit,
    onBack: () -> Unit,
    onNewChat: () -> Unit,
    onScrollToMessageConsumed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tag = { name: String -> "$packageName:id/$name" }
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    var confirmDeleteAll by remember { mutableStateOf(false) }
    // Swipe deletes with undo: the row hides at once, the durable
    // delete commits only when the undo window closes. A second swipe
    // commits the first immediately, so at most one row is in limbo.
    var pendingDelete by remember { mutableStateOf<HistoryPreview?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val deletedMessage = pendingDelete?.let {
        stringResource(R.string.history_deleted, it.title)
    }
    val undoLabel = stringResource(R.string.history_undo)
    LaunchedEffect(pendingDelete?.id) {
        val pending = pendingDelete ?: return@LaunchedEffect
        val result = withTimeoutOrNull(UNDO_WINDOW_MS) {
            snackbarHostState.showSnackbar(
                message = deletedMessage.orEmpty(),
                actionLabel = undoLabel,
                duration = SnackbarDuration.Indefinite,
            )
        }
        if (pendingDelete?.id == pending.id) {
            pendingDelete = null
            if (result != SnackbarResult.ActionPerformed) {
                onDeleteConversation(pending.id)
            }
        }
    }
    val requestDelete: (HistoryPreview) -> Unit = { row ->
        pendingDelete?.let { previous ->
            if (previous.id != row.id) onDeleteConversation(previous.id)
        }
        pendingDelete = row
    }
    BackHandler(enabled = selected != null) { onBack() }
    DisposableEffect(Unit) {
        onDispose { pendingDelete?.let { onDeleteConversation(it.id) } }
    }
    val visibleConversations = conversations.filter { it.id != pendingDelete?.id }
    val groupedConversations = remember(visibleConversations) {
        val now = System.currentTimeMillis()
        visibleConversations.groupBy { historyGroup(it.updatedAt, now) }
    }
    Box(modifier.fillMaxSize()) {
    Column(
        Modifier
            .fillMaxSize()
            .background(atlas.surface)
            .statusBarsPadding()
            .padding(horizontal = space.screen, vertical = space.space2)
            .semantics { testTagsAsResourceId = true },
    ) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.Center,
        ) {
            TextButton(
                onClick = onBack,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag(tag("history_back")),
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = space.space1),
                // Quiet ink: New chat is the one gold action on this screen.
                colors = ButtonDefaults.textButtonColors(
                    contentColor = atlas.inkSoft,
                    disabledContentColor = atlas.inkDisabled,
                ),
            ) {
                Text(
                    if (selected == null) stringResource(R.string.history_home) else stringResource(R.string.history_back),
                    style = type.body,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.space2),
            ) {
                if (selected != null) {
                    OutlinedButton(
                        onClick = { onContinueChat(selected.conversation) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 40.dp)
                            .testTag(tag("history_continue_chat")),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, atlas.borderStrong),
                        colors = StillwaterControls.outlinedColors(),
                    ) {
                        Text(stringResource(R.string.history_continue_chat))
                    }
                }
                Button(
                    onClick = onNewChat,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 40.dp)
                        .testTag(tag("history_new_chat")),
                    shape = MaterialTheme.shapes.medium,
                    colors = StillwaterControls.buttonColors(),
                ) {
                    Text(stringResource(R.string.new_chat))
                }
            }
        }
        Spacer(Modifier.height(space.space1))
        HorizontalDivider(color = atlas.border, thickness = 1.dp)
        Spacer(Modifier.height(space.space3))

        if (selected == null) {
            Text(
                stringResource(R.string.history),
                style = type.headline,
                color = atlas.ink,
                modifier = Modifier.testTag(tag("history_list_title")),
            )
            Spacer(Modifier.height(space.space2))
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(tag("history_search_input")),
                textStyle = type.body,
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                placeholder = {
                    Text(
                        stringResource(R.string.history_search_hint),
                        style = type.body,
                        color = atlas.inkDisabled,
                    )
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        TextButton(
                            onClick = { onSearchQueryChange("") },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag(tag("history_search_clear")),
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = atlas.inkSoft,
                                disabledContentColor = atlas.inkDisabled,
                            ),
                        ) {
                            Text(stringResource(R.string.clear_conversation), style = type.bodySmall)
                        }
                    }
                } else {
                    null
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = atlas.ink,
                    unfocusedTextColor = atlas.ink,
                    focusedBorderColor = atlas.borderStrong,
                    unfocusedBorderColor = atlas.borderStrong,
                    cursorColor = atlas.accent,
                    focusedContainerColor = atlas.surface,
                    unfocusedContainerColor = atlas.surface,
                    focusedPlaceholderColor = atlas.inkDisabled,
                    unfocusedPlaceholderColor = atlas.inkDisabled,
                    selectionColors = TextSelectionColors(
                        handleColor = atlas.accent,
                        backgroundColor = atlas.accent.copy(alpha = 0.35f),
                    ),
                ),
            )
            Spacer(Modifier.height(space.space2))
            when {
                searchQuery.trim().isNotEmpty() -> when {
                    searchLoading -> Box(
                        Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = atlas.inkMuted)
                    }
                    searchResults.isEmpty() -> Text(
                        stringResource(R.string.history_search_empty),
                        style = type.body,
                        color = atlas.inkSoft,
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = space.space3)
                            .testTag(tag("history_search_empty")),
                    )
                    else -> LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        items(searchResults, key = { "${it.conversationId}:${it.messageId}" }) { hit ->
                            Column(Modifier.fillMaxWidth()) {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenSearchHit(hit) }
                                        .padding(vertical = space.space3)
                                        .testTag(tag("history_search_result")),
                                ) {
                                    Text(
                                        cleanHistoryPreviewText("user", hit.conversationTitle)
                                            .ifBlank { hit.conversationTitle },
                                        style = type.title,
                                        color = atlas.ink,
                                        modifier = Modifier.testTag(tag("history_search_result_title")),
                                    )
                                    Text(
                                        historySearchSnippetAnnotated(
                                            hit.snippet,
                                            SpanStyle(color = atlas.inkSoft, fontSize = type.bodySmall.fontSize),
                                            SpanStyle(color = atlas.ink, fontWeight = FontWeight.SemiBold),
                                        ),
                                        style = type.bodySmall,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .padding(top = 4.dp)
                                            .testTag(tag("history_search_result_snippet")),
                                    )
                                }
                                HorizontalDivider(color = atlas.border, thickness = 1.dp)
                            }
                        }
                    }
                }
                loading -> Box(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = atlas.inkMuted)
                }
                error != null -> Text(
                    error,
                    color = atlas.danger,
                    style = type.body,
                    modifier = Modifier
                        .weight(1f)
                        .padding(top = space.space3)
                        .testTag(tag("history_error")),
                )
                conversations.isEmpty() -> Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = space.space5),
                ) {
                    Text(
                        stringResource(R.string.history_empty_title),
                        style = type.title,
                        color = atlas.ink,
                        modifier = Modifier.testTag(tag("history_empty")),
                    )
                    Spacer(Modifier.height(space.space2))
                    Text(
                        stringResource(R.string.history_empty_subtitle),
                        style = type.body,
                        color = atlas.inkSoft,
                    )
                }
                else -> LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    HistoryGroup.entries.forEach { group ->
                        val rows = groupedConversations[group].orEmpty()
                        if (rows.isNotEmpty()) {
                            item(key = "group_$group") {
                                Text(
                                    text = stringResource(
                                        when (group) {
                                            HistoryGroup.TODAY -> R.string.history_group_today
                                            HistoryGroup.YESTERDAY -> R.string.history_group_yesterday
                                            HistoryGroup.EARLIER -> R.string.history_group_earlier
                                        },
                                    ),
                                    style = type.label,
                                    color = atlas.inkMuted,
                                    modifier = Modifier
                                        .padding(top = space.space4, bottom = space.space1)
                                        .testTag(tag("history_group_${group.name.lowercase()}")),
                                )
                            }
                            items(rows, key = { it.id }) { row ->
                                HistoryRow(
                                    row = row,
                                    group = group,
                                    packageName = packageName,
                                    onOpen = onOpen,
                                    onDelete = { requestDelete(row) },
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = atlas.border, thickness = 1.dp)
            Text(
                stringResource(R.string.history_retention_notice),
                style = type.bodySmall,
                color = atlas.inkMuted,
                modifier = Modifier
                    .padding(top = space.space2, bottom = space.space1)
                    .testTag(tag("history_retention_notice")),
            )
            if (!loading && conversations.isNotEmpty()) {
                TextButton(
                    onClick = { confirmDeleteAll = true },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag(tag("history_delete_all")),
                    shape = MaterialTheme.shapes.medium,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = space.space1),
                    colors = StillwaterControls.dangerTextColors(),
                ) {
                    Text(stringResource(R.string.history_delete_all), style = type.bodySmall)
                }
            }
        } else {
            Text(
                selected.conversation.title,
                style = type.headline,
                color = atlas.ink,
                modifier = Modifier
                    .padding(bottom = space.space2)
                    .testTag(tag("history_reader_title"))
                    .semantics { contentDescription = selected.conversation.title },
            )
            val listState = rememberLazyListState()
            val scrollIndex = remember(selected.messages, scrollToMessageId) {
                scrollToMessageId?.let { id -> selected.messages.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
            }
            LaunchedEffect(scrollIndex) {
                val index = scrollIndex ?: return@LaunchedEffect
                listState.scrollToItem(index.coerceAtMost((selected.messages.size - 1).coerceAtLeast(0)))
                onScrollToMessageConsumed()
            }
            val outcomesByMessage = remember(selected.outcomes) {
                selected.outcomes.groupBy { it.messageId }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag(tag("history_reader")),
            ) {
                items(selected.messages, key = { it.id }) { message ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .testTag(tag("history_message_${message.id}")),
                    ) {
                    val messageCalls = remember(message.id, outcomesByMessage) {
                        outcomesByMessage[message.id].orEmpty().map { outcome ->
                            ChatSnapshot.ToolCall(
                                outcome.requestId,
                                outcome.tool,
                                ToolCoordinator.titleForWireName(outcome.tool),
                                ToolCoordinator.compactSummaryFromJson(outcome.tool, outcome.argumentsJson),
                                outcome.argumentsJson,
                                outcome.status,
                                ToolCoordinator.stripUntrustedPrefix(outcome.resultText),
                                false,
                                false,
                                outcome.succeeded,
                                0L,
                            )
                        }
                    }
                    when (message.role) {
                        "tool" -> {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = space.space2)
                                    .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                                    .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                                    .padding(space.space4),
                            ) {
                                Text(
                                    stringResource(R.string.android_action),
                                    style = type.label,
                                    color = atlas.inkMuted,
                                )
                                Text(
                                    message.text,
                                    style = type.mono,
                                    color = atlas.ink,
                                    modifier = Modifier
                                        .padding(top = space.space1)
                                        .testTag(tag("history_message_tool"))
                                        .semantics { contentDescription = message.text },
                                )
                            }
                            if (messageCalls.isNotEmpty()) {
                                ToolCallTimeline(
                                    toolCalls = messageCalls,
                                    packageName = packageName,
                                    resultTag = "history_tool_outcome_result",
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = space.space2),
                                )
                            }
                        }
                        else -> {
                            val turn = remember(message.id, message.text, message.reasoning, messageCalls) {
                                val cleaned = if (message.role == "assistant") {
                                    ThinkingSanitizer.clean(message.text)
                                } else {
                                    null
                                }
                                ChatSnapshot.Turn(
                                    message.role,
                                    cleaned?.answer ?: message.text,
                                    message.reasoning?.takeIf { it.isNotBlank() } ?: cleaned?.reasoning,
                                    emptyList(),
                                    false,
                                    false,
                                    null,
                                    emptyList(),
                                    if (message.role == "assistant") messageCalls else emptyList(),
                                )
                            }
                            ChatTurn(
                                turn = turn,
                                packageName = packageName,
                                userMessageTag = if (message.role == "user") "history_message_user" else null,
                                assistantMessageTag = if (message.role == "assistant") "history_message_assistant" else null,
                                toolResultTag = if (message.role == "assistant") "history_tool_outcome_result" else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = space.space2),
                            )
                            if (message.role != "assistant" && messageCalls.isNotEmpty()) {
                                ToolCallTimeline(
                                    toolCalls = messageCalls,
                                    packageName = packageName,
                                    resultTag = "history_tool_outcome_result",
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = space.space2),
                                )
                            }
                        }
                    }
                    if (!message.speechTranscript.isNullOrBlank()) {
                        Text(
                            stringResource(R.string.history_speech_transcript, message.speechTranscript),
                            style = type.bodySmall,
                            color = atlas.inkMuted,
                            modifier = Modifier
                                .padding(top = space.space1)
                                .testTag(tag("history_message_speech"))
                                .semantics { contentDescription = message.speechTranscript },
                        )
                    } else if (message.speechTranscriptStatus == "UNAVAILABLE") {
                        val unavailText = stringResource(R.string.history_speech_unavailable)
                        Text(
                            unavailText,
                            style = type.bodySmall,
                            color = atlas.inkMuted,
                            modifier = Modifier
                                .padding(top = space.space1)
                                .testTag(tag("history_message_speech_unavailable"))
                                .semantics { contentDescription = unavailText },
                        )
                    }
                    if (message.role == "assistant" && message.turnStatus != "COMPLETED") {
                        Text(
                            stringResource(R.string.history_turn_status, message.turnStatus.lowercase()),
                            style = type.bodySmall,
                            color = atlas.inkMuted,
                            modifier = Modifier.padding(top = space.space1),
                        )
                    }
                    }
                }
            }
        }
        if (error != null && selected != null) {
            Text(error, color = atlas.danger, modifier = Modifier.testTag(tag("history_error")))
        }
    }
    SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(horizontal = space.screen, vertical = space.space2)
            .testTag(tag("history_undo_snackbar")),
    ) { data ->
        HistoryUndoSnackbar(
            message = data.visuals.message,
            actionLabel = data.visuals.actionLabel,
            onAction = { data.performAction() },
        )
    }
    }
    HistoryDeleteDialogs(
        packageName = packageName,
        confirmDeleteAll = confirmDeleteAll,
        onDismissDeleteAll = { confirmDeleteAll = false },
        onConfirmDeleteAll = {
            onDeleteAll()
            confirmDeleteAll = false
        },
    )
}

/**
 * Compact undo bar for swipe-delete. The stock Material snackbar wrapped
 * the (long) conversation title over several lines and covered a big
 * slice of the list for the whole undo window (Dawid, 2026-12-22).
 * One ellipsized line, 48dp tall, Undo always reachable — also at
 * fontScale 2.0, where the message shrinks instead of the action.
 */
@Composable
internal fun HistoryUndoSnackbar(
    message: String,
    actionLabel: String?,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
            .padding(start = space.space3, end = space.space1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            message,
            style = type.bodySmall,
            color = atlas.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!actionLabel.isNullOrBlank()) {
            TextButton(
                onClick = onAction,
                modifier = Modifier.minimumInteractiveComponentSize(),
                contentPadding = PaddingValues(horizontal = space.space2, vertical = space.space1),
                colors = ButtonDefaults.textButtonColors(contentColor = atlas.ink),
            ) {
                Text(actionLabel, style = type.bodySmall, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * One conversation row: title, clean preview, quiet stamp. The day
 * group header carries the date for Today/Yesterday, so the stamp is
 * time-only there and a date only under Earlier.
 *
 * Deletion is a swipe (end to start) with undo in the host, not a red
 * text button per row. TalkBack gets the same action as a custom
 * accessibility action, since a gesture alone is not reachable there.
 */
@Composable
internal fun HistoryRow(
    row: HistoryPreview,
    group: HistoryGroup,
    packageName: String,
    onOpen: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val tag = { name: String -> "$packageName:id/$name" }
    val atlas = MaterialTheme.atlasColors
    val deleteLabel = stringResource(R.string.history_delete)
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) {
                onDelete()
            }
            // The host hides the row (pending delete); snapping back
            // here keeps undo able to restore the exact same row.
            false
        },
    )
    Column(Modifier.fillMaxWidth()) {
        SwipeToDismissBox(
            state = dismissState,
            enableDismissFromStartToEnd = false,
            modifier = Modifier.testTag(tag("history_row_${row.id}")),
            backgroundContent = { HistorySwipeBackground(deleteLabel) },
        ) {
            HistoryRowContent(row, group, packageName, onOpen, onDelete)
        }
        HorizontalDivider(color = atlas.border, thickness = 1.dp)
    }
}

@Composable
private fun HistorySwipeBackground(deleteLabel: String) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Box(
        Modifier
            .fillMaxSize()
            .background(atlas.danger.copy(alpha = 0.18f))
            .padding(horizontal = space.space4),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Text(deleteLabel, style = type.bodySmall, color = atlas.danger)
    }
}

@Composable
private fun HistoryRowContent(
    row: HistoryPreview,
    group: HistoryGroup,
    packageName: String,
    onOpen: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val tag = { name: String -> "$packageName:id/$name" }
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val deleteLabel = stringResource(R.string.history_delete)
    Column(
        Modifier
            .fillMaxWidth()
            .background(atlas.surface)
            .clickable { onOpen(row.id) }
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(deleteLabel) {
                        onDelete()
                        true
                    },
                )
            }
            .padding(vertical = space.space3)
            .testTag(tag("history_item")),
    ) {
        Text(
            row.title,
            style = type.title,
            color = atlas.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            row.preview.ifBlank { stringResource(R.string.history_no_preview) },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = type.bodySmall,
            color = atlas.inkSoft,
            modifier = Modifier.padding(top = 4.dp).testTag(tag("history_item_preview")),
        )
        Text(
            historyStamp(row, group),
            style = type.bodySmall,
            color = atlas.inkMuted,
            modifier = Modifier.padding(top = 4.dp).testTag(tag("history_item_timestamp")),
        )
    }
}

/** Time inside a day group; the date only where the group cannot say it. */
private fun historyStamp(row: HistoryPreview, group: HistoryGroup): String =
    if (group == HistoryGroup.EARLIER) {
        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(row.updatedAt))
    } else {
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(row.updatedAt))
    }

/** How long swipe-delete stays undoable before it commits. */
private const val UNDO_WINDOW_MS = 6_000L
