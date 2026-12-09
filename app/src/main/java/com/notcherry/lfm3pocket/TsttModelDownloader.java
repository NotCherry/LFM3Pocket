package com.notcherry.lfm3pocket;

import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/** Downloads a pinned spelabs-ai/tstt model from GitHub Releases on explicit user action. */
public final class TsttModelDownloader {
    public interface UiCallbacks {
        void onProgress(String name, long written, long total);
        void onDone(File modelFile);
        void onError(String message);
        void onCancelled();
    }

    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean();
    private static final CopyOnWriteArraySet<UiCallbacks> BOUND_UIS = new CopyOnWriteArraySet<>();
    private static volatile String pendingBackgroundError;

    private final TsttModelStore store;
    private final ModelFetcher fetcher;
    private final LongSupplier clock;

    public TsttModelDownloader(TsttModelStore store) {
        this(store, TsttModelDownloader::fetchFromGitHubRelease, System::currentTimeMillis);
    }

    TsttModelDownloader(TsttModelStore store, ModelFetcher fetcher, LongSupplier clock) {
        this.store = store;
        this.fetcher = fetcher;
        this.clock = clock;
    }

    public static boolean isDownloading() {
        return IN_FLIGHT.get()
                || ModelDownloadCoordinator.isActiveOrQueued(ModelDownloadKind.TSTT);
    }

    static void resetInFlightForTests() {
        IN_FLIGHT.set(false);
    }

    static void clearBoundUiForTests() {
        BOUND_UIS.clear();
    }

    public static void bindUi(UiCallbacks callbacks) {
        if (callbacks != null) BOUND_UIS.add(callbacks);
    }

    public static void unbindUi(UiCallbacks callbacks) {
        if (callbacks != null) BOUND_UIS.remove(callbacks);
    }

    static void notifyUiProgress(String name, long written, long total) {
        for (UiCallbacks ui : BOUND_UIS) {
            ui.onProgress(name, written, total);
        }
    }

    static void notifyUiDone(File modelFile) {
        if (!BOUND_UIS.isEmpty()) {
            for (UiCallbacks ui : BOUND_UIS) {
                ui.onDone(modelFile);
            }
        } else {
            pendingBackgroundError = null;
        }
    }

    static void notifyUiError(String message) {
        if (!BOUND_UIS.isEmpty()) {
            for (UiCallbacks ui : BOUND_UIS) {
                ui.onError(message);
            }
        } else {
            pendingBackgroundError = message;
        }
    }

    static void notifyUiCancelled() {
        for (UiCallbacks ui : BOUND_UIS) {
            ui.onCancelled();
        }
        pendingBackgroundError = null;
    }

    public static String consumePendingBackgroundError() {
        String message = pendingBackgroundError;
        pendingBackgroundError = null;
        return message;
    }

    static void resetPendingBackgroundErrorForTests() {
        pendingBackgroundError = null;
    }

    /**
     * Writes the pinned variant to {@code partialFile} with SHA-256 verification (no atomic install).
     * Used by {@link ModelDownloadCoordinator}; does not manage single-flight.
     */
    void fetchToPartial(TsttModelManifest.Variant variant, File partial,
                        CactusWhistleModelDownloader.Progress progress,
                        ModelDownloadCancelToken cancel) throws Exception {
        TsttModelManifest.Variant v = variant == null ? TsttModelManifest.Variant.TINY : variant;
        fetcher.fetch(v, partial, wrapProgress(progress), clock, cancel);
    }

    /** Synchronous download for JVM tests; returns false if already in flight. */
    boolean download(TsttModelManifest.Variant variant, CactusWhistleModelDownloader.Progress progress) {
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            return false;
        }
        try {
            downloadBody(variant, progress);
            return true;
        } finally {
            IN_FLIGHT.set(false);
        }
    }

    private void downloadBody(TsttModelManifest.Variant variant, CactusWhistleModelDownloader.Progress progress) {
        TsttModelManifest.Variant v = variant == null ? TsttModelManifest.Variant.TINY : variant;
        File target = store.modelFile(v);
        File temp = store.partialFile(v);
        try {
            store.directory().mkdirs();
            fetcher.fetch(v, temp, wrapProgress(progress), clock, null);
            Files.move(temp.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            store.markComplete(v);
            store.persistDownloadedModelSelection(v);
            if (progress != null) progress.onDone(target);
            notifyUiDone(target);
        } catch (Exception failed) {
            store.discardPartial(v);
            String message = failed.getMessage() == null ? failed.toString() : failed.getMessage();
            if (progress != null) progress.onError(message);
            notifyUiError(message);
        }
    }

    private CactusWhistleModelDownloader.Progress wrapProgress(CactusWhistleModelDownloader.Progress progress) {
        return new CactusWhistleModelDownloader.Progress() {
            @Override public void onFile(String name, long written, long total) {
                if (progress != null) progress.onFile(name, written, total);
                notifyUiProgress(name, written, total);
            }
            @Override public void onDone(File modelFile) { }
            @Override public void onError(String message) { }
        };
    }

    interface ModelFetcher {
        void fetch(TsttModelManifest.Variant variant, File target,
                   CactusWhistleModelDownloader.Progress progress, LongSupplier clock,
                   ModelDownloadCancelToken cancel) throws Exception;
    }

    private static void fetchFromGitHubRelease(TsttModelManifest.Variant variant, File target,
                                               CactusWhistleModelDownloader.Progress progress,
                                               LongSupplier clock,
                                               ModelDownloadCancelToken cancel) throws Exception {
        URL url = new URL(variant.downloadUrl());
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(true);
        connection.setConnectTimeout(30_000);
        connection.setReadTimeout(120_000);
        try {
            if (cancel != null) cancel.bindHttpConnection(connection);
            connection.connect();
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException(variant.fileName + ": HTTP " + code);
            }
            long total = connection.getContentLengthLong();
            if (total <= 0L) total = variant.expectedBytes;
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            try (InputStream input = connection.getInputStream()) {
                CactusWhistleModelDownloader.writeAndVerifySha256(
                        input, variant.sha256, variant.fileName, target, total, progress, clock, cancel);
            }
        } finally {
            connection.disconnect();
        }
    }
}
