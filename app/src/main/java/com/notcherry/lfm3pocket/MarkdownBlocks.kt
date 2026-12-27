@file:Suppress("MaxLineLength", "LongParameterList", "TooManyFunctions", "CyclomaticComplexMethod") // Cohesive block cards.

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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.notcherry.lfm3pocket.ui.theme.AtlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import kotlinx.coroutines.delay

private const val CODE_COLLAPSE_THRESHOLD = 30
private const val CODE_PREVIEW_LINES = 24
private const val COPY_FEEDBACK_MS = 1800L

internal data class MdRenderCtx(
    val depth: Int,
    val compact: Boolean,
    val streaming: Boolean,
)

internal fun copyTextToClipboard(
    context: Context,
    label: String,
    text: String,
) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

internal fun highlightCodeToAnnotatedString(
    code: String,
    language: String,
    atlas: AtlasColors,
): AnnotatedString =
    buildAnnotatedString {
        append(code)
        for (span in CodeSyntaxHighlighter.tokenize(code, language)) {
            syntaxSpanStyle(span.kind, atlas)?.let { addStyle(it, span.start, span.end) }
        }
    }

private fun syntaxSpanStyle(
    kind: SyntaxTokenKind,
    atlas: AtlasColors,
): SpanStyle? =
    when (kind) {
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
        modifier =
            modifier
                .minimumInteractiveComponentSize()
                .clickable {
                    copyTextToClipboard(context, clipLabel, textToCopy)
                    copied = true
                }.padding(horizontal = 8.dp, vertical = 6.dp),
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
    val normLang = remember(language) { CodeSyntaxHighlighter.normalizeLanguage(language) }
    val displayLang = normLang.ifBlank { stringResource(R.string.md_code_plain) }
    val displayCode = remember(code) { CodeSyntaxHighlighter.normalizeTabs(code, spacesPerTab = 2) }
    val allLines = remember(displayCode) { if (displayCode.isEmpty()) listOf("") else displayCode.split('\n') }
    val canCollapse = closed && allLines.size > CODE_COLLAPSE_THRESHOLD
    var expanded by remember(code) { mutableStateOf(false) }
    var wrapped by remember { mutableStateOf(false) }
    val visibleLines = if (canCollapse && !expanded) allLines.take(CODE_PREVIEW_LINES) else allLines
    val visibleCode =
        remember(visibleLines, canCollapse, expanded) {
            if (canCollapse && !expanded) visibleLines.joinToString("\n") else displayCode
        }
    val isDiff = normLang == "Diff"
    val highlighted =
        remember(visibleCode, normLang, atlas, isDiff) {
            if (isDiff) AnnotatedString(visibleCode) else highlightCodeToAnnotatedString(visibleCode, normLang, atlas)
        }
    val codeStyle =
        MaterialTheme.atlasTypography.mono.copy(
            fontSize = if (compact) 12.sp else 13.sp,
            lineHeight = if (compact) 18.sp else 20.sp,
        )
    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(atlas.codeBg, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.border, MaterialTheme.shapes.medium),
    ) {
        CodeBlockHeader(displayLang, wrapped, code) { wrapped = !wrapped }
        if (isDiff) {
            DiffCodeBody(visibleLines, codeStyle, wrapped, !wrapped && visibleLines.size >= 3, atlas)
        } else {
            PlainCodeBody(highlighted, visibleLines.size, codeStyle, wrapped, atlas)
        }
        if (canCollapse) {
            CodeCollapseFooter(expanded, allLines.size) { expanded = !expanded }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CodeBlockHeader(
    displayLang: String,
    wrapped: Boolean,
    rawCode: String,
    onToggleWrap: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    DisableSelection {
        FlowRow(
            modifier =
                Modifier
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
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(if (wrapped) R.string.md_nowrap else R.string.md_wrap),
                    style = type.label,
                    color = atlas.inkSoft,
                    modifier =
                        Modifier
                            .minimumInteractiveComponentSize()
                            .clickable(onClick = onToggleWrap)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                )
                CopyActionText(textToCopy = rawCode, clipLabel = displayLang)
            }
        }
        HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
    }
}

