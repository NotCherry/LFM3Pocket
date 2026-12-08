package com.notcherry.lfm3pocket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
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
    private data class ToolCardState(
        val details: String,
        val risk: String,
        val status: String,
        val result: String,
        val pending: Boolean,
        val approve: Runnable?,
        val reject: Runnable?,
        val showOpenSettings: Boolean = false,
        val openSettingsOverride: Runnable? = null,
    )
    private data class DocumentAttachment(val name: String, val onRemove: Runnable, val onOpen: Runnable?)
    private data class AudioAttachment(val label: String, val onRemove: Runnable, val onOpen: Runnable?)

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
    ) {
        if (details.isBlank() && status.isBlank() && result.isBlank() && !pending) {
            toolCard = null
            return
        }
        toolCard = ToolCardState(
            details, risk, status, result, pending, approve, reject, showOpenSettings, openSettingsOverride,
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
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space3, vertical = space.space2)
                            .background(atlas.surfaceRaised, MaterialTheme.shapes.large)
                            .border(1.dp, atlas.borderStrong, MaterialTheme.shapes.large)
                            .padding(space.space4),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.android_action),
                                style = type.title,
                                color = atlas.ink,
                            )
                            if (!card.pending) {
                                TextButton(
                                    onClick = { toolCard = null },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag(tag("tool_dismiss")),
                                    contentPadding = PaddingValues(horizontal = space.space2, vertical = 2.dp),
                                    colors = StillwaterControls.textButtonColors(),
                                ) {
                                    Text(stringResource(R.string.dismiss), style = type.label, color = atlas.inkMuted)
                                }
                            }
                        }
                        Spacer(Modifier.height(space.space1))
                        // Scroll ONLY the details/preview body so Approve/Decline buttons remain
                        // permanently visible and unclipped even at fontScale = 2.0 (AGENTS.md §2.6).
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Text(
                                card.details,
                                style = type.mono,
                                color = atlas.ink,
                                modifier = Modifier.testTag(tag("tool_details")),
                            )
                            if (card.risk.isNotBlank()) {
                                Text(
                                    card.risk,
                                    style = type.mono,
                                    color = riskColor(card.risk, atlas),
                                    modifier = Modifier
                                        .padding(top = space.space1)
                                        .testTag(tag("tool_risk")),
                                )
                            }
                            Text(
                                card.status,
                                style = type.bodySmall,
                                color = atlas.inkMuted,
                                modifier = Modifier
                                    .padding(top = space.space1)
                                    .testTag(tag("tool_status")),
                            )
                            if (card.result.isNotBlank()) {
                                Text(
                                    card.result,
                                    style = type.mono,
                                    color = atlas.ink,
                                    modifier = Modifier
                                        .padding(top = space.space1)
                                        .testTag(tag("tool_result")),
                                )
                            }
                        }
                        if (card.pending) {
                            Row(
                                Modifier.padding(top = space.space3),
                                horizontalArrangement = Arrangement.spacedBy(space.space2),
                            ) {
                                OutlinedButton(
                                    onClick = { card.reject?.run() },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .heightIn(min = 42.dp)
                                        .testTag(tag("tool_reject")),
                                    shape = MaterialTheme.shapes.medium,
                                    border = BorderStroke(1.dp, atlas.danger),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = atlas.danger,
                                        disabledContentColor = atlas.inkDisabled,
                                    ),
                                ) { Text(stringResource(R.string.reject)) }
                                Button(
                                    onClick = { card.approve?.run() },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .heightIn(min = 42.dp)
                                        .testTag(tag("tool_approve")),
                                    shape = MaterialTheme.shapes.medium,
                                    colors = StillwaterControls.buttonColors(),
                                ) { Text(stringResource(R.string.approve)) }
                            }
                        } else if (card.showOpenSettings) {
                            Row(
                                Modifier.padding(top = space.space3),
                                horizontalArrangement = Arrangement.spacedBy(space.space2),
                            ) {
                                Button(
                                    onClick = { (card.openSettingsOverride ?: openSettings).run() },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .heightIn(min = 42.dp)
                                        .testTag(tag("tool_open_settings")),
                                    shape = MaterialTheme.shapes.medium,
                                    colors = StillwaterControls.buttonColors(),
                                ) { Text(stringResource(R.string.open_settings_action)) }
                            }
                        }
                    }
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
                    onSuggest = { input = it },
                    onRetryInterrupted = { turnId -> retryInterrupted.accept(turnId) },
                    onOpenAttachment = { ref -> openAttachment.accept(ref) },
                )
                if (modelLoadingState && !modelReadyState && snapshot.turns.isNotEmpty()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space2, vertical = space.space1)
                            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.accent, MaterialTheme.shapes.medium)
                            .padding(horizontal = space.space3, vertical = space.space2)
                            .testTag(tag("chat_model_loading_banner")),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(space.space2),
                        ) {
                            CircularProgressIndicator(
                                Modifier.size(14.dp),
                                color = atlas.accent,
                                trackColor = atlas.border,
                                strokeWidth = 1.8.dp,
                            )
                            Text(
                                stringResource(R.string.chat_empty_loading_model_title),
                                style = type.label,
                                color = atlas.accent,
                            )
                        }
                        if (selectedModelName.isNotBlank()) {
                            Text(
                                selectedModelName,
                                style = type.mono,
                                color = atlas.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 3.dp),
                            )
                        }
                    }
                }
                if (importingDocumentLabels.isNotEmpty()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space2, vertical = space.space1)
                            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.accent, MaterialTheme.shapes.medium)
                            .padding(horizontal = space.space3, vertical = space.space2)
                            .testTag(tag("document_importing")),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(space.space2),
                        ) {
                            CircularProgressIndicator(
                                Modifier.size(14.dp),
                                color = atlas.accent,
                                trackColor = atlas.border,
                                strokeWidth = 1.8.dp,
                            )
                            Text(
                                stringResource(R.string.documents_extracting_heading),
                                style = type.label,
                                color = atlas.accent,
                            )
                        }
                        importingDocumentLabels.forEach { label ->
                            Text(
                                label,
                                style = type.mono,
                                color = atlas.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 3.dp),
                            )
                        }
                    }
                }
                if (documentAttachments.isNotEmpty()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space2, vertical = space.space1)
                            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                            .padding(horizontal = space.space3, vertical = space.space2)
                            .testTag(tag("document_attachments")),
                    ) {
                        Text(
                            stringResource(R.string.documents_attached_heading),
                            style = type.label,
                            color = atlas.inkMuted,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        documentAttachments.forEachIndexed { index, doc ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = if (doc.onOpen != null) "${doc.name} ↗" else doc.name,
                                    style = type.mono,
                                    color = atlas.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f)
                                        .then(
                                            if (doc.onOpen != null) {
                                                Modifier.clickable { doc.onOpen.run() }.padding(vertical = 4.dp)
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .testTag(tag("document_attachment_$index")),
                                )
                                TextButton(
                                    onClick = { doc.onRemove.run() },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag(tag("document_remove_$index")),
                                    contentPadding = PaddingValues(horizontal = space.space2, vertical = 2.dp),
                                    colors = StillwaterControls.dangerTextColors(),
                                ) { Text(stringResource(R.string.remove_short), style = type.bodySmall) }
                            }
                        }
                    }
                } else if (importingDocumentLabels.isEmpty() && snapshot.activeDocumentNames.isNotEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space2, vertical = space.space1)
                            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                            .padding(start = space.space3, end = space.space1, top = 2.dp, bottom = 2.dp)
                            .testTag(tag("active_documents_strip")),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier
                                .weight(1f)
                                .clickable {
                                    val first = snapshot.activeDocuments.firstOrNull()
                                    if (first != null) openAttachment.accept(first)
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.documents_active_context_heading) + " ",
                                style = type.label,
                                color = atlas.accent,
                            )
                            Text(
                                snapshot.activeDocumentNames.joinToString(", ") +
                                    if (snapshot.activeDocuments.isNotEmpty()) " ↗" else "",
                                style = type.mono,
                                color = atlas.inkSoft,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        TextButton(
                            onClick = { clearActiveDocuments.run() },
                            modifier = Modifier.testTag(tag("active_documents_clear")),
                            contentPadding = PaddingValues(horizontal = space.space2, vertical = 2.dp),
                            colors = StillwaterControls.dangerTextColors(),
                        ) { Text(stringResource(R.string.remove_short), style = type.bodySmall) }
                    }
                }
                if (pendingImages.isNotEmpty()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space2, vertical = space.space1),
                        verticalArrangement = Arrangement.spacedBy(space.space1),
                    ) {
                        pendingImages.forEachIndexed { index, image ->
                            val bitmap = previewBitmaps[image.path]
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                                    .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                                    .clickable { image.onOpen.run() }
                                    .padding(space.space2)
                                    .then(
                                        if (index == 0) Modifier.testTag(tag("image_attachment"))
                                        else Modifier.testTag(tag("image_attachment_$index")),
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                bitmap?.let { bmp ->
                                    Image(
                                        bmp.asImageBitmap(),
                                        contentDescription = stringResource(R.string.attached_image_preview_cd),
                                        modifier = Modifier
                                            .size(if (pendingImages.size > 1) 44.dp else 56.dp)
                                            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                                            .then(
                                                if (index == 0) Modifier.testTag(tag("image_preview"))
                                                else Modifier.testTag(tag("image_preview_$index")),
                                            ),
                                        contentScale = ContentScale.Crop,
                                    )
                                } ?: if (!previewsLoaded) {
                                    Text(
                                        stringResource(R.string.loading_image_preview),
                                        style = type.bodySmall,
                                        color = atlas.inkMuted,
                                        modifier = Modifier.padding(end = space.space2),
                                    )
                                } else {
                                    Spacer(Modifier.width(0.dp))
                                }
                                Spacer(Modifier.width(space.space3))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = (if (image.label.isNotBlank()) image.label else stringResource(R.string.image_attached)) + " ↗",
                                        style = type.label,
                                        color = atlas.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (image.caption.isNotBlank()) {
                                        Text(
                                            image.caption,
                                            style = type.bodySmall,
                                            color = atlas.inkMuted,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier
                                                .padding(top = 2.dp)
                                                .then(
                                                    if (index == 0) Modifier.testTag(tag("image_size_caption"))
                                                    else Modifier,
                                                ),
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = { image.onRemove.run() },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .then(
                                            if (index == 0) Modifier.testTag(tag("image_remove"))
                                            else Modifier.testTag(tag("image_remove_$index")),
                                        ),
                                    contentPadding = PaddingValues(horizontal = space.space2, vertical = space.space1),
                                    colors = StillwaterControls.dangerTextColors(),
                                ) { Text(stringResource(R.string.image_remove), style = type.bodySmall) }
                            }
                        }
                    }
                } else if (snapshot.activeImages.isNotEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space2, vertical = space.space1)
                            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                            .padding(start = space.space3, end = space.space1, top = 2.dp, bottom = 2.dp)
                            .testTag(tag("active_images_strip")),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier
                                .weight(1f)
                                .clickable { openAttachment.accept(snapshot.activeImages.first()) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.photo_active_context_heading) + " ",
                                style = type.label,
                                color = atlas.accent,
                            )
                            Text(
                                snapshot.activeImages.joinToString(", ") { it.label } + " ↗",
                                style = type.mono,
                                color = atlas.inkSoft,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        TextButton(
                            onClick = { clearActiveImages.run() },
                            modifier = Modifier.testTag(tag("active_images_clear")),
                            contentPadding = PaddingValues(horizontal = space.space2, vertical = 2.dp),
                            colors = StillwaterControls.dangerTextColors(),
                        ) { Text(stringResource(R.string.remove_short), style = type.bodySmall) }
                    }
                }
                audioAttachment?.let { audio ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space2, vertical = space.space1)
                            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                            .padding(start = space.space3, end = space.space1, top = 2.dp, bottom = 2.dp)
                            .testTag(tag("audio_attachment")),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (audio.onOpen != null) "${audio.label} ↗" else audio.label,
                            style = type.label,
                            color = atlas.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .then(
                                    if (audio.onOpen != null) {
                                        Modifier.clickable { audio.onOpen.run() }.padding(vertical = 6.dp)
                                    } else {
                                        Modifier.padding(vertical = 6.dp)
                                    },
                                ),
                        )
                        TextButton(
                            onClick = { audio.onRemove.run() },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag(tag("audio_remove")),
                            contentPadding = PaddingValues(horizontal = space.space2, vertical = 2.dp),
                            colors = StillwaterControls.dangerTextColors(),
                        ) { Text(stringResource(R.string.remove_short), style = type.bodySmall) }
                    }
                }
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

    private fun riskColor(risk: String, atlas: com.notcherry.lfm3pocket.ui.theme.AtlasColors) =
        when {
            risk.contains("confirm", ignoreCase = true) || risk.contains("danger", ignoreCase = true) -> atlas.danger
            risk.contains("caution", ignoreCase = true) || risk.contains("elevated", ignoreCase = true) -> atlas.warn
            else -> atlas.ok
        }
}
