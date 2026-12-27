@file:Suppress("CyclomaticComplexMethod", "LongMethod", "MaxLineLength") // Exhaustive AST node & inline dispatch.

package com.notcherry.lfm3pocket

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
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
 * Preserves origin/main zero-jitter streaming keys (`key(index, blockKey)`).
 */
@Composable
fun MarkdownBody(
    markdown: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    streaming: Boolean = false,
) {
    val blocks =
        remember(markdown, streaming) {
            MarkdownParser.parse(markdown, streaming = streaming)
        }
    MarkdownBlockColumn(
        blocks = blocks,
        ctx = MdRenderCtx(depth = 0, compact = compact, streaming = streaming),
        modifier = modifier,
    )
}

@Composable
internal fun MarkdownBlockColumn(
    blocks: List<MdBlock>,
    ctx: MdRenderCtx,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val imageLabel = stringResource(R.string.md_image_label)
    val renderInlines: (List<MdInline>) -> AnnotatedString =
        remember(atlas, imageLabel, ctx.compact) {
            { inlines -> annotatedInlines(inlines, atlas, imageLabel, ctx.compact) }
        }
    Column(modifier.fillMaxWidth()) {
        blocks.forEachIndexed { index, block ->
            val top = if (index == 0) 0.dp else blockTopSpacing(blocks[index - 1], block, ctx.compact)
            key(index, blockKey(block)) {
                MarkdownBlockItem(block = block, top = top, ctx = ctx, renderInlines = renderInlines)
            }
        }
    }
}

private fun blockKey(block: MdBlock): String =
    when (block) {
        is MdBlock.Heading -> "h${block.level}"
        is MdBlock.Paragraph -> "p"
        is MdBlock.BulletList -> "ul"
        is MdBlock.OrderedList -> "ol:${block.startNumber}"
        is MdBlock.CodeFence -> "code:${block.language}"
        is MdBlock.Table -> "tbl"
        is MdBlock.BlockQuote -> "bq"
        is MdBlock.Callout -> "co:${block.kind.name}"
        is MdBlock.MathBlock -> "math"
        is MdBlock.HorizontalRule -> "hr"
        is MdBlock.Details -> "det"
        is MdBlock.Footnotes -> "fn"
    }

@Composable
private fun MarkdownBlockItem(
    block: MdBlock,
    top: Dp,
    ctx: MdRenderCtx,
    renderInlines: (List<MdInline>) -> AnnotatedString,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val mod = Modifier.padding(top = top)
    val renderChild: @Composable (List<MdBlock>, MdRenderCtx) -> Unit = { inner, childCtx ->
        MarkdownBlockColumn(blocks = inner, ctx = childCtx)
    }
    when (block) {
        is MdBlock.Heading -> HeadingBlockView(block, ctx.compact, renderInlines, mod)
        is MdBlock.Paragraph ->
            Text(
                text = remember(block.inlines, renderInlines) { renderInlines(block.inlines) },
                style = if (ctx.compact) type.bodySmall else type.body,
                color = if (ctx.compact) atlas.inkSoft else atlas.ink,
                modifier = mod,
            )
        is MdBlock.BulletList ->
            ListBlock(
                block.items,
                ordered = false,
                startNumber = 1,
                ctx = ctx,
                renderBlocks = renderChild,
                modifier = mod,
            )
        is MdBlock.OrderedList ->
            ListBlock(
                block.items,
                ordered = true,
                startNumber = block.startNumber,
                ctx = ctx,
                renderBlocks = renderChild,
                modifier = mod,
            )
        is MdBlock.CodeFence -> CodeFenceBlock(block.language, block.code, block.closed, ctx.compact, mod)
        is MdBlock.Table -> TableBlock(block, ctx.compact, renderInlines, mod)
        is MdBlock.BlockQuote -> QuoteBlock(block.blocks, ctx.copy(depth = ctx.depth + 1), renderChild, mod)
        is MdBlock.Callout -> CalloutBlock(block, ctx.copy(depth = ctx.depth + 1), renderChild, mod)
        is MdBlock.MathBlock -> MathBlockView(block.latex, ctx.compact, mod)
        is MdBlock.HorizontalRule ->
            HorizontalDivider(
                color = atlas.border,
                thickness = 1.dp,
                modifier = mod.padding(bottom = if (ctx.compact) 2.dp else 4.dp),
            )
        is MdBlock.Details -> DetailsBlock(block, ctx.copy(depth = ctx.depth + 1), renderInlines, renderChild, mod)
        is MdBlock.Footnotes -> FootnotesBlock(block.definitions, ctx.compact, renderInlines, mod)
    }
}

