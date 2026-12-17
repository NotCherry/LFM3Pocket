package com.notcherry.lfm3pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Citation cards under a grounded answer: verbatim quote + source
 * (note path/heading or PDF file/page). Tap expands the full quote
 * preview; the gate already verified the quote against the retrieved
 * fragment before the answer was shown.
 */
@Composable
fun CitationCards(
    citations: List<Pair<String, String>>,
    packageName: String,
    modifier: Modifier = Modifier,
) {
    val space = MaterialTheme.atlasSpacing
    Column(modifier.fillMaxWidth()) {
        citations.forEach { (label, quote) ->
            CitationCard(label, quote, packageName)
            Spacer(Modifier.height(space.space2))
        }
    }
}

@Composable
private fun CitationCard(label: String, quote: String, packageName: String) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    var expanded by remember(label, quote) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(atlas.surfaceRaised, MaterialTheme.shapes.small)
            .border(1.dp, atlas.accent.copy(alpha = 0.6f), MaterialTheme.shapes.small)
            .clickable { expanded = !expanded }
            .padding(horizontal = space.space3, vertical = space.space2)
            .testTag("$packageName:id/citation_card"),
    ) {
        Text(
            text = stringResource(R.string.citation_source, label),
            style = type.label,
            color = atlas.accent,
            maxLines = if (expanded) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "“$quote”",
            style = type.bodySmall,
            color = atlas.ink,
            maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
