package com.notcherry.lfm3pocket;

import android.content.Context;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** tstt download task wired to {@link TsttModelStore} and manifest pins. */
public final class TsttModelDownloadTask implements ModelDownloadTask {
    private final TsttModelStore store;
    private final TsttModelDownloader downloader;
    private final TsttModelManifest.Variant variant;

    public TsttModelDownloadTask(Context context) {
        this(new TsttModelStore(context), new RuntimePreferences(context).tsttModelVariant());
    }

    TsttModelDownloadTask(TsttModelStore store, TsttModelManifest.Variant variant) {
        this(store, new TsttModelDownloader(store), variant);
    }

    TsttModelDownloadTask(TsttModelStore store, TsttModelDownloader downloader,
                          TsttModelManifest.Variant variant) {
        this.store = store;
        this.downloader = downloader;
        this.variant = variant == null ? TsttModelManifest.Variant.TINY : variant;
    }

    @Override public ModelDownloadKind kind() { return ModelDownloadKind.TSTT; }

    @Override public long expectedBytes() { return variant.expectedBytes; }

    @Override public String progressFileName() { return variant.fileName; }

    @Override public File partialFile() { return store.partialFile(variant); }

    @Override public void discardPartialOnly() { store.discardPartial(variant); }

    @Override public void execute(CactusWhistleModelDownloader.Progress progress, ModelDownloadCancelToken cancel)
            throws Exception {
        File target = store.modelFile(variant);
        File temp = store.partialFile(variant);
        store.directory().mkdirs();
        downloader.fetchToPartial(variant, temp, progress, cancel);
        cancel.throwIfCancelled();
        TsttBridge.resetLoadedModel();
        Files.move(temp.toPath(), target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
        store.markComplete(variant);
        store.persistDownloadedModelSelection(variant);
        if (progress != null) progress.onDone(target);
        notifyUiDone(target);
    }

    @Override public void notifyUiDone(File modelFile) {
        TsttModelDownloader.notifyUiDone(modelFile);
    }

    @Override public void notifyUiError(String message) {
        TsttModelDownloader.notifyUiError(message);
    }

    @Override public void notifyUiCancelled() {
        TsttModelDownloader.notifyUiCancelled();
    }

    @Override public void notifyUiProgress(String name, long written, long total) {
        TsttModelDownloader.notifyUiProgress(name, written, total);
    }
}
