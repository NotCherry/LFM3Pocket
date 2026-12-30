package com.notcherry.lfm3pocket

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import java.util.function.Consumer

/**
 * Status/attachment strips above the composer, extracted from [ChatPanel]
 * (batch 49 split); body verbatim, state passed in by the host.
 */
@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList", "MaxLineLength")
@Composable
internal fun ChatPanelStrips(
    snapshot: ChatSnapshot,
    modelReadyState: Boolean,
    modelLoadingState: Boolean,
    selectedModelName: String,
    importingDocumentLabels: List<String>,
    documentAttachments: List<ChatPanel.DocumentAttachment>,
    pendingImages: List<ChatPanel.ImageItem>,
    previewBitmaps: Map<String, Bitmap?>,
    previewsLoaded: Boolean,
    audioAttachment: ChatPanel.AudioAttachment?,
    tag: (String) -> String,
    openAttachment: Consumer<ChatSnapshot.AttachmentRef>,
    clearActiveDocuments: Runnable,
    clearActiveImages: Runnable,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    if (modelLoadingState && !modelReadyState && snapshot.turns.isNotEmpty()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = space.space1)
                .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                .padding(horizontal = space.space3, vertical = space.space2)
                .testTag(tag("chat_model_loading_banner")),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.space2),
            ) {
                CircularProgressIndicator(
                    Modifier.size(14.dp),
                    color = atlas.inkMuted,
                    trackColor = atlas.border,
                    strokeWidth = 1.8.dp,
                )
                Text(
                    stringResource(R.string.chat_empty_loading_model_title),
                    style = type.label,
                    color = atlas.inkSoft,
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
                .padding(vertical = space.space1)
                .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                .padding(horizontal = space.space3, vertical = space.space2)
                .testTag(tag("document_importing")),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.space2),
            ) {
                CircularProgressIndicator(
                    Modifier.size(14.dp),
                    color = atlas.inkMuted,
                    trackColor = atlas.border,
                    strokeWidth = 1.8.dp,
                )
                Text(
                    stringResource(R.string.documents_extracting_heading),
                    style = type.label,
                    color = atlas.inkSoft,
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
                .padding(vertical = space.space1)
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
                .padding(vertical = space.space1)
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
                    color = atlas.inkSoft,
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
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag(tag("active_documents_clear")),
                contentPadding = PaddingValues(horizontal = space.space2, vertical = 2.dp),
                colors = StillwaterControls.dangerTextColors(),
            ) { Text(stringResource(R.string.remove_short), style = type.bodySmall) }
        }
    }
    if (pendingImages.isNotEmpty()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = space.space1),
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
                        val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                        Image(
                            imageBitmap,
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
                .padding(vertical = space.space1)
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
                    color = atlas.inkSoft,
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
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag(tag("active_images_clear")),
                contentPadding = PaddingValues(horizontal = space.space2, vertical = 2.dp),
                colors = StillwaterControls.dangerTextColors(),
            ) { Text(stringResource(R.string.remove_short), style = type.bodySmall) }
        }
    }
    audioAttachment?.let { audio ->
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = space.space1)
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
}
