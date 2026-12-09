package com.notcherry.lfm3pocket.dictation

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.notcherry.lfm3pocket.MainActivity
import com.notcherry.lfm3pocket.MeetingSessionBundle
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

/**
 * Writes exported transcripts into app-private storage (`filesDir/dictation/exports`)
 * exposed via Hanami's existing `FileProvider` (`file_paths.xml`) and constructs
 * intents for Hanami Chat context handoff and external file sharing.
 *
 * File I/O helpers ([writeExportFile], [prepareHanamiChatIntent]) should be invoked
 * on a background IO executor; only [Context.startActivity] runs on the UI thread.
 */
object DictationFileHandoff {
    const val EXPORTS_DIR = "dictation/exports"

    fun exportsDirectory(context: Context): File = File(context.filesDir, EXPORTS_DIR)

    fun writeExportFile(
        context: Context,
        sessionId: String,
        sessionTitle: String,
        format: ExportFormat,
        content: String,
    ): File {
        val dir = exportsDirectory(context)
        dir.mkdirs()
        val safeStem = sanitizeFileStem(sessionTitle, sessionId)
        val file = File(dir, "$safeStem.${format.extension}")
        file.writeText(content, StandardCharsets.UTF_8)
        return file
    }

    fun prepareHanamiChatIntent(
        context: Context,
        bundle: MeetingSessionBundle,
        draftPrompt: String,
    ): Intent {
        val markdown = TranscriptExporter.export(
            title = bundle.session.title,
            turns = bundle.alignedTurns(),
            speakerNames = bundle.speakerNameMap(),
            format = ExportFormat.MARKDOWN,
            options = ExportOptions(includeSpeakerNames = true, includeOverlapTags = true, includeHeader = true),
        )
        val file = writeExportFile(
            context = context,
            sessionId = bundle.session.id,
            sessionTitle = bundle.session.title,
            format = ExportFormat.MARKDOWN,
            content = markdown,
        )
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
        return intent
    }

    fun buildShareExportIntent(
        context: Context,
        file: File,
        format: ExportFormat,
        chooserTitle: String,
    ): Intent {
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
        return Intent.createChooser(send, chooserTitle)
    }

    /**
     * Transliterates Polish and European diacritics (e.g. `Spotkanie zespołu` -> `spotkanie_zespolu`)
     * and appends a short session-ID suffix to prevent filename collisions across sessions.
     */
    fun sanitizeFileStem(raw: String, sessionId: String = ""): String {
        val preTranslit = raw.trim()
            .replace('ł', 'l')
            .replace('Ł', 'L')
        val decomposed = Normalizer.normalize(preTranslit, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        val base = decomposed
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9._-]+"), "_")
            .trim('_')
            .ifEmpty { "dictation_transcript" }
            .take(52)
        val idSuffix = sessionId
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]"), "")
            .take(8)
        return if (idSuffix.isNotEmpty()) "${base}_$idSuffix" else base
    }
}
