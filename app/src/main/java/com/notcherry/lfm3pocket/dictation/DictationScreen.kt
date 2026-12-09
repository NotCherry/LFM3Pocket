package com.notcherry.lfm3pocket.dictation

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.notcherry.lfm3pocket.MeetingSessionBundle
import com.notcherry.lfm3pocket.MeetingSessionEntity
import com.notcherry.lfm3pocket.MeetingTranscriptDatabase
import com.notcherry.lfm3pocket.MeetingTranscriptRepository
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

private enum class DictationViewMode {
    LIST,
    LIVE,
    DETAIL,
}

/**
 * Dedicated mobile-first Dictation & Multi-Speaker Studio screen integrated into
 * Hanami's Compose navigation (`ComposeHostActivity`).
 *
 * Strictly uses Atlas color tokens (zero ad-hoc hex), runs all I/O and audio processing
 * on a dedicated `hanami-dictation-io` executor (never `ModelRuntime.worker()`), and
 * degrades cleanly under thermal pressure via [ThermalThrottleController].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DictationScreen(
    onBackToHome: () -> Unit,
) {
    val context = LocalContext.current
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing

    val ioExecutor = remember {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "hanami-dictation-io").apply { isDaemon = true }
        }
    }
    val repository = remember(context) {
        MeetingTranscriptRepository(MeetingTranscriptDatabase.get(context).dao())
    }
    val recorder = remember { DictationAudioRecorder() }
    val player = remember { DictationAudioPlayer() }

    var mode by remember { mutableStateOf(DictationViewMode.LIST) }
    var sessions by remember { mutableStateOf<List<MeetingSessionEntity>>(emptyList()) }
    var activeBundle by remember { mutableStateOf<MeetingSessionBundle?>(null) }
    var waveformBars by remember { mutableStateOf(FloatArray(72) { 0.14f }) }
    var activeSheet by remember { mutableStateOf<DictationSheetType?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var thermalMode by remember { mutableStateOf(ThermalExecutionMode.NORMAL) }

    // Playback & navigation state
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var selectedSpeakerId by remember { mutableStateOf<String?>(null) }
    var searchVisible by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    // Live capture state
    var isRecording by remember { mutableStateOf(false) }
    var liveElapsedMs by remember { mutableLongStateOf(0L) }
    var liveSpeechActive by remember { mutableStateOf(false) }
    val liveBars = remember { mutableStateListOf<Float>().apply { repeat(56) { add(0.08f) } } }

    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    fun refreshSessions(openId: String? = null) {
        ioExecutor.execute {
            try {
                val list = repository.listSessions()
                val loadedBundle = openId?.let { repository.loadBundle(it) }
                val bars = loadedBundle?.let {
                    WavWaveformAndSegmentEngine.extractWaveformBars(File(it.session.wavPath), 72)
                }
                mainHandler.post {
                    sessions = list
                    if (loadedBundle != null) {
                        activeBundle = loadedBundle
                        if (bars != null) waveformBars = bars
                        positionMs = 0L
                        isPlaying = false
                        selectedSpeakerId = null
                        mode = DictationViewMode.DETAIL
                    }
                }
            } catch (t: Throwable) {
                mainHandler.post { statusBanner = t.message }
            }
        }
    }

    fun startRecordingInternal() {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val wavFile = File(File(context.filesDir, "dictation/recordings"), "rec_$stamp.wav")
        liveElapsedMs = 0L
        liveSpeechActive = false
        for (i in liveBars.indices) liveBars[i] = 0.08f
        val ok = recorder.start(
            outputFile = wavFile,
            onLevel = { rms, elapsed, speech ->
                mainHandler.post {
                    liveElapsedMs = elapsed
                    liveSpeechActive = speech
                    if (liveBars.isNotEmpty()) {
                        liveBars.removeAt(0)
                        liveBars.add(rms)
                    }
                }
            },
            onError = { err ->
                mainHandler.post {
                    isRecording = false
                    statusBanner = err
                }
            },
        )
        if (ok) {
            isRecording = true
            statusBanner = null
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startRecordingInternal()
        } else {
            statusBanner = context.getString(R.string.dictation_mic_permission_needed)
        }
    }

    fun requestStartRecording() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            startRecordingInternal()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun stopAndProcessRecording() {
        if (!isRecording) return
        isRecording = false
        statusBanner = context.getString(R.string.dictation_refining_status)
        ioExecutor.execute {
            try {
                val result = recorder.stop()
                if (result == null || !result.wavFile.isFile) {
                    mainHandler.post {
                        statusBanner = context.getString(R.string.dictation_recording_empty)
                        mode = DictationViewMode.LIST
                    }
                    return@execute
                }
                val enrolled = MeetingTranscriptDatabase.get(context).dao()
                    .listEnrolledSpeakers()
                    .map {
                        EnrolledVoiceprint(
                            profileId = it.id,
                            displayName = it.displayName,
                            embedding = MeetingTranscriptDatabase.bytesToFloatArray(it.embeddingBlob),
                        )
                    }
                val analyzed = WavWaveformAndSegmentEngine.transcribeAndDiarize(result.wavFile, enrolled)
                val title = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                val id = repository.saveSession(
                    title = "Dictation $title",
                    durationMs = result.durationMs,
                    wavPath = result.wavFile.absolutePath,
                    turns = analyzed.turns,
                    speakerNames = analyzed.speakerNames,
                    centroids = analyzed.centroids,
                    languageHint = analyzed.languageHint,
                )
                mainHandler.post { statusBanner = null }
                refreshSessions(openId = id)
            } catch (t: Throwable) {
                mainHandler.post {
                    statusBanner = t.message ?: "Failed to finalize recording"
                    mode = DictationViewMode.LIST
                }
            }
        }
    }

    // Lifecycle & thermal monitoring
    DisposableEffect(context) {
        val thermal = ThermalThrottleController(context) { next ->
            mainHandler.post { thermalMode = next }
        }
        thermal.start()
        refreshSessions()
        onDispose {
            thermal.close()
            recorder.stop()
            player.close()
            ioExecutor.shutdownNow()
        }
    }

    // Playback position ticker
    LaunchedEffect(isPlaying, activeBundle) {
        while (isPlaying) {
            positionMs = player.currentPositionMs()
            if (!player.isPlaying()) {
                isPlaying = false
            }
            delay(100L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(atlas.surface)
            .systemBarsPadding()
            .semantics { testTagsAsResourceId = true },
    ) {
        // Top App Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = space.space3, vertical = space.space2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(
                onClick = {
                    if (mode == DictationViewMode.DETAIL) {
                        player.pause()
                        isPlaying = false
                        mode = DictationViewMode.LIST
                    } else if (mode == DictationViewMode.LIVE) {
                        if (isRecording) {
                            recorder.stop()
                            isRecording = false
                        }
                        mode = DictationViewMode.LIST
                    } else {
                        onBackToHome()
                    }
                },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("${context.packageName}:id/dictation_back"),
                colors = StillwaterControls.textButtonColors(),
            ) {
                Text(
                    text = if (mode == DictationViewMode.LIST) {
                        stringResource(R.string.dictation_back)
                    } else {
                        stringResource(R.string.dictation_list_back)
                    },
                    style = type.bodySmall,
                    color = atlas.inkSoft,
                )
            }

            Text(
                text = when (mode) {
                    DictationViewMode.LIST -> stringResource(R.string.dictation_title)
                    DictationViewMode.LIVE -> stringResource(R.string.dictation_live_title)
                    DictationViewMode.DETAIL -> activeBundle?.session?.title
                        ?: stringResource(R.string.dictation_title)
                },
                style = type.title,
                color = atlas.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = space.space2),
            )

            if (mode == DictationViewMode.DETAIL && activeBundle != null) {
                TextButton(
                    onClick = { activeSheet = DictationSheetType.SPEAKERS },
                    modifier = Modifier.minimumInteractiveComponentSize(),
                    colors = StillwaterControls.textButtonColors(),
                ) {
                    Text(
                        stringResource(R.string.dictation_speakers_button),
                        style = type.bodySmall,
                        color = atlas.accent,
                    )
                }
            }
        }
        HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)

        // Optional status or thermal banner
        if (thermalMode != ThermalExecutionMode.NORMAL) {
            Text(
                text = if (thermalMode == ThermalExecutionMode.RECORD_ONLY) {
                    stringResource(R.string.dictation_thermal_record_only)
                } else {
                    stringResource(R.string.dictation_thermal_throttled)
                },
                style = type.bodySmall,
                color = atlas.warn,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(atlas.surfaceRaised)
                    .padding(horizontal = space.space4, vertical = space.space2),
            )
        }
        statusBanner?.let { msg ->
            Text(
                text = msg,
                style = type.bodySmall,
                color = atlas.accent,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(atlas.surfaceRaised)
                    .padding(horizontal = space.space4, vertical = space.space2),
            )
        }

        when (mode) {
            DictationViewMode.LIST -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = space.space4, vertical = space.space3),
                ) {
                    Button(
                        onClick = { mode = DictationViewMode.LIVE },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("${context.packageName}:id/dictation_new_record"),
                        shape = MaterialTheme.shapes.medium,
                        colors = StillwaterControls.buttonColors(),
                    ) {
                        Text(
                            stringResource(R.string.dictation_new_recording),
                            style = type.body.copy(color = atlas.candleInk),
                        )
                    }
                    Spacer(Modifier.height(space.space3))

                    if (sessions.isEmpty()) {
                        Box(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.dictation_empty_sessions),
                                style = type.body,
                                color = atlas.inkMuted,
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(space.space2),
                        ) {
                            items(sessions, key = { it.id }) { session ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                                        .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                                        .clickable { refreshSessions(openId = session.id) }
                                        .padding(space.space3),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = session.title,
                                            style = type.body,
                                            color = atlas.ink,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.width(space.space2))
                                        Text(
                                            text = TranscriptExporter.formatMmSs(session.durationMs),
                                            style = type.mono,
                                            color = atlas.accent,
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "${session.languageHint.uppercase(Locale.US)} • ${session.status}",
                                        style = type.bodySmall,
                                        color = atlas.inkMuted,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            DictationViewMode.LIVE -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = space.space4, vertical = space.space4),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = TranscriptExporter.formatMmSs(liveElapsedMs),
                        style = type.title,
                        color = atlas.ink,
                    )
                    Spacer(Modifier.height(space.space1))
                    Text(
                        text = if (liveSpeechActive) {
                            stringResource(R.string.dictation_vad_speech)
                        } else {
                            stringResource(R.string.dictation_vad_idle)
                        },
                        style = type.bodySmall,
                        color = if (liveSpeechActive) atlas.ok else atlas.inkMuted,
                    )
                    Spacer(Modifier.height(space.space4))

                    // Real-time scrolling waveform
                    val activeColor = atlas.accent
                    val idleColor = atlas.border
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(96.dp)
                            .background(atlas.codeBg, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                            .padding(space.space2),
                    ) {
                        val barW = size.width / liveBars.size.coerceAtLeast(1)
                        liveBars.forEachIndexed { i, v ->
                            val barH = (v * size.height).coerceAtLeast(4f)
                            val top = (size.height - barH) / 2f
                            drawRect(
                                color = if (v > 0.22f) activeColor else idleColor,
                                topLeft = Offset(i * barW + 1f, top),
                                size = Size((barW - 2f).coerceAtLeast(2f), barH),
                            )
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    if (!isRecording) {
                        Button(
                            onClick = { requestStartRecording() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            shape = MaterialTheme.shapes.medium,
                            colors = StillwaterControls.buttonColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_start_recording),
                                style = type.body.copy(color = atlas.candleInk),
                            )
                        }
                    } else {
                        Button(
                            onClick = { stopAndProcessRecording() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            shape = MaterialTheme.shapes.medium,
                            colors = StillwaterControls.buttonColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_stop_and_refine),
                                style = type.body.copy(color = atlas.candleInk),
                            )
                        }
                    }
                }
            }

            DictationViewMode.DETAIL -> {
                val bundle = activeBundle
                if (bundle != null) {
                    val speakerIndexMap = remember(bundle.speakers) {
                        bundle.speakers.mapIndexed { idx, s -> s.speakerId to idx }.toMap()
                    }
                    val speakerNames = remember(bundle.speakers) { bundle.speakerNameMap() }
                    val durationMs = bundle.session.durationMs.coerceAtLeast(1L)
                    val listState = rememberLazyListState()

                    fun seekAudio(targetMs: Long) {
                        val clamped = targetMs.coerceIn(0L, durationMs)
                        val wavFile = File(bundle.session.wavPath)
                        if (wavFile.isFile) {
                            player.load(wavFile)
                            player.seekTo(clamped)
                        }
                        positionMs = clamped
                    }

                    // Compact Sticky Audio Player + Touch-Scrubbable Waveform
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space3, vertical = space.space2)
                            .background(atlas.surfaceRaised, MaterialTheme.shapes.large)
                            .border(1.dp, atlas.border, MaterialTheme.shapes.large)
                            .padding(space.space3),
                    ) {
                        val playedColor = atlas.accent
                        val unplayedColor = atlas.borderStrong
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp)
                                .background(atlas.codeBg, MaterialTheme.shapes.small)
                                .border(1.dp, atlas.borderSubtle, MaterialTheme.shapes.small)
                                .pointerInput(durationMs) {
                                    detectTapGestures { offset ->
                                        val ratio = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        seekAudio((ratio * durationMs).toLong())
                                    }
                                }
                                .pointerInput(durationMs) {
                                    detectHorizontalDragGestures { change, _ ->
                                        change.consume()
                                        val ratio = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        seekAudio((ratio * durationMs).toLong())
                                    }
                                }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                        ) {
                            val count = waveformBars.size.coerceAtLeast(1)
                            val barW = size.width / count
                            val progress = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                            for (i in 0 until count) {
                                val barRatio = i.toFloat() / count.toFloat()
                                val barH = (waveformBars[i] * size.height).coerceAtLeast(4f)
                                val top = (size.height - barH) / 2f
                                drawRect(
                                    color = if (barRatio <= progress) playedColor else unplayedColor,
                                    topLeft = Offset(i * barW + 1f, top),
                                    size = Size((barW - 2f).coerceAtLeast(2f), barH),
                                )
                            }
                            val playheadX = progress * size.width
                            drawLine(
                                color = playedColor,
                                start = Offset(playheadX, 0f),
                                end = Offset(playheadX, size.height),
                                strokeWidth = 3f,
                            )
                        }

                        Spacer(Modifier.height(space.space2))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(space.space1),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(space.space1),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(
                                    onClick = {
                                        val wavFile = File(bundle.session.wavPath)
                                        if (isPlaying) {
                                            player.pause()
                                            isPlaying = false
                                        } else if (player.load(wavFile)) {
                                            player.seekTo(positionMs)
                                            player.play()
                                            isPlaying = true
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    shape = MaterialTheme.shapes.small,
                                    colors = StillwaterControls.buttonColors(),
                                ) {
                                    Text(
                                        text = if (isPlaying) {
                                            stringResource(R.string.dictation_pause)
                                        } else {
                                            stringResource(R.string.dictation_play)
                                        },
                                        style = type.bodySmall.copy(color = atlas.candleInk),
                                    )
                                }
                                OutlinedButton(
                                    onClick = { seekAudio(positionMs - 5_000L) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, atlas.border),
                                    colors = StillwaterControls.outlinedColors(),
                                ) {
                                    Text("-5s", style = type.bodySmall)
                                }
                                OutlinedButton(
                                    onClick = { seekAudio(positionMs + 5_000L) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, atlas.border),
                                    colors = StillwaterControls.outlinedColors(),
                                ) {
                                    Text("+5s", style = type.bodySmall)
                                }
                                OutlinedButton(
                                    onClick = {
                                        playbackSpeed = when {
                                            playbackSpeed < 1.25f -> 1.5f
                                            playbackSpeed < 1.75f -> 2.0f
                                            else -> 1.0f
                                        }
                                        player.setSpeed(playbackSpeed)
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, atlas.border),
                                    colors = StillwaterControls.outlinedColors(),
                                ) {
                                    Text(
                                        String.format(Locale.US, "%.1fx", playbackSpeed),
                                        style = type.mono,
                                    )
                                }
                            }
                            Text(
                                text = "${TranscriptExporter.formatMmSs(positionMs)} / ${TranscriptExporter.formatMmSs(durationMs)}",
                                style = type.mono,
                                color = atlas.inkSoft,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        }
                    }

                    // Speaker Filter Chips + Search Toggle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space3, vertical = space.space1),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(space.space1),
                        ) {
                            OutlinedButton(
                                onClick = { selectedSpeakerId = null },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                shape = CircleShape,
                                border = BorderStroke(
                                    1.dp,
                                    if (selectedSpeakerId == null) atlas.accent else atlas.border,
                                ),
                                colors = StillwaterControls.outlinedColors(),
                            ) {
                                Text(
                                    stringResource(R.string.dictation_filter_all),
                                    style = type.bodySmall,
                                    color = if (selectedSpeakerId == null) atlas.accent else atlas.inkSoft,
                                )
                            }
                            bundle.speakers.forEach { sp ->
                                val active = selectedSpeakerId == sp.speakerId
                                OutlinedButton(
                                    onClick = {
                                        selectedSpeakerId = if (active) null else sp.speakerId
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    shape = CircleShape,
                                    border = BorderStroke(
                                        1.dp,
                                        if (active) atlas.accent else atlas.border,
                                    ),
                                    colors = StillwaterControls.outlinedColors(),
                                ) {
                                    Text(
                                        sp.displayName,
                                        style = type.bodySmall,
                                        color = if (active) atlas.accent else atlas.inkSoft,
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = { searchVisible = !searchVisible },
                            modifier = Modifier.minimumInteractiveComponentSize(),
                            colors = StillwaterControls.textButtonColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_search_button),
                                style = type.bodySmall,
                                color = atlas.inkSoft,
                            )
                        }
                    }

                    if (searchVisible) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            placeholder = {
                                Text(
                                    stringResource(R.string.dictation_search_hint),
                                    style = type.bodySmall,
                                    color = atlas.inkMuted,
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = space.space3, vertical = space.space1),
                        )
                    }

                    // Scrollable Transcript Turn List (Synced with Audio)
                    val filteredTurns = remember(bundle.turns, selectedSpeakerId, searchQuery) {
                        val q = searchQuery.trim().lowercase(Locale.US)
                        bundle.turns.filter { t ->
                            val spkOk = selectedSpeakerId == null || t.speakerId == selectedSpeakerId
                            val qOk = q.isEmpty() ||
                                t.text.lowercase(Locale.US).contains(q) ||
                                (speakerNames[t.speakerId]?.lowercase(Locale.US)?.contains(q) == true)
                            spkOk && qOk
                        }
                    }

                    val activeTurnIndex = filteredTurns.indexOfFirst {
                        positionMs in it.startMs..it.endMs
                    }
                    LaunchedEffect(activeTurnIndex) {
                        if (activeTurnIndex >= 0 && isPlaying) {
                            listState.animateScrollToItem(activeTurnIndex)
                        }
                    }

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = space.space3),
                        verticalArrangement = Arrangement.spacedBy(space.space2),
                        contentPadding = PaddingValues(vertical = space.space2),
                    ) {
                        items(filteredTurns, key = { it.id }) { turn ->
                            val isActive = positionMs in turn.startMs..turn.endMs
                            val spkIdx = speakerIndexMap[turn.speakerId] ?: 0
                            val spkName = speakerNames[turn.speakerId] ?: turn.speakerId
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (isActive) atlas.surfaceGlow else atlas.surfaceRaised,
                                        MaterialTheme.shapes.medium,
                                    )
                                    .border(
                                        1.dp,
                                        if (isActive) atlas.accent else atlas.border,
                                        MaterialTheme.shapes.medium,
                                    )
                                    .clickable { seekAudio(turn.startMs) }
                                    .padding(space.space3),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(space.space1),
                                    ) {
                                        Box(
                                            Modifier
                                                .size(8.dp)
                                                .background(speakerAccentColor(spkIdx), CircleShape),
                                        )
                                        Text(spkName, style = type.label, color = atlas.ink)
                                        if (turn.overlapSpeakerId != null) {
                                            Text(
                                                text = stringResource(R.string.dictation_overlap_badge),
                                                style = type.bodySmall,
                                                color = atlas.warn,
                                            )
                                        }
                                    }
                                    Text(
                                        text = TranscriptExporter.formatMmSs(turn.startMs),
                                        style = type.mono,
                                        color = atlas.inkMuted,
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(turn.text, style = type.body, color = atlas.inkSoft)
                            }
                        }
                    }

                    // Sticky Mobile Action Dock (Bottom Sheets: Summarize / Agent / Export)
                    HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(atlas.surface)
                            .padding(horizontal = space.space3, vertical = space.space2),
                        horizontalArrangement = Arrangement.spacedBy(space.space2),
                        verticalArrangement = Arrangement.spacedBy(space.space1),
                    ) {
                        OutlinedButton(
                            onClick = { activeSheet = DictationSheetType.SUMMARY },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, atlas.border),
                            colors = StillwaterControls.outlinedColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_action_summarize),
                                style = type.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = { activeSheet = DictationSheetType.AGENT },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, atlas.border),
                            colors = StillwaterControls.outlinedColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_action_agent),
                                style = type.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = { activeSheet = DictationSheetType.EXPORT },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, atlas.border),
                            colors = StillwaterControls.outlinedColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_action_export),
                                style = type.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // Active Bottom Sheet
                    activeSheet?.let { sheet ->
                        DictationActionSheet(
                            type = sheet,
                            bundle = bundle,
                            onDismiss = { activeSheet = null },
                            onOpenInChat = { prompt ->
                                activeSheet = null
                                DictationFileHandoff.openInHanamiChatWithContext(context, bundle, prompt)
                            },
                            onExportFile = { format, _, content ->
                                activeSheet = null
                                val file = DictationFileHandoff.writeExportFile(
                                    context,
                                    bundle.session.title,
                                    format,
                                    content,
                                )
                                DictationFileHandoff.shareExportFile(
                                    context,
                                    file,
                                    format,
                                    context.getString(R.string.dictation_sheet_export_title),
                                )
                            },
                            onSaveSpeakerNames = { updated ->
                                activeSheet = null
                                ioExecutor.execute {
                                    try {
                                        updated.forEach { (id, name) ->
                                            repository.renameSpeaker(bundle.session.id, id, name)
                                        }
                                        refreshSessions(openId = bundle.session.id)
                                    } catch (t: Throwable) {
                                        mainHandler.post { statusBanner = t.message }
                                    }
                                }
                            },
                            onMergeSpeakers = { src, dst ->
                                activeSheet = null
                                ioExecutor.execute {
                                    try {
                                        repository.mergeSpeakers(bundle.session.id, src, dst)
                                        refreshSessions(openId = bundle.session.id)
                                    } catch (t: Throwable) {
                                        mainHandler.post { statusBanner = t.message }
                                    }
                                }
                            },
                            onEnrollSpeaker = { speaker ->
                                ioExecutor.execute {
                                    try {
                                        repository.enrollSpeaker(bundle.session.id, speaker)
                                        refreshSessions(openId = bundle.session.id)
                                    } catch (t: Throwable) {
                                        mainHandler.post { statusBanner = t.message }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
