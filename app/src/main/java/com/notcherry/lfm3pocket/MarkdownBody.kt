package com.notcherry.lfm3pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.notcherry.lfm3pocket.ui.theme.StillwaterMono
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Compose renderer for [MarkdownParser] subset (U07).
 * Uses Atlas tokens ([atlasColors] / [atlasTypography]) for crisp Stillwater typography and code blocks.
 */
@Composable
fun MarkdownBody(markdown: String, modifier: Modifier = Modifier) {
    val blocks = remember(markdown) { MarkdownParser.parse(markdown) }
    Column(modifier.fillMaxWidth()) {
        blocks.forEachIndexed { index, block ->
            val top = if (index == 0) 0.dp else 10.dp
            key(index, blockKey(block)) {
                MarkdownBlockItem(block = block, top = top)
            }
        }
    }
}

private fun blockKey(block: MdBlock): String = when (block) {
    is MdBlock.Heading -> "h${block.level}"
    is MdBlock.Paragraph -> "p"
    is MdBlock.BulletList -> "ul"
    is MdBlock.OrderedList -> "ol"
    is MdBlock.CodeFence -> "code:${block.language}"
}

@Composable
private fun MarkdownBlockItem(block: MdBlock, top: Dp) {
    when (block) {
        is MdBlock.Heading -> HeadingBlock(block, top)
        is MdBlock.Paragraph -> ParagraphBlock(block, top)
        is MdBlock.BulletList -> BulletListBlock(block, top)
        is MdBlock.OrderedList -> OrderedListBlock(block, top)
        is MdBlock.CodeFence -> CodeFenceBlock(block, top)
    }
}

@Composable
private fun HeadingBlock(block: MdBlock.Heading, top: Dp) {
    val atlas = MaterialTheme.atlasColors
    val style = when (block.level) {
        1 -> MaterialTheme.typography.headlineSmall
        2 -> MaterialTheme.typography.titleLarge
        else -> MaterialTheme.typography.titleMedium
    }
    val text = remember(block.inlines, atlas.accent, atlas.codeBg, atlas.inkSoft) {
        annotatedInlines(block.inlines, atlas.accent, atlas.codeBg, atlas.inkSoft)
    }
    Text(
        text = text,
        style = style,
        color = atlas.ink,
        modifier = Modifier.padding(top = top),
    )
}

@Composable
private fun ParagraphBlock(block: MdBlock.Paragraph, top: Dp) {
    val atlas = MaterialTheme.atlasColors
    val text = remember(block.inlines, atlas.accent, atlas.codeBg, atlas.inkSoft) {
        annotatedInlines(block.inlines, atlas.accent, atlas.codeBg, atlas.inkSoft)
    }
    Text(
        text = text,
        style = MaterialTheme.atlasTypography.body,
        color = atlas.ink,
        modifier = Modifier.padding(top = top),
    )
}

@Composable
private fun BulletListBlock(block: MdBlock.BulletList, top: Dp) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    Column(
        Modifier.padding(top = top),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        block.items.forEach { item ->
            val itemText = remember(item, atlas.accent, atlas.codeBg, atlas.inkSoft) {
                annotatedInlines(item, atlas.accent, atlas.codeBg, atlas.inkSoft)
            }
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = "•  ",
                    style = type.body,
                    color = atlas.accent,
                )
                Text(
                    text = itemText,
                    style = type.body,
                    color = atlas.ink,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun OrderedListBlock(block: MdBlock.OrderedList, top: Dp) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    Column(
        Modifier.padding(top = top),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        block.items.forEachIndexed { i, item ->
            val itemText = remember(item, atlas.accent, atlas.codeBg, atlas.inkSoft) {
                annotatedInlines(item, atlas.accent, atlas.codeBg, atlas.inkSoft)
            }
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = "${block.startNumber + i}. ",
                    style = type.mono,
                    color = atlas.inkMuted,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Text(
                    text = itemText,
                    style = type.body,
                    color = atlas.ink,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun CodeFenceBlock(block: MdBlock.CodeFence, top: Dp) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val codeScroll = rememberScrollState()
    val hasLanguage = block.language.isNotBlank()
    Column(
        modifier = Modifier
            .padding(top = top)
            .fillMaxWidth()
            .background(atlas.codeBg, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.border, MaterialTheme.shapes.medium),
    ) {
        if (hasLanguage) {
            Text(
                text = block.language,
                style = type.mono.copy(fontSize = 11.sp, lineHeight = 14.sp),
                color = atlas.inkMuted,
                maxLines = 1,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp),
            )
        }
        Text(
            text = block.code,
            color = atlas.inkSoft,
            style = type.mono.copy(
                fontSize = 14.sp,
                lineHeight = 21.sp,
            ),
            softWrap = false,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(codeScroll)
                .padding(
                    start = 14.dp,
                    end = 14.dp,
                    top = if (hasLanguage) 6.dp else 12.dp,
                    bottom = 12.dp,
                ),
        )
    }
}

private fun annotatedInlines(
    inlines: List<MdInline>,
    linkColor: Color,
    codeBg: Color,
    codeTextColor: Color,
) = buildAnnotatedString {
    fun emit(nodes: List<MdInline>) {
        for (node in nodes) {
            when (node) {
                is MdInline.Text -> append(node.value)
                is MdInline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { emit(node.children) }
                is MdInline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { emit(node.children) }
                is MdInline.Code -> withStyle(
                    SpanStyle(
                        fontFamily = StillwaterMono,
                        fontSize = 14.sp,
                        background = codeBg,
                        color = codeTextColor,
                    ),
                ) { append(" ${node.value} ") }
                is MdInline.Link -> {
                    withLink(
                        LinkAnnotation.Url(
                            node.url,
                            TextLinkStyles(
                                style = SpanStyle(
                                    color = linkColor,
                                    textDecoration = TextDecoration.Underline,
                                ),
                            ),
                        ),
                    ) { append(node.text) }
                }
            }
        }
    }
    emit(inlines)
}