@Composable
private fun PlainCodeBody(
    highlighted: AnnotatedString,
    lineCount: Int,
    codeStyle: TextStyle,
    wrapped: Boolean,
    atlas: AtlasColors,
) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val hScroll = rememberScrollState()
    val showLineNumbers = !wrapped && lineCount >= 3
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
        if (showLineNumbers) {
            DisableSelection {
                val nums = remember(lineCount) { (1..lineCount).joinToString("\n") }
                val gutterW = ((lineCount.toString().length * 9 + 10) * fontScale).dp
                Text(
                    nums,
                    style = codeStyle,
                    color = atlas.codeGutter,
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = gutterW).padding(end = 10.dp),
                )
            }
        }
        Box(modifier = if (wrapped) Modifier.weight(1f) else Modifier.weight(1f).horizontalScroll(hScroll)) {
            Text(text = highlighted, style = codeStyle, color = atlas.inkSoft, softWrap = wrapped)
        }
    }
}

@Composable
private fun CodeCollapseFooter(
    expanded: Boolean,
    totalLines: Int,
    onToggle: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    DisableSelection {
        HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(atlas.codeHeaderBg)
                    .minimumInteractiveComponentSize()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (expanded) stringResource(R.string.md_collapse_lines) else stringResource(R.string.md_expand_lines, totalLines),
                style = MaterialTheme.atlasTypography.label,
                color = atlas.accent,
            )
        }
    }
}

@Composable
private fun DiffCodeBody(
    lines: List<String>,
    codeStyle: TextStyle,
    wrapped: Boolean,
    showLineNumbers: Boolean,
    atlas: AtlasColors,
) {
    val hScroll = rememberScrollState()
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val gutterW = ((lines.size.toString().length * 9 + 10) * fontScale).dp
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val innerMod =
            if (wrapped) {
                Modifier.fillMaxWidth()
            } else {
                Modifier
                    .horizontalScroll(
                        hScroll,
                    ).width(IntrinsicSize.Max)
                    .widthIn(min = maxWidth)
            }
        Column(modifier = innerMod.padding(vertical = 8.dp)) {
            lines.forEachIndexed { idx, line ->
                DiffCodeLine(idx, line, codeStyle, wrapped, showLineNumbers, gutterW, atlas)
            }
        }
    }
}

@Composable
private fun DiffCodeLine(
    idx: Int,
    line: String,
    codeStyle: TextStyle,
    wrapped: Boolean,
    showLineNumbers: Boolean,
    gutterW: Dp,
    atlas: AtlasColors,
) {
    val isMeta =
        line.startsWith("+++") ||
            line.startsWith("---") ||
            line.startsWith("@@") ||
            line.startsWith("diff ") ||
            line.startsWith("index ")
    val bg =
        when {
            isMeta -> Color.Transparent
            line.startsWith("+") -> atlas.codeDiffAddBg
            line.startsWith("-") -> atlas.codeDiffRemoveBg
            else -> Color.Transparent
        }
    val fg =
        when {
            line.startsWith("@@") -> atlas.accent
            isMeta -> atlas.codeAnnotation
            line.startsWith("+") -> atlas.ok
            line.startsWith("-") -> atlas.danger
            else -> atlas.inkSoft
        }
    Row(Modifier.fillMaxWidth().background(bg).padding(horizontal = 12.dp, vertical = 1.dp)) {
        if (showLineNumbers) {
            DisableSelection {
                Text(
                    (idx + 1).toString(),
                    style = codeStyle,
                    color = atlas.codeGutter,
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = gutterW).padding(end = 10.dp),
                )
            }
        }
        Text(text = line.ifEmpty { " " }, style = codeStyle, color = fg, softWrap = wrapped)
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
    if (table.headers.isEmpty()) return
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val colWidths = remember(table, fontScale) { computeTableColWidths(table, fontScale) }
    val tsv = remember(table) { formatTableTsv(table) }
    val cellStyle = if (compact) type.bodySmall else type.bodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(atlas.surface, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.border, MaterialTheme.shapes.medium),
    ) {
        DisableSelection {
            FlowRow(
                modifier = Modifier.fillMaxWidth().background(atlas.tableHeaderBg).padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    stringResource(R.string.md_table_label),
                    style = type.label,
                    color = atlas.inkMuted,
                    modifier = Modifier.padding(end = 8.dp, top = 8.dp, bottom = 4.dp),
                )
                CopyActionText(textToCopy = tsv, clipLabel = stringResource(R.string.md_table_label))
            }
            HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        }
        TableGridContent(table, colWidths, cellStyle, renderInlines, atlas)
    }
}

