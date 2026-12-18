package com.notcherry.lfm3pocket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.PocketTheme
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import java.io.File
import java.util.function.Consumer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Chat shell: Compose Atlas turns plus a real Android [R.id.chat_transcript] TextView so
 * UiAutomator Stage 1 can read flat transcript text without Compose occlusion/alpha issues.
 */
@Suppress("LongParameterList") // Host wiring bundle; each callback is one existing host action.
class ChatPanel @JvmOverloads constructor(
    context: Context,
    private val send: Consumer<String>,
    private val stop: Runnable,
    private val clear: Runnable,
    private val retryInterrupted: Consumer<String> = Consumer { },
    private val compact: Runnable = Runnable { },
    private val openSettings: Runnable = Runnable { },
    private val openAttachment: Consumer<ChatSnapshot.AttachmentRef> = Consumer { },
    private val clearActiveDocuments: Runnable = Runnable { },
    private val clearActiveImages: Runnable = Runnable { },
    private val onRecipe: Consumer<StarterRecipe> = Consumer { },
    private val onRecipeRepair: Consumer<RecipeRepair> = Consumer { },
) : LinearLayout(context) {
    class ImageItem(
        val path: String,
        val label: String,
        val caption: String,
        val onRemove: Runnable,
        val onOpen: Runnable,
    )

    private data class Controls(
        val send: Boolean = false,
        val stop: Boolean = false,
        val clear: Boolean = true,
        val compact: Boolean = false,
    )
    internal data class ToolCardState(
        val details: String,
        val risk: String,
        val status: String,
        val result: String,
        val pending: Boolean,
        val approve: Runnable?,
        val reject: Runnable?,
        val showOpenSettings: Boolean = false,
        val openSettingsOverride: Runnable? = null,
        val riskConfirm: Boolean = false,
    )
    internal data class DocumentAttachment(val name: String, val onRemove: Runnable, val onOpen: Runnable?)
    internal data class AudioAttachment(val label: String, val onRemove: Runnable, val onOpen: Runnable?)

    private var snapshot by mutableStateOf(ChatSnapshot(emptyList(), "", false))
    private var liveStatus by mutableStateOf("")
    private var searchModeEnabled by mutableStateOf(false)
    private var modelReadyState by mutableStateOf(false)
    private var modelLoadingState by mutableStateOf(false)
    private var selectedModelName by mutableStateOf("")
    private var toolCard by mutableStateOf<ToolCardState?>(null)
    private var pendingImages by mutableStateOf<List<ImageItem>>(emptyList())
    private var audioAttachment by mutableStateOf<AudioAttachment?>(null)
    private var documentAttachments by mutableStateOf<List<DocumentAttachment>>(emptyList())
    private var importingDocumentLabels by mutableStateOf<List<String>>(emptyList())
    private var controls by mutableStateOf(Controls())
    private var pendingDraft by mutableStateOf<String?>(null)
    private var recipeEnvState by mutableStateOf(RecipeEnvironment(false, false, false))

    private val transcriptHost = TextView(context).apply {
        id = R.id.chat_transcript
        visibility = View.VISIBLE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        setTextColor(Color.TRANSPARENT)
        setBackgroundColor(Color.TRANSPARENT)
        textSize = 14f
        text = FlatTranscriptFormatter.EMPTY_TRANSCRIPT
        contentDescription = FlatTranscriptFormatter.EMPTY_TRANSCRIPT
    }

    private val composeView = object : AbstractComposeView(context) {
        @Composable
        override fun Content() {
            ChatPanelContent()
        }
    }

    init {
        orientation = VERTICAL
        // 1px Automator host above Compose — never occluded, always in the a11y tree.
        val px = (resources.displayMetrics.density).toInt().coerceAtLeast(1)
        addView(transcriptHost, LayoutParams(LayoutParams.MATCH_PARENT, px))
        addView(composeView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun publishFlatTranscript(text: String) {
        transcriptHost.text = text
        transcriptHost.contentDescription = text
    }

    fun render(text: String, status: String) {
        publishFlatTranscript(text)
        liveStatus = status
    }

    fun renderSnapshot(next: ChatSnapshot) {
        snapshot = next
        publishFlatTranscript(FlatTranscriptFormatter.formatSnapshot(next))
        liveStatus = next.status
    }

    /** Starter job availability, refreshed by the host on every control paint. */
    fun setRecipeEnvironment(environment: RecipeEnvironment) {
        recipeEnvState = environment
    }

    fun setIdleMode(searchEnabled: Boolean) {
        searchModeEnabled = searchEnabled
    }

    @JvmOverloads
    fun setModelState(ready: Boolean, loading: Boolean, selectedModel: String = "") {
        modelReadyState = ready
        modelLoadingState = loading && !ready
        selectedModelName = selectedModel
    }

    fun clearToolCard() {
        toolCard = null
    }

    @JvmOverloads
    fun renderToolCard(
        details: String,
        risk: String,
        status: String,
        result: String,
        pending: Boolean,
        approve: Runnable?,
        reject: Runnable?,
        showOpenSettings: Boolean = false,
        openSettingsOverride: Runnable? = null,
        riskConfirm: Boolean = false,
    ) {
        if (details.isBlank() && status.isBlank() && result.isBlank() && !pending) {
            toolCard = null
            return
        }
        toolCard = ToolCardState(
            details, risk, status, result, pending, approve, reject,
            showOpenSettings, openSettingsOverride, riskConfirm,
        )
    }

    fun updateControls(canSend: Boolean, canStop: Boolean, canClear: Boolean) {
        updateControls(canSend, canStop, canClear, false)
    }

    fun updateControls(canSend: Boolean, canStop: Boolean, canClear: Boolean, canCompact: Boolean) {
        controls = Controls(canSend, canStop, canClear, canCompact)
        if (canSend) {
            modelReadyState = true
            modelLoadingState = false
        }
    }

    fun showImageAttachment(path: String, onRemove: Runnable) {
        showImageAttachment(path, "", onRemove)
    }

    fun showImageAttachment(path: String, caption: String, onRemove: Runnable) {
        pendingImages = listOf(
            ImageItem(path, "", caption.orEmpty(), onRemove) {
                openAttachment.accept(ChatSnapshot.AttachmentRef("PHOTO", "Photo", path, "", ""))
            },
        )
    }

    fun setImageAttachments(items: List<ImageItem>) {
        pendingImages = items.toList()
    }

    fun clearImageAttachment() {
        pendingImages = emptyList()
    }

    fun setDocumentAttachments(names: List<String>, onRemoveAt: Consumer<Int>) {
        setDocumentAttachments(names, onRemoveAt, null)
    }

    fun setDocumentAttachments(names: List<String>, onRemoveAt: Consumer<Int>, onOpenAt: Consumer<Int>?) {
        val list = ArrayList<DocumentAttachment>(names.size)
        for (i in names.indices) {
            val index = i
            list.add(
                DocumentAttachment(
                    names[i],
                    { onRemoveAt.accept(index) },
                    onOpenAt?.let { handler -> Runnable { handler.accept(index) } },
                ),
            )
        }
        documentAttachments = list
    }

    fun clearDocumentAttachments() {
        documentAttachments = emptyList()
    }

    @JvmOverloads
    fun setAudioAttachment(label: String, onRemove: Runnable, onOpen: Runnable? = null) {
        audioAttachment = AudioAttachment(label, onRemove, onOpen)
    }

    fun clearAudioAttachment() {
        audioAttachment = null
    }

    fun setImportingDocuments(labels: List<String>) {
        importingDocumentLabels = labels.toList()
    }

    /** Prefills the composer. Share targets and typed ASK intents use this. */
    fun setDraft(text: String?) {
        if (text.isNullOrBlank()) return
        pendingDraft = text.trim()
    }

    /** Starter job draft: trailing space/newlines are intentional, keep them. */
    fun setRecipeDraft(text: String) {
        if (text.isBlank()) return
        pendingDraft = text
    }

    private fun tag(name: String) = "${context.packageName}:id/$name"

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ChatPanelContent() {
        PocketTheme {
            var input by remember { mutableStateOf("") }
            val draft = pendingDraft
            LaunchedEffect(draft) {
                if (draft != null) {
                    input = draft
                    pendingDraft = null
                }
            }
            val focus = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            val atlas = MaterialTheme.atlasColors
            val type = MaterialTheme.atlasTypography
            val space = MaterialTheme.atlasSpacing
            val idleMode = if (searchModeEnabled) {
                stringResource(R.string.mode_composer_web_search)
            } else {
                stringResource(R.string.mode_local)
            }
            val imagePathsKey = pendingImages.map { it.path }
            var previewBitmaps by remember(imagePathsKey) { mutableStateOf<Map<String, Bitmap?>>(emptyMap()) }
            var previewsLoaded by remember(imagePathsKey) { mutableStateOf(false) }
            LaunchedEffect(imagePathsKey) {
                previewsLoaded = false
                previewBitmaps = if (imagePathsKey.isEmpty()) {
                    emptyMap()
                } else {
                    withContext(Dispatchers.IO) {
                        val map = LinkedHashMap<String, Bitmap?>(imagePathsKey.size)
                        for (path in imagePathsKey) {
                            map[path] = ImageAttachmentFiles.decodePreview(File(path))
                        }
                        map
                    }
                }
                previewsLoaded = true
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .drawBehind {
                        drawRect(
                            Brush.radialGradient(
                                colors = listOf(atlas.surfaceGlow, atlas.surface),
                                center = Offset(size.width / 2f, 0f),
                                radius = size.maxDimension.coerceAtLeast(1f),
                            ),
                        )
                    }
                    .semantics { testTagsAsResourceId = true },
            ) {
                toolCard?.let { card ->
                    ChatToolCard(
                        card = card,
                        tag = ::tag,
                        onDismiss = { toolCard = null },
                        openSettings = openSettings,
                    )
                }
                ChatTurnList(
                    turns = snapshot.turns,
                    packageName = context.packageName,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    modelReady = modelReadyState,
                    modelLoading = modelLoadingState,
                    selectedModelName = selectedModelName,
                    onOpenSettings = { openSettings.run() },
                    recipes = RecipeCardsDeps(
                        environment = recipeEnvState,
                        onRecipe = { recipe -> onRecipe.accept(recipe) },
                        onRepair = { repair -> onRecipeRepair.accept(repair) },
                    ),
                    onRetryInterrupted = { turnId -> retryInterrupted.accept(turnId) },
                    onOpenAttachment = { ref -> openAttachment.accept(ref) },
                )
                ChatPanelStrips(
                    snapshot = snapshot,
                    modelReadyState = modelReadyState,
                    modelLoadingState = modelLoadingState,
                    selectedModelName = selectedModelName,
                    importingDocumentLabels = importingDocumentLabels,
                    documentAttachments = documentAttachments,
                    pendingImages = pendingImages,
                    previewBitmaps = previewBitmaps,
                    previewsLoaded = previewsLoaded,
                    audioAttachment = audioAttachment,
                    tag = ::tag,
                    openAttachment = openAttachment,
                    clearActiveDocuments = clearActiveDocuments,
                    clearActiveImages = clearActiveImages,
                )
                val hasClearableContent = snapshot.turns.isNotEmpty() || input.isNotEmpty() ||
                    pendingImages.isNotEmpty() || audioAttachment != null || documentAttachments.isNotEmpty()
                val showCompact = controls.compact && snapshot.turns.isNotEmpty()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(atlas.surfaceRaised, MaterialTheme.shapes.large)
                        .border(width = 1.dp, color = atlas.border, shape = MaterialTheme.shapes.large)
                        .padding(horizontal = space.composer, vertical = space.space2),
                ) {
                    ChatLiveStatus(idleMode, liveStatus, context.packageName, snapshot.traceLines)
                    Spacer(Modifier.height(space.space1))
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        textStyle = type.body,
                        placeholder = {
                            Text(
                                stringResource(R.string.chat_write_message),
                                style = type.body,
                                color = atlas.inkDisabled,
                            )
                        },
                        minLines = 1,
                        maxLines = 5,
                        shape = MaterialTheme.shapes.medium,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = atlas.ink,
                            unfocusedTextColor = atlas.ink,
                            disabledTextColor = atlas.inkDisabled,
                            focusedBorderColor = atlas.accent,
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(tag("chat_input")),
                    )
                    Spacer(Modifier.height(space.space1))
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(space.space2),
                        ) {
                            if (showCompact) {
                                TextButton(
                                    onClick = { compact.run() },
                                    enabled = true,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag(tag("chat_compact")),
                                    contentPadding = PaddingValues(horizontal = space.space3, vertical = 6.dp),
                                    colors = StillwaterControls.textButtonColors(),
                                ) {
                                    Text(stringResource(R.string.compact_short), style = type.bodySmall)
                                }
                            }
                            if (hasClearableContent) {
                                TextButton(
                                    onClick = { clear.run() },
                                    enabled = controls.clear,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag(tag("chat_clear")),
                                    contentPadding = PaddingValues(horizontal = space.space3, vertical = 6.dp),
                                    colors = ButtonDefaults.textButtonColors(
                                        contentColor = atlas.accent,
                                        disabledContentColor = atlas.inkDisabled,
                                    ),
                                ) {
                                    Text(stringResource(R.string.clear_conversation), style = type.bodySmall)
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(space.space2),
                        ) {
                            if (controls.stop) {
                                OutlinedButton(
                                    onClick = { stop.run() },
                                    enabled = true,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .heightIn(min = 44.dp)
                                        .testTag(tag("chat_stop")),
                                    shape = MaterialTheme.shapes.medium,
                                    border = BorderStroke(1.dp, atlas.danger),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = atlas.danger,
                                        disabledContentColor = atlas.inkMuted,
                                    ),
                                ) { Text(stringResource(R.string.stop)) }
                            }
                            Button(
                                onClick = {
                                    val text = input
                                    input = ""
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    send.accept(text)
                                },
                                enabled = controls.send,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .heightIn(min = 44.dp)
                                    .testTag(tag("chat_send")),
                                shape = MaterialTheme.shapes.medium,
                                colors = StillwaterControls.buttonColors(),
                            ) {
                                if (modelLoadingState && !controls.send) {
                                    CircularProgressIndicator(
                                        Modifier.size(14.dp),
                                        color = atlas.accent,
                                        trackColor = atlas.border,
                                        strokeWidth = 1.8.dp,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.loading_short))
                                } else {
                                    Text(stringResource(R.string.send))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
