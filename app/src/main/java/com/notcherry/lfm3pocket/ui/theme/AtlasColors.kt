package com.notcherry.lfm3pocket.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Stillwater palette. Token names stay stable so existing call sites keep compiling.
 * Candle is the only accent; body ink is warm chalk on a near-black field.
 */
@Immutable
data class AtlasColors(
    val surface: Color = Color(0xFF0E0E0C),
    val surfaceRaised: Color = Color(0xFF161614),
    val surfaceOverlay: Color = Color(0xFF1C1C18),
    /** Warm Home radial glow; slightly warmer than surfaceOverlay. */
    val surfaceGlow: Color = Color(0xFF1C1A16),
    val ink: Color = Color(0xFFF3EFE6),
    /** Quiet chalk for secondary body (user turns, soft Home copy). Between ink and inkMuted. */
    val inkSoft: Color = Color(0xFFC9C2B4),
    val inkMuted: Color = Color(0xFF8F897C),
    val inkDisabled: Color = Color(0xFFA39E92),
    val accent: Color = Color(0xFFE6C27A),
    val accentMuted: Color = Color(0xFF8C7340),
    val border: Color = Color(0xFF2C2B28),
    /** Whisper hairline for decorative containers and list dividers. */
    val borderSubtle: Color = Color(0xFF23221F),
    val borderStrong: Color = Color(0xFF4A473F),
    val danger: Color = Color(0xFFE08A78),
    val ok: Color = Color(0xFF9DBEA4),
    val warn: Color = Color(0xFFC4A35A),
    val codeBg: Color = Color(0xFF0A0A09),
    val codeHeaderBg: Color = Color(0xFF141411),
    val codeGutter: Color = Color(0xFF6B665C),
    val codeKeyword: Color = Color(0xFFE6C27A),
    val codeString: Color = Color(0xFF9DBEA4),
    val codeNumber: Color = Color(0xFFD9A66B),
    val codeComment: Color = Color(0xFF8C8679),
    val codeType: Color = Color(0xFF9AB8C9),
    val codeFunction: Color = Color(0xFFD6B4D4),
    val codeAnnotation: Color = Color(0xFFE08A78),
    val codeDiffAddBg: Color = Color(0x229DBEA4),
    val codeDiffRemoveBg: Color = Color(0x24E08A78),
    val inlineCodeBg: Color = Color(0xFF1D1C18),
    val quoteBg: Color = Color(0xFF131310),
    val tableHeaderBg: Color = Color(0xFF1A1916),
    val tableStripeBg: Color = Color(0xFF121210),
    val calloutNote: Color = Color(0xFF9AB8C9),
    val calloutImportant: Color = Color(0xFFD6B4D4),
    val cursor: Color = Color(0xFFE6C27A),
    val candleInk: Color = Color(0xFF1C1508),
    /** Neutral speaker differentiation accents for multi-speaker dictation (ADR 0062). */
    val speaker1: Color = Color(0xFFE6C27A),
    val speaker2: Color = Color(0xFF9DBEA4),
    val speaker3: Color = Color(0xFF9BB7D4),
    val speaker4: Color = Color(0xFFC6A9D4),
)

val LocalAtlasColors = staticCompositionLocalOf { AtlasColors() }