@Composable
private fun HeadingBlockView(
    block: MdBlock.Heading,
    compact: Boolean,
    renderInlines: (List<MdInline>) -> AnnotatedString,
    modifier: Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val style =
        when (block.level) {
            1 -> if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall
            2 -> if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge
            3 -> MaterialTheme.typography.titleMedium
            else -> (if (compact) type.bodySmall else type.body).copy(fontWeight = FontWeight.SemiBold)
        }
    Column(modifier.fillMaxWidth()) {
        Text(text = remember(block.inlines, renderInlines) { renderInlines(block.inlines) }, style = style, color = atlas.ink)
        if (block.level <= 2 && !compact) {
            HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

private fun blockTopSpacing(
    prev: MdBlock,
    current: MdBlock,
    compact: Boolean,
): Dp = when {
    prev is MdBlock.Heading -> if (compact) 4.dp else 6.dp
    current is MdBlock.Heading -> when (current.level) {
        1 -> if (compact) 12.dp else 18.dp
        2 -> if (compact) 10.dp else 16.dp
        else -> if (compact) 8.dp else 14.dp
    }
    else -> when (current) {
        is MdBlock.CodeFence, is MdBlock.Table, is MdBlock.MathBlock,
        is MdBlock.Callout, is MdBlock.Details, is MdBlock.HorizontalRule,
        -> if (compact) 8.dp else 12.dp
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
): AnnotatedString =
    buildAnnotatedString {
        InlineEmitter(this, atlas, imageLabel, compact).emit(inlines)
    }

private class InlineEmitter(
    private val builder: AnnotatedString.Builder,
    private val atlas: AtlasColors,
    private val imageLabel: String,
    private val compact: Boolean,
) {
    private val codeSize = if (compact) 12.sp else 13.5.sp

    fun emit(nodes: List<MdInline>) {
        for (node in nodes) emitNode(node)
    }

    private fun emitNode(node: MdInline) {
        when (node) {
            is MdInline.Text -> builder.append(node.value)
            is MdInline.LineBreak -> builder.append('\n')
            is MdInline.Bold -> builder.withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { emit(node.children) }
            is MdInline.Italic -> builder.withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { emit(node.children) }
            is MdInline.BoldItalic ->
                builder.withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic)) {
                    emit(node.children)
                }
            is MdInline.Strikethrough ->
                builder.withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = atlas.inkMuted)) {
                    emit(node.children)
                }
            is MdInline.Underline -> builder.withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { emit(node.children) }
            is MdInline.Highlight ->
                builder.withStyle(SpanStyle(background = atlas.accent.copy(alpha = 0.22f), color = atlas.ink)) {
                    emit(node.children)
                }
            is MdInline.Superscript ->
                builder.withStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 11.sp)) {
                    builder.append(node.text)
                }
            is MdInline.Subscript ->
                builder.withStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 11.sp)) {
                    builder.append(node.text)
                }
            is MdInline.Kbd ->
                builder.withStyle(
                    SpanStyle(
                        fontFamily = StillwaterMono,
                        fontSize = codeSize,
                        background = atlas.surfaceOverlay,
                        color = atlas.ink,
                        fontWeight = FontWeight.Medium,
                    ),
                ) {
                    builder.append(node.label)
                }
            is MdInline.Code ->
                builder.withStyle(
                    SpanStyle(fontFamily = StillwaterMono, fontSize = codeSize, background = atlas.inlineCodeBg, color = atlas.inkSoft),
                ) {
                    builder.append(node.value)
                }
            is MdInline.Math -> emitMath(node.latex)
            is MdInline.Link -> emitLink(node)
            is MdInline.Image -> emitImage(node)
            is MdInline.FootnoteRef ->
                builder.withStyle(
                    SpanStyle(
                        baselineShift = BaselineShift.Superscript,
                        fontSize = 11.sp,
                        color = atlas.accent,
                        fontFamily = StillwaterMono,
                    ),
                ) {
                    builder.append("[${node.id}]")
                }
        }
    }

    private fun emitMath(latex: String) {
        for (run in MathFormatter.formatInlineRuns(latex)) {
            val shift =
                when (run.script) {
                    MathScriptKind.SUPER -> BaselineShift.Superscript
                    MathScriptKind.SUB -> BaselineShift.Subscript
                    MathScriptKind.NORMAL -> null
                }
            val size = if (run.script == MathScriptKind.NORMAL) (if (compact) 13.sp else 15.sp) else 11.sp
            builder.withStyle(
                SpanStyle(
                    fontFamily = if (run.italic) StillwaterSerif else StillwaterMono,
                    fontStyle = if (run.italic) FontStyle.Italic else FontStyle.Normal,
                    fontWeight = if (run.bold) FontWeight.Bold else FontWeight.Normal,
                    baselineShift = shift,
                    fontSize = size,
                    color = atlas.ink,
                ),
            ) { builder.append(run.text) }
        }
    }

    private fun emitLink(node: MdInline.Link) {
        val safeUrl = MarkdownParser.sanitizeUrl(node.url)
        if (safeUrl != null) {
            builder.withLink(
                LinkAnnotation.Url(
                    safeUrl,
                    TextLinkStyles(style = SpanStyle(color = atlas.accent, textDecoration = TextDecoration.Underline)),
                ),
            ) { emit(node.labelInlines) }
        } else {
            emit(node.labelInlines)
        }
    }

    private fun emitImage(node: MdInline.Image) {
        val label = if (node.alt.isNotBlank()) "[$imageLabel: ${node.alt}]" else "[$imageLabel]"
        val safeUrl = MarkdownParser.sanitizeUrl(node.url)
        val style =
            SpanStyle(
                color = if (safeUrl != null) atlas.accent else atlas.inkMuted,
                background = atlas.surfaceRaised,
                fontFamily = StillwaterMono,
                fontSize = codeSize,
            )
        if (safeUrl != null) {
            builder.withLink(LinkAnnotation.Url(safeUrl, TextLinkStyles(style = style))) { builder.append(label) }
        } else {
            builder.withStyle(style) { builder.append(label) }
        }
    }
}
