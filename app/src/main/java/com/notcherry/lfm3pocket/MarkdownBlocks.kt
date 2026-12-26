package com.notcherry.lfm3pocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.notcherry.lfm3pocket.ui.theme.AtlasColors
import com.notcherry.lfm3pocket.ui.theme.StillwaterMono
import com.notcherry.lfm3pocket.ui.theme.StillwaterSerif
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import kotlinx.coroutines.delay

private const val CODE_COLLAPSE_THRESHOLD = 30
private const val CODE_PREVIEW_LINES = 24
private const val COPY_FEEDBACK_MS = 1800L

internal fun copyTextToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

internal fun highlightCodeToAnnotatedString(
    code: String,
    language: String,
    atlas: AtlasColors,
): AnnotatedString = buildAnnotatedString {
    append(code)
    val spans = CodeSyntaxHighlighter.tokenize(code, language)
    for (span in spans) {
        val style = when (span.kind) {
            SyntaxTokenKind.PLAIN -> null
            SyntaxTokenKind.KEYWORD -> SpanStyle(color = atlas.codeKeyword, fontWeight = FontWeight.Medium)
            SyntaxTokenKind.STRING -> SpanStyle(color = atlas.codeString)
            SyntaxTokenKind.NUMBER -> SpanStyle(color = atlas.codeNumber)
            SyntaxTokenKind.COMMENT -> SpanStyle(color = atlas.codeComment, fontStyle = FontStyle.Italic)
            SyntaxTokenKind.TYPE -> SpanStyle(color = atlas.codeType)
            SyntaxTokenKind.FUNCTION -> SpanStyle(color = atlas.codeFunction)
            SyntaxTokenKind.ANNOTATION -> SpanStyle(color = atlas.codeAnnotation)
            SyntaxTokenKind.DIFF_ADD -> SpanStyle(color = atlas.ok)
            SyntaxTokenKind.DIFF_REMOVE -> SpanStyle(color = atlas.danger)
            SyntaxTokenKind.DIFF_HUNK -> SpanStyle(color = atlas.accent, fontWeight = FontWeight.Medium)
        }
        if (style != null) {
            addStyle(style, span.start, span.end)
        }
    }
}

