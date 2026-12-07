package com.notcherry.lfm3pocket;

import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;

/**
 * Abstraction over a GGUF file source: either a private filesystem path or an already-open
 * SAF {@link ExternalModelStore.Opened} descriptor. Avoids reopening {@code /proc/self/fd/N} by path.
 */
final class ModelFileSource {
    final String path;
    final ExternalModelStore.Opened external;

    private ModelFileSource(String path, ExternalModelStore.Opened external) {
        this.path = path == null ? "" : path;
        this.external = external;
    }

    static ModelFileSource localFile(String path) {
        return new ModelFileSource(path, null);
    }

    static ModelFileSource external(ExternalModelStore.Opened opened) {
        if (opened == null) return new ModelFileSource("", null);
        return new ModelFileSource(opened.path, opened);
    }

    boolean isEmpty() {
        return external == null && path.isEmpty();
    }

    boolean isExternal() {
        return external != null;
    }

    int fd() {
        return external != null ? external.fd : -1;
    }

    long sizeBytes() {
        if (external != null) return external.statSize();
        if (path.isEmpty()) return -1L;
        File file = new File(path);
        return file.isFile() ? file.length() : -1L;
    }

    GgufSelection.MetadataSummary inspectSummary() throws IOException {
        final GgufSelection.MetadataSummary[] out = new GgufSelection.MetadataSummary[1];
        withChannel(this, channel -> out[0] = GgufSelection.inspectSummary(channel));
        return out[0];
    }

    GgufSelection.MetadataSummary safeInspectSummary() {
        try {
            return isEmpty() ? null : inspectSummary();
        } catch (Exception ignored) {
            return null;
        }
    }

    static void validatePair(ModelFileSource model, ModelFileSource projector) throws IOException {
        withChannel(model, modelCh -> {
            if (projector == null || projector.isEmpty()) {
                GgufSelection.validate(modelCh, null);
                return;
            }
            withChannel(projector, projCh -> GgufSelection.validate(modelCh, projCh));
        });
    }

    private interface ChannelConsumer {
        void accept(FileChannel channel) throws IOException;
    }

    private static void withChannel(ModelFileSource source, ChannelConsumer consumer) throws IOException {
        if (source == null || source.isEmpty()) {
            throw new IOException("Selected GGUF is missing or unreadable");
        }
        if (source.external != null) {
            try (ParcelFileDescriptor.AutoCloseInputStream in = source.external.openDupInputStream()) {
                consumer.accept(in.getChannel());
            }
            return;
        }
        File file = new File(source.path);
        if (!file.isFile()) {
            throw new IOException("Selected GGUF is missing or unreadable");
        }
        try (FileChannel channel = FileChannel.open(file.toPath(), StandardOpenOption.READ)) {
            consumer.accept(channel);
        }
    }
}