@Composable
private fun TableGridContent(
    table: MdBlock.Table,
    colWidths: List<Dp>,
    cellStyle: TextStyle,
    renderInlines: (List<MdInline>) -> AnnotatedString,
    atlas: AtlasColors,
) {
    val hScroll = rememberScrollState()
    val colCount = table.headers.size
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val rawTotal = colWidths.fold(0.dp) { acc, w -> acc + w }
        val effective =
            if (rawTotal < maxWidth && rawTotal > 0.dp) {
                val perCol = (maxWidth - rawTotal) / colCount
                colWidths.map { it + perCol }
            } else {
                colWidths
            }
        val totalW = effective.fold(0.dp) { acc, w -> acc + w }.coerceAtLeast(maxWidth)
        Box(modifier = Modifier.fillMaxWidth().horizontalScroll(hScroll)) {
            Column(modifier = Modifier.width(totalW)) {
                TableRowView(
                    table.headers,
                    table.alignments,
                    effective,
                    cellStyle.copy(fontWeight = FontWeight.SemiBold),
                    atlas.ink,
                    atlas.tableHeaderBg,
                    renderInlines,
                )
                HorizontalDivider(color = atlas.borderStrong, thickness = 1.dp)
                table.rows.forEachIndexed { r, row ->
                    val bg = if (r % 2 == 1) atlas.tableStripeBg else Color.Transparent
                    TableRowView(row, table.alignments, effective, cellStyle, atlas.inkSoft, bg, renderInlines)
                    if (r < table.rows.lastIndex) HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
                }
            }
        }
    }
}

@Composable
private fun TableRowView(
    cells: List<List<MdInline>>,
    alignments: List<TableAlign>,
    colWidths: List<Dp>,
    style: TextStyle,
    color: Color,
    bg: Color,
    renderInlines: (List<MdInline>) -> AnnotatedString,
) {
    Row(Modifier.fillMaxWidth().background(bg).padding(vertical = 8.dp)) {
        colWidths.indices.forEach { c ->
            val align =
                when (alignments.getOrElse(c) { TableAlign.LEFT }) {
                    TableAlign.LEFT -> TextAlign.Start
                    TableAlign.CENTER -> TextAlign.Center
                    TableAlign.RIGHT -> TextAlign.End
                }
            Text(
                text = renderInlines(cells.getOrElse(c) { emptyList() }),
                style = style,
                color = color,
                textAlign = align,
                modifier = Modifier.width(colWidths[c]).padding(horizontal = 10.dp),
            )
        }
    }
}

private fun computeTableColWidths(
    table: MdBlock.Table,
    fontScale: Float,
): List<Dp> =
    List(table.headers.size) { c ->
        var maxLen = MarkdownParser.inlinesPlain(table.headers[c]).length
        for (row in table.rows) {
            if (c < row.size) maxLen = maxOf(maxLen, MarkdownParser.inlinesPlain(row[c]).length)
        }
        ((maxLen * 8 + 24) * fontScale).coerceIn(72f * fontScale, 240f * fontScale).dp
    }

private fun formatTableTsv(table: MdBlock.Table): String =
    buildString {
        append(table.headers.joinToString("\t") { MarkdownParser.inlinesPlain(it) })
        for (row in table.rows) {
            append('\n')
            append(row.joinToString("\t") { MarkdownParser.inlinesPlain(it) })
        }
    }

@Composable
internal fun QuoteBlock(
    blocks: List<MdBlock>,
    ctx: MdRenderCtx,
    renderBlocks: @Composable (List<MdBlock>, MdRenderCtx) -> Unit,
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
                drawLine(barColor, Offset(1.5.dp.toPx(), 0f), Offset(1.5.dp.toPx(), size.height), strokeWidth = 3.dp.toPx())
            }.padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
    ) {
        renderBlocks(blocks, ctx)
    }
}

@Composable
internal fun CalloutBlock(
    callout: MdBlock.Callout,
    ctx: MdRenderCtx,
    renderBlocks: @Composable (List<MdBlock>, MdRenderCtx) -> Unit,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val (accentColor, titleRes) =
        when (callout.kind) {
            CalloutKind.NOTE -> atlas.calloutNote to R.string.md_callout_note
            CalloutKind.TIP -> atlas.ok to R.string.md_callout_tip
            CalloutKind.IMPORTANT -> atlas.calloutImportant to R.string.md_callout_important
            CalloutKind.WARNING -> atlas.warn to R.string.md_callout_warning
            CalloutKind.CAUTION -> atlas.danger to R.string.md_callout_caution
        }
    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(atlas.quoteBg)
            .border(1.dp, atlas.borderSubtle, MaterialTheme.shapes.small)
            .drawBehind {
                drawLine(accentColor, Offset(1.5.dp.toPx(), 0f), Offset(1.5.dp.toPx(), size.height), strokeWidth = 3.dp.toPx())
            }.padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Text(text = callout.title ?: stringResource(titleRes), style = MaterialTheme.atlasTypography.label, color = accentColor)
        if (callout.blocks.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            renderBlocks(callout.blocks, ctx)
        }
    }
}

