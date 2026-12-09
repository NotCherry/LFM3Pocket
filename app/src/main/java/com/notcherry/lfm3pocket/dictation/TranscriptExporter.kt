package com.notcherry.lfm3pocket.dictation

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Formats speaker-annotated transcripts into standard external formats suitable for
 * video editors (DaVinci Resolve, Premiere Pro, CapCut, Final Cut), DAWs (Audacity, Reaper),
 * spreadsheets, note apps, and Hanami Agent context files.
 */
object TranscriptExporter {

    fun export(
        title: String,
        turns: List<AlignedTurn>,
        speakerNames: Map<String, String>,
        format: ExportFormat,
        options: ExportOptions = ExportOptions(),
    ): String = when (format) {
        ExportFormat.SRT -> exportSrt(turns, speakerNames, options)
        ExportFormat.WEBVTT -> exportWebVtt(turns, speakerNames, options)
        ExportFormat.AUDACITY_LABELS -> exportAudacityLabels(turns, speakerNames, options)
        ExportFormat.MARKDOWN -> exportMarkdown(title, turns, speakerNames, options)
        ExportFormat.CSV -> exportCsv(turns, speakerNames, options)
        ExportFormat.JSON -> exportJson(title, turns, speakerNames, options)
    }

    private fun resolveSpeaker(id: String, names: Map<String, String>): String =
        names[id]?.takeIf { it.isNotBlank() } ?: id

    private fun exportSrt(
        turns: List<AlignedTurn>,
        names: Map<String, String>,
        options: ExportOptions,
    ): String {
        if (turns.isEmpty()) return ""
        val sb = StringBuilder()
        turns.forEachIndexed { idx, turn ->
            val spk = resolveSpeaker(turn.speakerId, names)
            val ovl = turn.overlapSpeakerId?.let { resolveSpeaker(it, names) }
            val prefix = if (options.includeSpeakerNames) {
                if (options.includeOverlapTags && ovl != null) "[$spk + $ovl] " else "[$spk] "
            } else {
                ""
            }
            sb.append(idx + 1).append('\n')
            sb.append(formatSrtTimestamp(turn.startMs))
                .append(" --> ")
                .append(formatSrtTimestamp(turn.endMs))
                .append('\n')
            sb.append(prefix).append(turn.text.trim()).append("\n\n")
        }
        return sb.toString().trimEnd() + "\n"
    }

    private fun exportWebVtt(
        turns: List<AlignedTurn>,
        names: Map<String, String>,
        options: ExportOptions,
    ): String {
        val sb = StringBuilder("WEBVTT\n\n")
        turns.forEach { turn ->
            val spk = escapeVtt(resolveSpeaker(turn.speakerId, names))
            val ovl = turn.overlapSpeakerId?.let { escapeVtt(resolveSpeaker(it, names)) }
            sb.append(formatVttTimestamp(turn.startMs))
                .append(" --> ")
                .append(formatVttTimestamp(turn.endMs))
                .append('\n')
            val body = escapeVtt(turn.text.trim())
            if (options.includeSpeakerNames) {
                val tag = if (options.includeOverlapTags && ovl != null) "$spk + $ovl" else spk
                sb.append("<v ").append(tag).append('>').append(body).append("</v>\n\n")
            } else {
                sb.append(body).append("\n\n")
            }
        }
        return sb.toString().trimEnd() + "\n"
    }

