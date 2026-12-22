package com.notcherry.lfm3pocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.launch
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.StillwaterMono
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import kotlinx.coroutines.delay

/**
 * Contextual Speak reply / Stop speech, as a quiet text action under
 * the last answer (mockup chat panel) — never a button dock below the
 * composer pill (#567). Label/enabled are painted by the host voice
 * coordinator; [visible] is true only when a reply exists or speech
 * is active.
 */
data class SpeakReplyAction(
    val visible: Boolean = false,
    val enabled: Boolean = false,
    val label: String? = null,
    val onClick: () -> Unit = {},
)

internal data class UserAttachmentBadge(val kind: String, val label: String)
internal data class ParsedUserTurn(val body: String, val attachments: List<UserAttachmentBadge>)

internal fun parseUserTurnAttachments(raw: String): ParsedUserTurn {
    if (raw.isEmpty()) return ParsedUserTurn("", emptyList())
    val bodyLines = ArrayList<String>()
    val badges = ArrayList<UserAttachmentBadge>()
    for (line in raw.split('\n')) {
        val trimmed = line.trim()
        when {
            trimmed == "[photo attached]" -> badges.add(UserAttachmentBadge("PHOTO", "Photo"))
            trimmed == "[photo context]" -> badges.add(UserAttachmentBadge("PHOTO", "Photo context"))
            trimmed == "[voice recording attached]" -> badges.add(UserAttachmentBadge("AUDIO", "Voice recording"))
            trimmed.startsWith("[documents attached:") && trimmed.endsWith("]") -> {
                val inner = trimmed.removePrefix("[documents attached:").removeSuffix("]").trim()
                if (inner.isNotEmpty()) {
                    inner.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { name ->
                        badges.add(UserAttachmentBadge("DOC", name))
                    }
                }
            }
            else -> bodyLines.add(line)
        }
    }
    return ParsedUserTurn(bodyLines.joinToString("\n").trimEnd(), badges)
}

/**
 * Atlas chat transcript visuals: open text blocks, Reasoning rail, expandable tool calls, markdown, sources.
 * Flat Automator text lives on ChatPanel's real [R.id.chat_transcript] TextView (U08/U15).
 */
@Suppress("LongParameterList") // Transcript state + host callbacks; recipes already bundled.
@Composable
fun ChatTurnList(
    turns: List<ChatSnapshot.Turn>,
    packageName: String,
    modifier: Modifier = Modifier,
    userMessageTag: String? = null,
    assistantMessageTag: String? = null,
    autoScroll: Boolean = true,
    modelReady: Boolean = true,
    modelLoading: Boolean = false,
    selectedModelName: String = "",
    onOpenSettings: () -> Unit = {},
    recipes: RecipeListDeps = RecipeListDeps(),
    onRetryInterrupted: (String) -> Unit = {},
    onOpenAttachment: (ChatSnapshot.AttachmentRef) -> Unit = {},
    speakReply: SpeakReplyAction = SpeakReplyAction(),
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val space = MaterialTheme.atlasSpacing
    val atlas = MaterialTheme.atlasColors
    var autoFollow by remember { mutableStateOf(true) }
    val showJumpToBottom by remember(scroll) {
        derivedStateOf {
            !autoFollow &&
                scroll.maxValue in 1 until Int.MAX_VALUE &&
                scroll.maxValue - scroll.value > 48
        }
    }
    AutoScrollTurns(scroll, turns, autoScroll, autoFollow) { autoFollow = it }
    val lastTurn = turns.lastOrNull()
    val showSpeakReply = speakReply.visible && lastTurn?.streaming == false && lastTurn.role != "user"
    Box(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
            if (turns.isEmpty()) {
                EmptyConversation(packageName, modelReady, modelLoading, selectedModelName, onOpenSettings, recipes)
            } else {
                turns.forEachIndexed { index, turn ->
                    ChatTurn(
                        turn, packageName,
                        Modifier.fillMaxWidth().padding(vertical = space.turnY),
                        userMessageTag, assistantMessageTag,
                        onRetryInterrupted = onRetryInterrupted, onOpenAttachment = onOpenAttachment,
                    )
                    if (index < turns.lastIndex) {
                        HorizontalDivider(color = atlas.border.copy(alpha = 0.5f), thickness = 1.dp)
                    }
                }
                if (showSpeakReply) SpeakReplyTextAction(speakReply, packageName)
            }
        }
        if (showJumpToBottom && turns.isNotEmpty()) {
            val jumpMod = Modifier.align(Alignment.BottomEnd).padding(bottom = space.space2)
                .background(atlas.surfaceRaised, MaterialTheme.shapes.small)
                .border(1.dp, atlas.border, MaterialTheme.shapes.small)
                .padding(horizontal = space.space3, vertical = space.space2)
            QuietChatAction(
                "↓",
                stringResource(R.string.chat_scroll_to_bottom),
                "$packageName:id/chat_scroll_to_bottom",
                {
                    autoFollow = true
                    scope.launch { scroll.animateScrollTo(scroll.maxValue) }
                },
                jumpMod,
            )
        }
    }
}

