@file:Suppress("MaxLineLength") // Concise Compose modifier chains for math layout.

package com.notcherry.lfm3pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.notcherry.lfm3pocket.ui.theme.StillwaterMono
import com.notcherry.lfm3pocket.ui.theme.StillwaterSerif
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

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
                modifier =
                    Modifier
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
                    modifier = Modifier.padding(end = 8.dp, top = 8.dp, bottom = 4.dp),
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
                    modifier =
                        Modifier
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
    Row(verticalAlignment = Alignment.CenterVertically) {
        for (node in nodes) {
            MathSingleNode(node = node, fontSize = fontSize, color = color, depth = depth)
        }
    }
}

@Composable
private fun MathSingleNode(
    node: MathNode,
    fontSize: TextUnit,
    color: Color,
    depth: Int,
) {
    when (node) {
        is MathNode.Symbol -> MathSymbolNode(node, fontSize, color)
        is MathNode.Group -> MathNodeRow(node.children, fontSize, color, depth + 1)
        is MathNode.Frac -> MathFracNode(node, fontSize, color, depth)
        is MathNode.Sqrt -> MathSqrtNode(node, fontSize, color, depth)
        is MathNode.Script -> MathScriptNode(node, fontSize, color, depth)
        is MathNode.BigOp -> MathBigOpNode(node, fontSize, color, depth)
        is MathNode.Matrix -> MathMatrixNode(node, fontSize, color, depth)
    }
}

@Composable
private fun MathSymbolNode(
    node: MathNode.Symbol,
    fontSize: TextUnit,
    color: Color,
) {
    val isSingleLetter = node.text.length == 1 && node.text[0].isLetter()
    Text(
        text = node.text,
        color = color,
        fontSize = fontSize,
        fontFamily = if (node.italic || isSingleLetter) StillwaterSerif else StillwaterMono,
        fontStyle = if (node.italic) FontStyle.Italic else FontStyle.Normal,
        fontWeight = if (node.bold) FontWeight.Bold else FontWeight.Normal,
    )
}

@Composable
private fun MathFracNode(
    node: MathNode.Frac,
    fontSize: TextUnit,
    color: Color,
    depth: Int,
) {
    val barColor = MaterialTheme.atlasColors.inkSoft
    val fracSize = (fontSize.value * 0.85f).coerceAtLeast(11f).sp
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(IntrinsicSize.Max).padding(horizontal = 4.dp),
    ) {
        MathNodeRow(node.numerator, fracSize, color, depth + 1)
        Spacer(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .height(1.dp)
                    .background(barColor),
        )
        MathNodeRow(node.denominator, fracSize, color, depth + 1)
    }
}

@Composable
private fun MathSqrtNode(
    node: MathNode.Sqrt,
    fontSize: TextUnit,
    color: Color,
    depth: Int,
) {
    val barColor = MaterialTheme.atlasColors.inkSoft
    val smallSize = (fontSize.value * 0.72f).coerceAtLeast(10f).sp
    val idxOffset = with(LocalDensity.current) { (fontSize * 0.4f).toDp() }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 2.dp)) {
        node.index?.let {
            Box(modifier = Modifier.padding(bottom = idxOffset)) {
                MathNodeRow(it, smallSize, color, depth + 1)
            }
        }
        Text(
            text = "√",
            color = color,
            fontSize = (fontSize.value * 1.15f).sp,
            fontFamily = StillwaterSerif,
        )
        Box(
            modifier =
                Modifier
                    .drawBehind {
                        drawLine(
                            color = barColor,
                            start = Offset(0f, 1.dp.toPx()),
                            end = Offset(size.width, 1.dp.toPx()),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }.padding(start = 2.dp, end = 3.dp, top = 2.dp),
        ) {
            MathNodeRow(node.radicand, fontSize, color, depth + 1)
        }
    }
}

@Composable
private fun MathScriptNode(
    node: MathNode.Script,
    fontSize: TextUnit,
    color: Color,
    depth: Int,
) {
    val density = LocalDensity.current
    val smallSize = (fontSize.value * 0.72f).coerceAtLeast(10f).sp
    val supOffset = with(density) { (fontSize * 0.45f).toDp() }
    val subOffset = with(density) { (fontSize * 0.35f).toDp() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        MathNodeRow(node.base, fontSize, color, depth + 1)
        when {
            node.sup != null && node.sub != null -> {
                Column(horizontalAlignment = Alignment.Start, modifier = Modifier.padding(start = 1.dp)) {
                    MathNodeRow(node.sup, smallSize, color, depth + 1)
                    MathNodeRow(node.sub, smallSize, color, depth + 1)
                }
            }
            node.sup != null ->
                Box(Modifier.padding(start = 1.dp, bottom = supOffset)) {
                    MathNodeRow(node.sup, smallSize, color, depth + 1)
                }
            node.sub != null ->
                Box(Modifier.padding(start = 1.dp, top = subOffset)) {
                    MathNodeRow(node.sub, smallSize, color, depth + 1)
                }
        }
    }
}

@Composable
private fun MathBigOpNode(
    node: MathNode.BigOp,
    fontSize: TextUnit,
    color: Color,
    depth: Int,
) {
    val smallSize = (fontSize.value * 0.72f).coerceAtLeast(10f).sp
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 4.dp)) {
        node.upper?.let { MathNodeRow(it, smallSize, color, depth + 1) }
        Text(
            text = node.symbol,
            color = color,
            fontSize = if (node.symbol.length == 1) (fontSize.value * 1.35f).sp else fontSize,
            fontFamily = StillwaterSerif,
        )
        node.lower?.let { MathNodeRow(it, smallSize, color, depth + 1) }
    }
}

@Composable
private fun MathMatrixNode(
    node: MathNode.Matrix,
    fontSize: TextUnit,
    color: Color,
    depth: Int,
) {
    val barColor = MaterialTheme.atlasColors.inkSoft
    val delimSize = (fontSize.value * (1f + (node.rows.size - 1) * 0.45f).coerceAtMost(2.5f)).sp
    val cellSize = (fontSize.value * 0.9f).coerceAtLeast(12f).sp
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 2.dp)) {
        if (node.leftDelim.isNotEmpty()) {
            Text(
                node.leftDelim,
                color = barColor,
                fontSize = delimSize,
                fontFamily = StillwaterSerif,
                modifier = Modifier.padding(end = 4.dp),
            )
        }
        Column(horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (row in node.rows) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (cell in row) MathNodeRow(cell, cellSize, color, depth + 1)
                }
            }
        }
        if (node.rightDelim.isNotEmpty()) {
            Text(
                node.rightDelim,
                color = barColor,
                fontSize = delimSize,
                fontFamily = StillwaterSerif,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}
