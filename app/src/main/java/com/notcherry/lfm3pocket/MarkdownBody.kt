package com.notcherry.lfm3pocket

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.notcherry.lfm3pocket.ui.theme.AtlasColors
import com.notcherry.lfm3pocket.ui.theme.StillwaterMono
import com.notcherry.lfm3pocket.ui.theme.StillwaterSerif
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Block-based Compose renderer for [MarkdownParser] (U07 rework).
 * Uses Atlas/Stillwater tokens ([atlasColors] / [atlasTypography]) with zero ad-hoc hex colors.
 * Optimized for narrow smartphones, AMOLED dark mode, fontScale up to 2.0, and streaming output.
 */
@Composable
fun MarkdownBody(
    markdown: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    streaming: Boolean = false,
) {
    val blocks = remember(markdown, streaming) {
        MarkdownParser.parse(markdown, streaming = streaming)
    }
    MarkdownBlockColumn(
        blocks = blocks,
        depth = 0,
        compact = compact,
        streaming = streaming,
        modifier = modifier,
    )
}

@Composable
internal fun MarkdownBlockColumn(
    blocks: List<MdBlock>,
    depth: Int,
    compact: Boolean,
    streaming: Boolean,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val imageLabel = stringResource(R.string.md_image_label)
    val renderInlines: (List<MdInline>) -> AnnotatedString = remember(atlas, imageLabel, compact) {
        { inlines -> annotatedInlines(inlines, atlas, imageLabel, compact) }
    }
    val bodyStyle = if (compact) type.bodySmall else type.body
    val bodyColor = if (compact) atlas.inkSoft else atlas.ink

    Column(modifier.fillMaxWidth()) {
        blocks.forEachIndexed { index, block ->
            val top = if (index == 0) 0.dp else blockTopSpacing(blocks[index - 1], block, compact)
            when (block) {
                is MdBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall
                        2 -> if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge
                        3 -> MaterialTheme.typography.titleMedium
                        else -> if (compact) type.bodySmall.copy(fontWeight = FontWeight.SemiBold) else type.body.copy(fontWeight = FontWeight.SemiBold)
                    }
                    Column(Modifier.fillMaxWidth().padding(top = top)) {
                        Text(
                            text = renderInlines(block.inlines),
                            style = style,
                            color = atlas.ink,
                        )
                        if (block.level <= 2 && !compact) {
                            HorizontalDivider(
                                color = atlas.borderSubtle,
                                thickness = 1.dp,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
                is MdBlock.Paragraph -> {
                    Text(
                        text = renderInlines(block.inlines),
                        style = bodyStyle,
                        color = bodyColor,
                        modifier = Modifier.padding(top = top),
                    )
                }
                is MdBlock.BulletList -> {
                    ListBlock(
                        items = block.items,
                        ordered = false,
                        startNumber = 1,
                        depth = depth,
                        compact = compact,
                        streaming = streaming,
                        renderBlocks = { inner, d, c, s -> MarkdownBlockColumn(inner, d, c, s) },
                        modifier = Modifier.padding(top = top),
                    )
                }
                is MdBlock.OrderedList -> {
                    ListBlock(
                        items = block.items,
                        ordered = true,
                        startNumber = block.start,
                        depth = depth,
                        compact = compact,
                        streaming = streaming,
                        renderBlocks = { inner, d, c, s -> MarkdownBlockColumn(inner, d, c, s) },
                        modifier = Modifier.padding(top = top),
                    )
                }
                is MdBlock.CodeFence -> {
                    CodeFenceBlock(
                        language = block.language,
                        code = block.code,
                        closed = block.closed,
                        compact = compact,
                        modifier = Modifier.padding(top = top),
                    )
                }
                is MdBlock.Table -> {
                    TableBlock(
                        table = block,
                        compact = compact,
                        renderInlines = renderInlines,
                        modifier = Modifier.padding(top = top),
                    )
                }
                is MdBlock.BlockQuote -> {
                    QuoteBlock(
                        blocks = block.blocks,
                        depth = depth + 1,
                        compact = compact,
                        streaming = streaming,
                        renderBlocks = { inner, d, c, s -> MarkdownBlockColumn(inner, d, c, s) },
                        modifier = Modifier.padding(top = top),
                    )
                }
                is MdBlock.Callout -> {
                    CalloutBlock(
                        callout = block,
                        depth = depth + 1,
                        compact = compact,
                        streaming = streaming,
                        renderBlocks = { inner, d, c, s -> MarkdownBlockColumn(inner, d, c, s) },
                        modifier = Modifier.padding(top = top),
                    )
                }
                is MdBlock.MathBlock -> {
                    MathBlockView(
                        latex = block.latex,
                        compact = compact,
                        modifier = Modifier.padding(top = top),
                    )
                }
                is MdBlock.HorizontalRule -> {
                    HorizontalDivider(
                        color = atlas.border,
                        thickness = 1.dp,
                        modifier = Modifier.padding(top = top, bottom = if (compact) 2.dp else 4.dp),
                    )
                }
                is MdBlock.Details -> {
                    DetailsBlock(
                        details = block,
                        depth = depth + 1,
                        compact = compact,
                        streaming = streaming,
                        renderInlines = renderInlines,
                        renderBlocks = { inner, d, c, s -> MarkdownBlockColumn(inner, d, c, s) },
                        modifier = Modifier.padding(top = top),
                    )
                }
                is MdBlock.Footnotes -> {
                    FootnotesBlock(
                        definitions = block.definitions,
                        compact = compact,
                        renderInlines = renderInlines,
                        modifier = Modifier.padding(top = top),
                    )
                }
            }
        }
    }
}

private fun blockTopSpacing(prev: MdBlock, current: MdBlock, compact: Boolean): Dp {
    if (prev is MdBlock.Heading) {
        return if (compact) 4.dp else 6.dp
    }
    if (current is MdBlock.Heading) {
        return when (current.level) {
            1 -> if (compact) 12.dp else 18.dp
            2 -> if (compact) 10.dp else 16.dp
            else -> if (compact) 8.dp else 14.dp
        }
    }
    return when (current) {
        is MdBlock.CodeFence, is MdBlock.Table, is MdBlock.MathBlock,
        is MdBlock.Callout, is MdBlock.Details, is MdBlock.HorizontalRule ->
            if (compact) 8.dp else 12.dp
        is MdBlock.BlockQuote -> if (compact) 8.dp else 10.dp
        is MdBlock.Footnotes -> if (compact) 10.dp else 14.dp
        else -> if (compact) 6.dp else 8.dp
    }
}

internal fun annotatedInlines(
    inlines: List<MdInline>,
    atlas: AtlasColors,
    imageLabel: String,
    compact: Boolean = false,
): AnnotatedString = buildAnnotatedString {
    val inlineCodeSize = if (compact) 12.sp else 13.5.sp
    fun emit(nodes: List<MdInline>) {
        for (node in nodes) {
            when (node) {
                is MdInline.Text -> append(node.value)
                is MdInline.LineBreak -> append('\n')
                is MdInline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { emit(node.children) }
                is MdInline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { emit(node.children) }
                is MdInline.BoldItalic -> withStyle(
                    SpanStyle(fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic),
                ) { emit(node.children) }
                is MdInline.Strikethrough -> withStyle(
                    SpanStyle(textDecoration = TextDecoration.LineThrough, color = atlas.inkMuted),
                ) { emit(node.children) }
                is MdInline.Underline -> withStyle(
                    SpanStyle(textDecoration = TextDecoration.Underline),
                ) { emit(node.children) }
                is MdInline.Highlight -> withStyle(
                    SpanStyle(background = atlas.accent.copy(alpha = 0.22f), color = atlas.ink),
                ) { emit(node.children) }
                is MdInline.Superscript -> withStyle(
                    SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 11.sp),
                ) { append(node.text) }
                is MdInline.Subscript -> withStyle(
                    SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 11.sp),
                ) { append(node.text) }
                is MdInline.Kbd -> withStyle(
                    SpanStyle(
                        fontFamily = StillwaterMono,
                        fontSize = inlineCodeSize,
                        background = atlas.surfaceOverlay,
                        color = atlas.ink,
                        fontWeight = FontWeight.Medium,
                    ),
                ) { append(node.label) }
                is MdInline.Code -> withStyle(
                    SpanStyle(
                        fontFamily = StillwaterMono,
                        fontSize = inlineCodeSize,
                        background = atlas.inlineCodeBg,
                        color = atlas.inkSoft,
                    ),
                ) { append(node.value) }
                is MdInline.Math -> {
                    val runs = MathFormatter.formatInlineRuns(node.latex)
                    for (run in runs) {
                        val shift = when (run.script) {
                            MathScriptKind.SUPER -> BaselineShift.Superscript
                            MathScriptKind.SUB -> BaselineShift.Subscript
                            MathScriptKind.NORMAL -> null
                        }
                        val size = if (run.script == MathScriptKind.NORMAL) {
                            if (compact) 13.sp else 15.sp
                        } else {
                            11.sp
                        }
                        withStyle(
                            SpanStyle(
                                fontFamily = if (run.italic) StillwaterSerif else StillwaterMono,
                                fontStyle = if (run.italic) FontStyle.Italic else FontStyle.Normal,
                                fontWeight = if (run.bold) FontWeight.Bold else FontWeight.Normal,
                                baselineShift = shift,
                                fontSize = size,
                                color = atlas.ink,
                            ),
                        ) { append(run.text) }
                    }
                }
                is MdInline.Link -> {
                    val safeUrl = MarkdownParser.sanitizeUrl(node.url)
                    if (safeUrl != null) {
                        withLink(
                            LinkAnnotation.Url(
                                safeUrl,
                                TextLinkStyles(
                                    style = SpanStyle(
                                        color = atlas.accent,
                                        textDecoration = TextDecoration.Underline,
                                    ),
                                ),
                            ),
                        ) { emit(node.labelInlines) }
                    } else {
                        emit(node.labelInlines)
                    }
                }
                is MdInline.Image -> {
                    val label = if (node.alt.isNotBlank()) "[$imageLabel: ${node.alt}]" else "[$imageLabel]"
                    val safeUrl = MarkdownParser.sanitizeUrl(node.url)
                    if (safeUrl != null) {
                        withLink(
                            LinkAnnotation.Url(
                                safeUrl,
                                TextLinkStyles(
                                    style = SpanStyle(
                                        color = atlas.accent,
                                        background = atlas.surfaceRaised,
                                        fontFamily = StillwaterMono,
                                        fontSize = inlineCodeSize,
                                    ),
                                ),
                            ),
                        ) { append(label) }
                    } else {
                        withStyle(
                            SpanStyle(
                                color = atlas.inkMuted,
                                background = atlas.surfaceRaised,
                                fontFamily = StillwaterMono,
                                fontSize = inlineCodeSize,
                            ),
                        ) { append(label) }
                    }
                }
                is MdInline.FootnoteRef -> withStyle(
                    SpanStyle(
                        baselineShift = BaselineShift.Superscript,
                        fontSize = 11.sp,
                        color = atlas.accent,
                        fontFamily = StillwaterMono,
                    ),
                ) { append("[${node.id}]") }
            }
        }
    }
    emit(inlines)
}
