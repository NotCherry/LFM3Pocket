package com.notcherry.lfm3pocket;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Optional on-device STT provider backed by the spelabs-ai/tstt C99 engine. */
public final class TsttSttProvider implements SttProvider {
    @Override public SpeechInputMode mode() { return SpeechInputMode.TSTT_STT; }

    @Override public String displayName(Context context) {
        return context == null ? "tstt STT" : context.getString(R.string.speech_input_tstt);
    }

    @Override public SttAvailability availability(Context context) {
        String modelPath = new RuntimePreferences(context).tsttModelPath();
        SttAvailability nativeAvail = TsttBridge.availability(modelPath);
        if (!nativeAvail.available) return nativeAvail;
        return SttAvailability.ready();
    }

    @Override public SttResult transcribe(Context context, File wavFile, AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) return SttResult.cancelled();
        if (context == null) {
            return SttResult.unavailable("tstt STT is unavailable");
        }
        if (wavFile == null || !wavFile.isFile()) {
            return SttResult.error("Voice recording is unavailable");
        }
        String modelPath = new RuntimePreferences(context).tsttModelPath();
        SttAvailability avail = TsttBridge.availability(modelPath);
        if (!avail.available) return SttResult.unavailable(avail.message);
        try {
            float[] pcm = CactusWhistleSttProvider.readWav16kMonoFloat(wavFile);
            if (cancelled != null && cancelled.get()) return SttResult.cancelled();
            if (pcm.length == 0) return SttResult.empty("No speech detected");
            return TsttBridge.transcribe(modelPath, pcm, cancelled);
        } catch (IOException e) {
            return SttResult.error("Could not read voice recording: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            return SttResult.error(e.getMessage());
        } catch (Throwable t) {
            return SttResult.error("tstt transcription failed: " + t.getMessage());
        }
    }
}
