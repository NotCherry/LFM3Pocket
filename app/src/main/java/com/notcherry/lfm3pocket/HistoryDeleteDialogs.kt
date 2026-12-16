package com.notcherry.lfm3pocket

import androidx.compose.foundation.border
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun HistoryDeleteDialogs(
    packageName: String,
    deleteTarget: Pair<String, String>?,
    confirmDeleteAll: Boolean,
    onDismissDelete: () -> Unit,
    onConfirmDelete: (String) -> Unit,
    onDismissDeleteAll: () -> Unit,
    onConfirmDeleteAll: () -> Unit,
) {
    val tag = { name: String -> "$packageName:id/$name" }
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { onDismissDelete() },
            modifier = Modifier
                .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                .semantics { testTagsAsResourceId = true },
            shape = MaterialTheme.shapes.medium,
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.history_delete_one_title), style = type.headline, color = atlas.ink) },
            text = {
                Text(
                    stringResource(R.string.history_delete_one_body, target.second),
                    style = type.body,
                    color = atlas.inkSoft,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onConfirmDelete(target.first)
                    },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.testTag(tag("history_confirm_delete")),
                    colors = StillwaterControls.dangerTextColors(),
                ) { Text(stringResource(R.string.history_delete)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { onDismissDelete() },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.testTag(tag("history_cancel_delete")),
                    colors = StillwaterControls.textButtonColors(),
                ) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { onDismissDeleteAll() },
            modifier = Modifier
                .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                .semantics { testTagsAsResourceId = true },
            shape = MaterialTheme.shapes.medium,
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.history_delete_all_title), style = type.headline, color = atlas.ink) },
            text = {
                Text(
                    stringResource(R.string.history_delete_all_body),
                    style = type.body,
                    color = atlas.inkSoft,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onConfirmDeleteAll()
                    },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.testTag(tag("history_confirm_delete_all")),
                    colors = StillwaterControls.dangerTextColors(),
                ) { Text(stringResource(R.string.history_delete_all_confirm)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { onDismissDeleteAll() },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.testTag(tag("history_cancel_delete_all")),
                    colors = StillwaterControls.textButtonColors(),
                ) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