    private fun escapeVtt(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

    private fun exportAudacityLabels(
        turns: List<AlignedTurn>,
        names: Map<String, String>,
        options: ExportOptions,
    ): String {
        if (turns.isEmpty()) return ""
        val sb = StringBuilder()
        turns.forEach { turn ->
            val startSec = String.format(Locale.US, "%.3f", turn.startMs / 1000.0)
            val endSec = String.format(Locale.US, "%.3f", turn.endMs / 1000.0)
            val spk = resolveSpeaker(turn.speakerId, names)
            val cleanText = turn.text.replace('\t', ' ').replace('\n', ' ').trim()
            val label = if (options.includeSpeakerNames) "[$spk] $cleanText" else cleanText
            sb.append(startSec).append('\t').append(endSec).append('\t').append(label).append('\n')
        }
        return sb.toString()
    }

    private fun exportMarkdown(
        title: String,
        turns: List<AlignedTurn>,
        names: Map<String, String>,
        options: ExportOptions,
    ): String {
        val sb = StringBuilder()
        if (options.includeHeader) {
            sb.append("# ").append(title.ifBlank { "Dictation Transcript" }).append("\n\n")
        }
        turns.forEach { turn ->
            val ts = formatMmSs(turn.startMs)
            val spk = resolveSpeaker(turn.speakerId, names)
            val ovl = turn.overlapSpeakerId?.let { resolveSpeaker(it, names) }
            sb.append("- `[").append(ts).append("]` ")
            if (options.includeSpeakerNames) {
                sb.append("**").append(spk).append("**")
                if (options.includeOverlapTags && ovl != null) {
                    sb.append(" *(overlap: ").append(ovl).append(")*")
                }
                sb.append(": ")
            }
            sb.append(turn.text.trim()).append('\n')
        }
        return sb.toString()
    }

    private fun exportCsv(
        turns: List<AlignedTurn>,
        names: Map<String, String>,
        options: ExportOptions,
    ): String {
        val sb = StringBuilder()
        if (options.includeHeader) {
            sb.append("start_ms,end_ms,speaker,overlap_speaker,text\n")
        }
        turns.forEach { turn ->
            val spk = if (options.includeSpeakerNames) resolveSpeaker(turn.speakerId, names) else ""
            val ovl = if (options.includeOverlapTags && turn.overlapSpeakerId != null) {
                resolveSpeaker(turn.overlapSpeakerId, names)
            } else {
                ""
            }
            sb.append(turn.startMs).append(',')
                .append(turn.endMs).append(',')
                .append(csvEscape(spk)).append(',')
                .append(csvEscape(ovl)).append(',')
                .append(csvEscape(turn.text.trim()))
                .append('\n')
        }
        return sb.toString()
    }

    private fun exportJson(
        title: String,
        turns: List<AlignedTurn>,
        names: Map<String, String>,
        options: ExportOptions,
    ): String {
        val root = JSONObject()
        root.put("title", title)
        root.put("format_version", 1)
        val arr = JSONArray()
        turns.forEach { turn ->
            val obj = JSONObject()
            obj.put("start_ms", turn.startMs)
            obj.put("end_ms", turn.endMs)
            obj.put(
                "speaker",
                if (options.includeSpeakerNames) resolveSpeaker(turn.speakerId, names) else turn.speakerId,
            )
            if (options.includeOverlapTags && turn.overlapSpeakerId != null) {
                obj.put("overlap_speaker", resolveSpeaker(turn.overlapSpeakerId, names))
            } else {
                obj.put("overlap_speaker", JSONObject.NULL)
            }
            obj.put("text", turn.text.trim())
            arr.put(obj)
        }
        root.put("turns", arr)
        return root.toString(2) + "\n"
    }

    fun formatSrtTimestamp(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val h = clamped / 3_600_000L
        val m = (clamped % 3_600_000L) / 60_000L
        val s = (clamped % 60_000L) / 1_000L
        val rem = clamped % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, rem)
    }

    fun formatVttTimestamp(ms: Long): String = formatSrtTimestamp(ms).replace(',', '.')

    fun formatMmSs(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L)) / 1_000L
        val m = totalSec / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d", m, s)
    }

    private fun csvEscape(value: String): String {
        val neutralized = if (value.isNotEmpty() && value[0] in charArrayOf('=', '+', '-', '@', '\t', '\r')) {
            "'$value"
        } else {
            value
        }
        val escaped = neutralized.replace("\"", "\"\"")
        return "\"$escaped\""
    }
}
