package com.notcherry.lfm3pocket.dictation

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.notcherry.lfm3pocket.MainActivity
import com.notcherry.lfm3pocket.MeetingSessionBundle
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Writes exported transcripts into app-private storage (`filesDir/dictation/exports`)
 * exposed via Hanami's existing `FileProvider` (`file_paths.xml`) and constructs
 * intents for:
 * 1) Attaching the transcript as a context file into Hanami Chat ([MainActivity]),
 * 2) Sharing/saving SRT, WebVTT, Audacity Labels, Markdown, CSV, or JSON files to
 *    external video editors, DAWs, or document apps.
 */
object DictationFileHandoff {
    private const val EXPORTS_DIR = "dictation/exports"

    fun writeExportFile(
        context: Context,
        sessionTitle: String,
        format: ExportFormat,
        content: String,
    ): File {
        val dir = File(context.filesDir, EXPORTS_DIR)
        dir.mkdirs()
        val safeStem = sanitizeFileStem(sessionTitle)
        val file = File(dir, "$safeStem.${format.extension}")
        file.writeText(content, StandardCharsets.UTF_8)
        return file
    }

    fun openInHanamiChatWithContext(
        context: Context,
        bundle: MeetingSessionBundle,
        draftPrompt: String,
    ) {
        val markdown = TranscriptExporter.export(
            title = bundle.session.title,
            turns = bundle.alignedTurns(),
            speakerNames = bundle.speakerNameMap(),
            format = ExportFormat.MARKDOWN,
            options = ExportOptions(includeSpeakerNames = true, includeOverlapTags = true, includeHeader = true),
        )
        val file = writeExportFile(context, bundle.session.title, ExportFormat.MARKDOWN, markdown)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newUri(context.contentResolver, "dictation-transcript", uri)
        intent.putStringArrayListExtra(MainActivity.EXTRA_SHARED_DOCUMENTS, arrayListOf(uri.toString()))
        if (draftPrompt.isNotBlank()) {
            intent.putExtra(MainActivity.EXTRA_DRAFT_TEXT, draftPrompt)
        }
        context.startActivity(intent)
    }

    fun shareExportFile(
        context: Context,
        file: File,
        format: ExportFormat,
        chooserTitle: String,
    ) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val send = Intent(Intent.ACTION_SEND)
            .setType(format.mimeType)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, file.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newUri(context.contentResolver, file.name, uri)
        context.startActivity(Intent.createChooser(send, chooserTitle))
    }

    fun sanitizeFileStem(raw: String): String {
        val cleaned = raw.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9._-]+"), "_")
            .trim('_')
        return cleaned.ifEmpty { "dictation_transcript" }.take(64)
    }
}