@Composable
internal fun CopyActionText(
    textToCopy: String,
    clipLabel: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPY_FEEDBACK_MS)
            copied = false
        }
    }
    Text(
        text = if (copied) stringResource(R.string.md_copied) else stringResource(R.string.copy),
        style = type.label,
        color = if (copied) atlas.ok else atlas.accent,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clickable {
                copyTextToClipboard(context, clipLabel, textToCopy)
                copied = true
            }
            .padding(horizontal = 8.dp, vertical = 6.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CodeFenceBlock(
    language: String,
    code: String,
    closed: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val normLang = remember(language) { CodeSyntaxHighlighter.normalizeLanguage(language) }
    val displayLang = normLang.ifBlank { stringResource(R.string.md_code_plain) }
    val displayCode = remember(code) { CodeSyntaxHighlighter.normalizeTabs(code, spacesPerTab = 2) }
    val allLines = remember(displayCode) {
        if (displayCode.isEmpty()) listOf("") else displayCode.split('\n')
    }
    val canCollapse = closed && allLines.size > CODE_COLLAPSE_THRESHOLD
    var expanded by remember(code) { mutableStateOf(false) }
    var wrapped by remember { mutableStateOf(false) }
    val visibleLines = if (canCollapse && !expanded) allLines.take(CODE_PREVIEW_LINES) else allLines
    val visibleCode = remember(visibleLines, canCollapse, expanded) {
        if (canCollapse && !expanded) visibleLines.joinToString("\n") else displayCode
    }
    val isDiff = normLang == "Diff"
    val highlighted = remember(visibleCode, normLang, atlas, isDiff) {
        if (isDiff) AnnotatedString(visibleCode) else highlightCodeToAnnotatedString(visibleCode, normLang, atlas)
    }
    val codeSize = if (compact) 12.sp else 13.sp
    val codeLineHeight = if (compact) 18.sp else 20.sp
    val codeStyle = type.mono.copy(fontSize = codeSize, lineHeight = codeLineHeight)
    val showLineNumbers = !wrapped && visibleLines.size >= 3
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val hScroll = rememberScrollState()

    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(atlas.codeBg, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.border, MaterialTheme.shapes.medium),
    ) {
        // Header bar inside DisableSelection so Copy/Wrap never interfere with text selection.
        DisableSelection {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(atlas.codeHeaderBg)
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = displayLang,
                    style = type.label,
                    color = atlas.inkMuted,
                    modifier = Modifier.padding(end = 8.dp, top = 8.dp, bottom = 4.dp),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (wrapped) stringResource(R.string.md_nowrap) else stringResource(R.string.md_wrap),
                        style = type.label,
                        color = atlas.inkSoft,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clickable { wrapped = !wrapped }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    CopyActionText(
                        textToCopy = code,
                        clipLabel = displayLang,
                    )
                }
            }
            HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        }

        // Body: line-by-line tinting for Diff, single Text for all other languages for speed & selection.
        if (isDiff) {
            DiffCodeBody(
                lines = visibleLines,
                codeStyle = codeStyle,
                wrapped = wrapped,
                showLineNumbers = showLineNumbers,
                atlas = atlas,
            )
        } else {
            val contentModifier = if (wrapped) {
                Modifier.fillMaxWidth()
            } else {
                Modifier.horizontalScroll(hScroll)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (showLineNumbers) {
                    DisableSelection {
                        val lineCountStr = remember(visibleLines.size) {
                            (1..visibleLines.size).joinToString("\n")
                        }
                        val digits = visibleLines.size.toString().length
                        val gutterWidth = ((digits * 9 + 10) * fontScale).dp
                        Text(
                            text = lineCountStr,
                            style = codeStyle,
                            color = atlas.codeGutter,
                            textAlign = TextAlign.End,
                            modifier = Modifier
                                .widthIn(min = gutterWidth)
                                .padding(end = 10.dp),
                        )
                    }
                }
                Box(modifier = if (wrapped) Modifier.weight(1f) else Modifier.weight(1f).then(contentModifier)) {
                    Text(
                        text = highlighted,
                        style = codeStyle,
                        color = atlas.inkSoft,
                        softWrap = wrapped,
                    )
                }
            }
        }

        if (canCollapse) {
            DisableSelection {
                HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(atlas.codeHeaderBg)
                        .minimumInteractiveComponentSize()
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (expanded) {
                            stringResource(R.string.md_collapse_lines)
                        } else {
                            stringResource(R.string.md_expand_lines, allLines.size)
                        },
                        style = type.label,
                        color = atlas.accent,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiffCodeBody(
    lines: List<String>,
    codeStyle: androidx.compose.ui.text.TextStyle,
    wrapped: Boolean,
    showLineNumbers: Boolean,
    atlas: AtlasColors,
) {
    val hScroll = rememberScrollState()
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val digits = lines.size.toString().length
    val gutterWidth = ((digits * 9 + 10) * fontScale).dp
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val innerMod = if (wrapped) {
            Modifier.fillMaxWidth()
        } else {
            Modifier
                .horizontalScroll(hScroll)
                .width(IntrinsicSize.Max)
                .widthIn(min = maxWidth)
        }
        Column(
            modifier = innerMod.padding(vertical = 8.dp),
        ) {
            lines.forEachIndexed { idx, line ->
                val bg = when {
                    line.startsWith("+++") || line.startsWith("---") || line.startsWith("@@") -> Color.Transparent
                    line.startsWith("+") -> atlas.codeDiffAddBg
                    line.startsWith("-") -> atlas.codeDiffRemoveBg
                    else -> Color.Transparent
                }
                val fg = when {
                    line.startsWith("@@") -> atlas.accent
                    line.startsWith("+++") || line.startsWith("---") || line.startsWith("diff ") || line.startsWith("index ") -> atlas.codeAnnotation
                    line.startsWith("+") -> atlas.ok
                    line.startsWith("-") -> atlas.danger
                    else -> atlas.inkSoft
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(bg)
                        .padding(horizontal = 12.dp, vertical = 1.dp),
                ) {
                    if (showLineNumbers) {
                        DisableSelection {
                            Text(
                                text = (idx + 1).toString(),
                                style = codeStyle,
                                color = atlas.codeGutter,
                                textAlign = TextAlign.End,
                                modifier = Modifier
                                    .widthIn(min = gutterWidth)
                                    .padding(end = 10.dp),
                            )
                        }
                    }
                    Text(
                        text = line.ifEmpty { " " },
                        style = codeStyle,
                        color = fg,
                        softWrap = wrapped,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TableBlock(
    table: MdBlock.Table,
    compact: Boolean,
    renderInlines: (List<MdInline>) -> AnnotatedString,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val colCount = table.headers.size
    if (colCount == 0) return
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val colWidths: List<Dp> = remember(table, fontScale) {
        List(colCount) { c ->
            var maxLen = MarkdownParser.inlinesPlain(table.headers[c]).length
            for (row in table.rows) {
                if (c < row.size) {
                    maxLen = maxOf(maxLen, MarkdownParser.inlinesPlain(row[c]).length)
                }
            }
            ((maxLen * 8 + 24) * fontScale).coerceIn(72f * fontScale, 240f * fontScale).dp
        }
    }
    val tsv = remember(table) {
        buildString {
            append(table.headers.joinToString("\t") { MarkdownParser.inlinesPlain(it) })
            for (row in table.rows) {
                append('\n')
                append(row.joinToString("\t") { MarkdownParser.inlinesPlain(it) })
            }
        }
    }
    val cellStyle = if (compact) type.bodySmall else type.bodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp)
    val hScroll = rememberScrollState()

    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(atlas.surface, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.border, MaterialTheme.shapes.medium),
    ) {
        DisableSelection {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(atlas.tableHeaderBg)
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(R.string.md_table_label),
                    style = type.label,
                    color = atlas.inkMuted,
                    modifier = Modifier.padding(end = 8.dp, top = 12.dp, bottom = 12.dp),
                )
                CopyActionText(
                    textToCopy = tsv,
                    clipLabel = stringResource(R.string.md_table_label),
                )
            }
            HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val rawTotal = colWidths.fold(0.dp) { acc, w -> acc + w }
            val effectiveColWidths = if (rawTotal < maxWidth && rawTotal > 0.dp) {
                val extra = maxWidth - rawTotal
                val perCol = extra / colCount
                colWidths.map { it + perCol }
            } else {
                colWidths
            }
            val totalTableWidth = effectiveColWidths.fold(0.dp) { acc, w -> acc + w }.coerceAtLeast(maxWidth)
            Box(modifier = Modifier.fillMaxWidth().horizontalScroll(hScroll)) {
                Column(modifier = Modifier.width(totalTableWidth)) {
                    // Header row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(atlas.tableHeaderBg)
                            .padding(vertical = 8.dp),
                    ) {
                        table.headers.forEachIndexed { c, cell ->
                            val align = tableAlignToTextAlign(table.alignments.getOrElse(c) { TableAlign.LEFT })
                            Text(
                                text = renderInlines(cell),
                                style = cellStyle.copy(fontWeight = FontWeight.SemiBold),
                                color = atlas.ink,
                                textAlign = align,
                                modifier = Modifier
                                    .width(effectiveColWidths[c])
                                    .padding(horizontal = 10.dp),
                            )
                        }
                    }
                    HorizontalDivider(color = atlas.borderStrong, thickness = 1.dp)
                    table.rows.forEachIndexed { r, row ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (r % 2 == 1) atlas.tableStripeBg else Color.Transparent)
                                .padding(vertical = 8.dp),
                        ) {
                            for (c in 0 until colCount) {
                                val cell = row.getOrElse(c) { emptyList() }
                                val align = tableAlignToTextAlign(table.alignments.getOrElse(c) { TableAlign.LEFT })
                                Text(
                                    text = renderInlines(cell),
                                    style = cellStyle,
                                    color = atlas.inkSoft,
                                    textAlign = align,
                                    modifier = Modifier
                                        .width(effectiveColWidths[c])
                                        .padding(horizontal = 10.dp),
                                )
                            }
                        }
                        if (r < table.rows.lastIndex) {
                            HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
                        }
                    }
                }
            }
        }
    }
}

private fun tableAlignToTextAlign(align: TableAlign): TextAlign = when (align) {
    TableAlign.LEFT -> TextAlign.Start
    TableAlign.CENTER -> TextAlign.Center
    TableAlign.RIGHT -> TextAlign.End
}

@Composable
internal fun QuoteBlock(
    blocks: List<MdBlock>,
    depth: Int,
    compact: Boolean,
    streaming: Boolean,
    renderBlocks: @Composable (List<MdBlock>, Int, Boolean, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val barColor = atlas.accentMuted
    Box(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(atlas.quoteBg)
            .drawBehind {
                drawLine(
                    color = barColor,
                    start = Offset(1.5.dp.toPx(), 0f),
                    end = Offset(1.5.dp.toPx(), size.height),
                    strokeWidth = 3.dp.toPx(),
                )
            }
            .padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
    ) {
        renderBlocks(blocks, depth, compact, streaming)
    }
}

@Composable
internal fun CalloutBlock(
    callout: MdBlock.Callout,
    depth: Int,
    compact: Boolean,
    streaming: Boolean,
    renderBlocks: @Composable (List<MdBlock>, Int, Boolean, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val (accentColor, defaultTitleRes) = when (callout.kind) {
        CalloutKind.NOTE -> atlas.calloutNote to R.string.md_callout_note
        CalloutKind.TIP -> atlas.ok to R.string.md_callout_tip
        CalloutKind.IMPORTANT -> atlas.calloutImportant to R.string.md_callout_important
        CalloutKind.WARNING -> atlas.warn to R.string.md_callout_warning
        CalloutKind.CAUTION -> atlas.danger to R.string.md_callout_caution
    }
    val heading = callout.title ?: stringResource(defaultTitleRes)
    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(atlas.quoteBg)
            .border(1.dp, atlas.borderSubtle, MaterialTheme.shapes.small)
            .drawBehind {
                drawLine(
                    color = accentColor,
                    start = Offset(1.5.dp.toPx(), 0f),
                    end = Offset(1.5.dp.toPx(), size.height),
                    strokeWidth = 3.dp.toPx(),
                )
            }
            .padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Text(
            text = heading,
            style = type.label,
            color = accentColor,
        )
        if (callout.blocks.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            renderBlocks(callout.blocks, depth, compact, streaming)
        }
    }
}

@Composable
internal fun DetailsBlock(
    details: MdBlock.Details,
    depth: Int,
    compact: Boolean,
    streaming: Boolean,
    renderInlines: (List<MdInline>) -> AnnotatedString,
    renderBlocks: @Composable (List<MdBlock>, Int, Boolean, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    var expanded by remember { mutableStateOf(false) }
    val summaryText = remember(details.summary) {
        if (details.summary.isEmpty()) null else renderInlines(details.summary)
    }
    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.border, MaterialTheme.shapes.medium),
    ) {
        DisableSelection {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (expanded) "▾ " else "▸ ",
                    style = type.bodySmall,
                    color = atlas.accent,
                )
                if (summaryText != null) {
                    Text(
                        text = summaryText,
                        style = if (compact) type.bodySmall else type.body,
                        color = atlas.ink,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Text(
                        text = stringResource(R.string.md_details_default),
                        style = if (compact) type.bodySmall else type.body,
                        color = atlas.ink,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            ) {
                HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp, modifier = Modifier.padding(bottom = 8.dp))
                renderBlocks(details.blocks, depth, compact, streaming)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MathBlockView(
    latex: String,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val nodes = remember(latex) { MathFormatter.parseTree(latex) }
    val hScroll = rememberScrollState()
    val baseSize = if (compact) 15.sp else 18.sp

    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(atlas.quoteBg, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.borderSubtle, MaterialTheme.shapes.medium),
    ) {
        DisableSelection {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(atlas.codeHeaderBg)
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(R.string.md_math_label),
                    style = type.label,
                    color = atlas.inkMuted,
                    modifier = Modifier.padding(end = 8.dp, top = 12.dp, bottom = 12.dp),
                )
                CopyActionText(
                    textToCopy = latex,
                    clipLabel = stringResource(R.string.md_math_label),
                )
            }
            HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val outerMaxWidth = maxWidth
            Box(modifier = Modifier.fillMaxWidth().horizontalScroll(hScroll)) {
                Box(
                    modifier = Modifier
                        .widthIn(min = outerMaxWidth)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    MathNodeRow(nodes = nodes, fontSize = baseSize, color = atlas.ink)
                }
            }
        }
    }
}

@Composable
private fun MathNodeRow(
    nodes: List<MathNode>,
    fontSize: TextUnit,
    color: Color,
    depth: Int = 0,
) {
    if (nodes.isEmpty() || depth > 8) return
    val density = LocalDensity.current
    val barColor = MaterialTheme.atlasColors.inkSoft
    val smallSize = (fontSize.value * 0.72f).coerceAtLeast(10f).sp
    val supOffsetDp = with(density) { (fontSize * 0.45f).toDp() }
    val subOffsetDp = with(density) { (fontSize * 0.35f).toDp() }
    val sqrtIdxOffsetDp = with(density) { (fontSize * 0.4f).toDp() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        for (node in nodes) {
            when (node) {
                is MathNode.Symbol -> {
                    Text(
                        text = node.text,
                        color = color,
                        fontSize = fontSize,
                        fontFamily = if (node.italic || node.text.length == 1 && node.text[0].isLetter()) StillwaterSerif else StillwaterMono,
                        fontStyle = if (node.italic) FontStyle.Italic else FontStyle.Normal,
                        fontWeight = if (node.bold) FontWeight.Bold else FontWeight.Normal,
                    )
                }
                is MathNode.Group -> MathNodeRow(node.children, fontSize, color, depth + 1)
                is MathNode.Frac -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(IntrinsicSize.Max)
                            .padding(horizontal = 4.dp),
                    ) {
                        MathNodeRow(node.numerator, (fontSize.value * 0.85f).coerceAtLeast(11f).sp, color, depth + 1)
                        Spacer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                                .height(1.dp)
                                .background(barColor),
                        )
                        MathNodeRow(node.denominator, (fontSize.value * 0.85f).coerceAtLeast(11f).sp, color, depth + 1)
                    }
                }
                is MathNode.Sqrt -> {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 2.dp)) {
                        if (node.index != null) {
                            Box(modifier = Modifier.padding(bottom = sqrtIdxOffsetDp)) {
                                MathNodeRow(node.index, smallSize, color, depth + 1)
                            }
                        }
                        Text(
                            text = "√",
                            color = color,
                            fontSize = (fontSize.value * 1.15f).sp,
                            fontFamily = StillwaterSerif,
                        )
                        Box(
                            modifier = Modifier
                                .drawBehind {
                                    drawLine(
                                        color = barColor,
                                        start = Offset(0f, 1.dp.toPx()),
                                        end = Offset(size.width, 1.dp.toPx()),
                                        strokeWidth = 1.dp.toPx(),
                                    )
                                }
                                .padding(start = 2.dp, end = 3.dp, top = 2.dp),
                        ) {
                            MathNodeRow(node.radicand, fontSize, color, depth + 1)
                        }
                    }
                }
                is MathNode.Script -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MathNodeRow(node.base, fontSize, color, depth + 1)
                        if (node.sup != null && node.sub != null) {
                            Column(
                                horizontalAlignment = Alignment.Start,
                                modifier = Modifier.padding(start = 1.dp),
                            ) {
                                MathNodeRow(node.sup, smallSize, color, depth + 1)
                                MathNodeRow(node.sub, smallSize, color, depth + 1)
                            }
                        } else if (node.sup != null) {
                            Box(modifier = Modifier.padding(start = 1.dp, bottom = supOffsetDp)) {
                                MathNodeRow(node.sup, smallSize, color, depth + 1)
                            }
                        } else if (node.sub != null) {
                            Box(modifier = Modifier.padding(start = 1.dp, top = subOffsetDp)) {
                                MathNodeRow(node.sub, smallSize, color, depth + 1)
                            }
                        }
                    }
                }
                is MathNode.BigOp -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    ) {
                        if (node.upper != null) {
                            MathNodeRow(node.upper, smallSize, color, depth + 1)
                        }
                        Text(
                            text = node.symbol,
                            color = color,
                            fontSize = if (node.symbol.length == 1) (fontSize.value * 1.35f).sp else fontSize,
                            fontFamily = StillwaterSerif,
                        )
                        if (node.lower != null) {
                            MathNodeRow(node.lower, smallSize, color, depth + 1)
                        }
                    }
                }
                is MathNode.Matrix -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 2.dp),
                    ) {
                        if (node.leftDelim.isNotEmpty()) {
                            Text(
                                text = node.leftDelim,
                                color = barColor,
                                fontSize = (fontSize.value * (1f + (node.rows.size - 1) * 0.45f).coerceAtMost(2.5f)).sp,
                                fontFamily = StillwaterSerif,
                                modifier = Modifier.padding(end = 4.dp),
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.Start,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            for (row in node.rows) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    for (cell in row) {
                                        MathNodeRow(cell, (fontSize.value * 0.9f).coerceAtLeast(12f).sp, color, depth + 1)
                                    }
                                }
                            }
                        }
                        if (node.rightDelim.isNotEmpty()) {
                            Text(
                                text = node.rightDelim,
                                color = barColor,
                                fontSize = (fontSize.value * (1f + (node.rows.size - 1) * 0.45f).coerceAtMost(2.5f)).sp,
                                fontFamily = StillwaterSerif,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ListBlock(
    items: List<MdListItem>,
    ordered: Boolean,
    startNumber: Int,
    depth: Int,
    compact: Boolean,
    streaming: Boolean,
    renderBlocks: @Composable (List<MdBlock>, Int, Boolean, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val bodyStyle = if (compact) type.bodySmall else type.body
    val visualIndent = (depth.coerceAtMost(4) * 12).dp
    val bulletChar = when (depth % 3) {
        0 -> "•"
        1 -> "◦"
        else -> "▪"
    }
    Column(
        modifier = modifier.padding(start = visualIndent),
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
    ) {
        items.forEachIndexed { i, item ->
            Row(Modifier.fillMaxWidth()) {
                when {
                    item.checked != null -> {
                        Text(
                            text = if (item.checked) "☑ " else "☐ ",
                            style = bodyStyle,
                            color = if (item.checked) atlas.ok else atlas.inkMuted,
                        )
                    }
                    ordered -> {
                        Text(
                            text = "${startNumber + i}. ",
                            style = if (compact) type.mono.copy(fontSize = 12.sp) else type.mono,
                            color = atlas.inkMuted,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                    }
                    else -> {
                        Text(
                            text = "$bulletChar  ",
                            style = bodyStyle,
                            color = atlas.accent,
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    if (item.checked == true && item.blocks.size == 1 && item.blocks[0] is MdBlock.Paragraph) {
                        val para = item.blocks[0] as MdBlock.Paragraph
                        val imageLabel = stringResource(R.string.md_image_label)
                        val richText = remember(para.inlines, atlas, imageLabel, compact) {
                            annotatedInlines(para.inlines, atlas, imageLabel, compact)
                        }
                        Text(
                            text = richText,
                            style = bodyStyle.copy(textDecoration = TextDecoration.LineThrough),
                            color = atlas.inkMuted,
                        )
                    } else {
                        renderBlocks(item.blocks, depth + 1, compact, streaming)
                    }
                }
            }
        }
    }
}

@Composable
internal fun FootnotesBlock(
    definitions: List<FootnoteDef>,
    compact: Boolean,
    renderInlines: (List<MdInline>) -> AnnotatedString,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp, modifier = Modifier.padding(bottom = 4.dp))
        for (def in definitions) {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = "[${def.id}] ",
                    style = type.mono.copy(fontSize = 12.sp),
                    color = atlas.accent,
                )
                Text(
                    text = renderInlines(def.inlines),
                    style = if (compact) type.bodySmall.copy(fontSize = 12.sp) else type.bodySmall,
                    color = atlas.inkMuted,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