@Composable
private fun AutoScrollTurns(
    scroll: ScrollState,
    turns: List<ChatSnapshot.Turn>,
    autoScroll: Boolean,
    autoFollow: Boolean,
    onAutoFollowChange: (Boolean) -> Unit,
) {
    LaunchedEffect(scroll) {
        snapshotFlow { Triple(scroll.isScrollInProgress, scroll.value, scroll.maxValue) }
            .collect { (scrolling, value, max) ->
                if (max in 1 until Int.MAX_VALUE) {
                    if (max - value <= 48) {
                        onAutoFollowChange(true)
                    } else if (scrolling) {
                        onAutoFollowChange(false)
                    }
                }
            }
    }
    var previousTurnCount by remember { mutableIntStateOf(turns.size) }
    LaunchedEffect(
        turns.size,
        turns.lastOrNull()?.text,
        turns.lastOrNull()?.reasoning,
        turns.lastOrNull()?.streaming,
        turns.lastOrNull()?.toolCalls?.size,
    ) {
        val addedTurn = turns.size > previousTurnCount
        previousTurnCount = turns.size
        if (addedTurn) {
            onAutoFollowChange(true)
        }
        val enabled = autoScroll && turns.isNotEmpty()
        if (enabled && (addedTurn || autoFollow)) {
            scroll.scrollTo(scroll.maxValue)
        }
    }
}