@Composable
internal fun DetailsBlock(
    details: MdBlock.Details,
    ctx: MdRenderCtx,
    renderInlines: (List<MdInline>) -> AnnotatedString,
    renderBlocks: @Composable (List<MdBlock>, MdRenderCtx) -> Unit,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    var expanded by remember { mutableStateOf(false) }
    val summaryText = remember(details.summary) { if (details.summary.isEmpty()) null else renderInlines(details.summary) }
    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.border, MaterialTheme.shapes.medium),
    ) {
        DisableSelection {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(
                        min = 48.dp,
                    ).clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (expanded) "▾ " else "▸ ", style = type.bodySmall, color = atlas.accent)
                Text(
                    text = summaryText ?: AnnotatedString(stringResource(R.string.md_details_default)),
                    style = if (ctx.compact) type.bodySmall else type.body,
                    color = atlas.ink,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        AnimatedVisibility(visible = expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp, modifier = Modifier.padding(bottom = 8.dp))
                renderBlocks(details.blocks, ctx)
            }
        }
    }
}

@Composable
internal fun ListBlock(
    items: List<MdListItem>,
    ordered: Boolean,
    startNumber: Int,
    ctx: MdRenderCtx,
    renderBlocks: @Composable (List<MdBlock>, MdRenderCtx) -> Unit,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val bodyStyle = if (ctx.compact) type.bodySmall else type.body
    val bulletChar =
        when (ctx.depth % 3) {
            0 -> "•"
            1 -> "◦"
            else -> "▪"
        }
    val nextCtx = ctx.copy(depth = ctx.depth + 1)
    Column(
        modifier = modifier.padding(start = (ctx.depth.coerceAtMost(4) * 12).dp),
        verticalArrangement = Arrangement.spacedBy(if (ctx.compact) 4.dp else 6.dp),
    ) {
        items.forEachIndexed { i, item ->
            Row(Modifier.fillMaxWidth()) {
                ListMarkerText(item.checked, ordered, startNumber + i, bulletChar, bodyStyle, ctx.compact, atlas)
                ListItemContent(item, bodyStyle, nextCtx, atlas, renderBlocks, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ListMarkerText(
    checked: Boolean?,
    ordered: Boolean,
    number: Int,
    bulletChar: String,
    bodyStyle: TextStyle,
    compact: Boolean,
    atlas: AtlasColors,
) {
    val type = MaterialTheme.atlasTypography
    when {
        checked != null -> Text(if (checked) "☑ " else "☐ ", style = bodyStyle, color = if (checked) atlas.ok else atlas.inkMuted)
        ordered ->
            Text(
                "$number. ",
                style = if (compact) type.mono.copy(fontSize = 12.sp) else type.mono,
                color = atlas.inkMuted,
                modifier = Modifier.padding(top = 1.dp),
            )
        else -> Text("$bulletChar  ", style = bodyStyle, color = atlas.accent)
    }
}

@Composable
private fun ListItemContent(
    item: MdListItem,
    bodyStyle: TextStyle,
    nextCtx: MdRenderCtx,
    atlas: AtlasColors,
    renderBlocks: @Composable (List<MdBlock>, MdRenderCtx) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        val singlePara = item.blocks.singleOrNull() as? MdBlock.Paragraph
        if (item.checked == true && singlePara != null) {
            val imageLabel = stringResource(R.string.md_image_label)
            val richText =
                remember(singlePara.inlines, atlas, imageLabel, nextCtx.compact) {
                    annotatedInlines(singlePara.inlines, atlas, imageLabel, nextCtx.compact)
                }
            Text(text = richText, style = bodyStyle.copy(textDecoration = TextDecoration.LineThrough), color = atlas.inkMuted)
        } else {
            renderBlocks(item.blocks, nextCtx)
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
                Text("[${def.id}] ", style = type.mono.copy(fontSize = 12.sp), color = atlas.accent)
                Text(
                    renderInlines(def.inlines),
                    style = if (compact) type.bodySmall.copy(fontSize = 12.sp) else type.bodySmall,
                    color = atlas.inkMuted,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