@Composable
private fun QuietChatAction(
    text: String,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .testTag(testTag)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = type.label, color = atlas.inkSoft)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatTurn(
    turn: ChatSnapshot.Turn,
    packageName: String,
    modifier: Modifier = Modifier,
    userMessageTag: String? = null,
    assistantMessageTag: String? = null,
    toolResultTag: String? = null,
    onRetryInterrupted: (String) -> Unit = {},
    onOpenAttachment: (ChatSnapshot.AttachmentRef) -> Unit = {},
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val isUser = turn.role == "user"
    val roleLabel = if (isUser) stringResource(R.string.chat_role_you) else stringResource(R.string.app_name)
    val bodyTag = when {
        isUser && userMessageTag != null -> "$packageName:id/$userMessageTag"
        !isUser && assistantMessageTag != null -> "$packageName:id/$assistantMessageTag"
        else -> null
    }
    Column(modifier) {
        Text(
            roleLabel,
            style = type.label,
            color = if (isUser) atlas.inkMuted else atlas.accent,
        )
        Spacer(Modifier.height(space.space2))
        if (isUser) {
            val parsed = remember(turn.text) { parseUserTurnAttachments(turn.text) }
            val attachmentRefs = remember(turn.attachments, parsed.attachments) {
                if (turn.attachments.isNotEmpty()) {
                    turn.attachments
                } else {
                    parsed.attachments.map { badge ->
                        ChatSnapshot.AttachmentRef(badge.kind, badge.label, "", "", "")
                    }
                }
            }
            SelectionContainer {
                Text(
                    text = parsed.body.ifBlank { turn.text },
                    style = type.body,
                    color = atlas.inkSoft,
                    modifier = Modifier
                        .drawBehind {
                            drawLine(
                                color = atlas.accent,
                                start = Offset(0f, 0f),
                                end = Offset(0f, size.height),
                                strokeWidth = 2.dp.toPx(),
                            )
                        }
                        .padding(start = space.space4)
                        .then(if (bodyTag != null) Modifier.testTag(bodyTag) else Modifier)
                        // History E2E uses By.desc(user text) for voice/transcript exposure.
                        .semantics { contentDescription = turn.text },
                )
            }
            if (attachmentRefs.isNotEmpty()) {
                Spacer(Modifier.height(space.space2))
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = space.space4),
                    horizontalArrangement = Arrangement.spacedBy(space.space2),
                    verticalArrangement = Arrangement.spacedBy(space.space1),
                ) {
                    attachmentRefs.forEach { ref ->
                        val openable = ref.path.isNotEmpty() || ref.sourceUri.isNotEmpty() || ref.fallbackText.isNotEmpty()
                        Row(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .background(atlas.surfaceRaised, MaterialTheme.shapes.small)
                                .border(1.dp, if (openable) atlas.accent.copy(alpha = 0.6f) else atlas.borderStrong, MaterialTheme.shapes.small)
                                .clickable { onOpenAttachment(ref) }
                                .padding(horizontal = space.space2, vertical = 5.dp)
                                .testTag("$packageName:id/turn_attachment_chip"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = ref.kind,
                                style = type.mono,
                                color = atlas.accent,
                            )
                            Text(
                                text = " · ${ref.label}" + if (openable) " ↗" else "",
                                style = type.bodySmall,
                                color = atlas.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        } else {
            // Always place collapsible reasoning and expandable tool calls above the answer
            // across all viewports so assistant text and code blocks get 100% reading width.
            if (!turn.reasoning.isNullOrBlank()) {
                ReasoningRail(
                    reasoning = turn.reasoning!!,
                    streaming = turn.streaming && turn.text.isBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = space.space3),
                )
            }
            if (turn.toolCalls.isNotEmpty()) {
                ToolCallTimeline(
                    toolCalls = turn.toolCalls,
                    packageName = packageName,
                    resultTag = toolResultTag,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = space.space3),
                )
            }
            AssistantAnswerColumn(
                turn = turn,
                packageName = packageName,
                bodyTag = bodyTag,
                onRetryInterrupted = onRetryInterrupted,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun AssistantAnswerColumn(
    turn: ChatSnapshot.Turn,
    packageName: String,
    bodyTag: String?,
    onRetryInterrupted: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val space = MaterialTheme.atlasSpacing
    // Last line of defence: raw tool-call markup is protocol, never copy
    // (design-standards rule 7), even from a legacy restored row.
    val visibleText = remember(turn.text) { ModelToolBridge.stripToolCallMarkup(turn.text) }
    val citations = remember(visibleText) { GroundedCitations.parseCitations(visibleText) }
    val body = remember(visibleText) { GroundedCitations.stripCitationLines(visibleText) }
    Column(modifier) {
        SelectionContainer {
            Column(
                Modifier
                    .then(if (bodyTag != null) Modifier.testTag(bodyTag) else Modifier)
                    .semantics { contentDescription = visibleText },
            ) {
                if (body.isNotBlank()) {
                    MarkdownBody(body)
                } else if (citations.isEmpty() && visibleText.isNotBlank()) {
                    MarkdownBody(visibleText)
                }
                if (turn.streaming) {
                    StreamingCursor()
                }
            }
        }
        if (!turn.streaming && citations.isNotEmpty()) {
            Spacer(Modifier.height(space.space2))
            CitationCards(citations = citations, packageName = packageName)
        }
        if (!turn.streaming && turn.sources.isNotEmpty()) {
            Spacer(Modifier.height(space.space2))
            SourceLinks(turn.sources)
        }
        if (!turn.streaming && visibleText.isNotBlank()) {
            val clipboard = LocalClipboardManager.current
            val copyLabel = stringResource(R.string.copy)
            QuietChatAction(
                copyLabel, copyLabel, "$packageName:id/chat_copy_answer",
                { clipboard.setText(AnnotatedString(visibleText)) },
                Modifier.padding(vertical = space.space2),
            )
        }
        if (turn.interrupted && !turn.turnId.isNullOrBlank()) {
            Spacer(Modifier.height(space.space2))
            val retryLabel = stringResource(R.string.chat_interrupted_retry)
            QuietChatAction(
                retryLabel, retryLabel, "$packageName:id/chat_retry_interrupted",
                { onRetryInterrupted(turn.turnId!!) },
                Modifier.padding(vertical = space.space2),
            )
        }
    }
}

@Suppress("LongParameterList") // Empty-state state + bundled recipe deps.
@Composable
private fun EmptyConversation(
    packageName: String,
    modelReady: Boolean,
    modelLoading: Boolean,
    selectedModelName: String,
    onOpenSettings: () -> Unit,
    recipes: RecipeListDeps,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Column(Modifier.padding(top = space.space4, bottom = space.space6)) {
        EmptyModelStateCard(packageName, modelReady, modelLoading, selectedModelName, onOpenSettings)
        if (modelReady) {
            // With no model the setup state above already says what happens
            // next; repeating "No conversation yet" under it is card-in-card
            // duplication, so the headline only speaks for a ready chat.
            Text(
                text = stringResource(R.string.chat_empty_title),
                style = type.headline,
                color = atlas.ink,
            )
            Spacer(Modifier.height(space.space2))
            Text(
                text = stringResource(R.string.chat_empty_subtitle),
                style = type.body,
                color = atlas.inkSoft,
            )
            Spacer(Modifier.height(space.space5))
        }
        Text(
            text = stringResource(R.string.recipe_heading),
            style = type.label,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space2))
        StarterTaskList(
            recipes = StarterRecipes.all,
            environment = recipes.environment,
            packageName = packageName,
            onRecipe = recipes.onRecipe,
            onRepair = recipes.onRepair,
        )
    }
}

@Composable
fun StreamingCursor(modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            visible = !visible
        }
    }
    Text(
        text = FlatTranscriptFormatter.STREAM_CURSOR.toString(),
        style = MaterialTheme.atlasTypography.body,
        color = MaterialTheme.atlasColors.cursor,
        modifier = modifier.alpha(if (visible) 1f else 0.15f),
    )
}

@Composable
private fun SourceLinks(sources: List<ChatSnapshot.Source>) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    Column(Modifier.fillMaxWidth()) {
        sources.forEachIndexed { index, source ->
            val label = buildAnnotatedString {
                withStyle(SpanStyle(color = atlas.inkMuted, fontFamily = StillwaterMono)) {
                    append("[${index + 1}] ")
                }
                withLink(
                    LinkAnnotation.Url(
                        source.url,
                        TextLinkStyles(
                            style = SpanStyle(
                                color = atlas.accent,
                                textDecoration = TextDecoration.Underline,
                            ),
                        ),
                    ),
                ) {
                    append(source.title.ifBlank { source.url })
                }
            }
            Text(
                text = label,
                style = type.bodySmall,
                color = atlas.inkMuted,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
    }
}

@Composable
private fun SpeakReplyTextAction(speakReply: SpeakReplyAction, packageName: String) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val speakLabel = speakReply.label ?: stringResource(R.string.speak_reply)
    Spacer(Modifier.height(space.space2))
    // Quiet text action under the last answer; gold stays with Send.
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            // One semantics node for the whole action: label text, content
            // description, click and testTag together, so TalkBack and
            // UiAutomator By.res().textContains see a single labelled
            // voice_speak action instead of an unlabelled clickable box
            // with separate label nodes.
            .clearAndSetSemantics {
                contentDescription = speakLabel
                text = AnnotatedString(speakLabel)
                testTag = packageName + ":id/voice_speak"
                role = Role.Button
                if (speakReply.enabled) {
                    onClick { speakReply.onClick(); true }
                } else {
                    disabled()
                }
            }
            .clickable(enabled = speakReply.enabled) { speakReply.onClick() }
            .padding(vertical = space.space2),
    ) {
        Text(
            text = speakLabel,
            style = type.label,
            color = if (speakReply.enabled) atlas.inkSoft else atlas.inkDisabled,
        )
    }
}
