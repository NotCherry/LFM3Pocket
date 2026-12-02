package com.notcherry.lfm3pocket;

import java.util.Locale;

/**
 * Opt-in GPU offload backend selection (ADR 0051 Vulkan, ADR 0052 Qualcomm Adreno OpenCL).
 * Defaults to {@link #OFF} (CPU-only) so GPU drivers and backend plugins are never touched
 * unless explicitly requested by the user.
 */
public enum GpuBackend {
    /** CPU-only execution (default). */
    OFF("off", 0),
    /** Opt-in Vulkan GPU offload (Android 10+ / Vulkan 1.1+, Mali coopmat auto-tuned). */
    VULKAN("vulkan", 1),
    /** Opt-in Qualcomm Adreno OpenCL offload (strictly gated to verified Adreno 750/810/830/840+ GPUs). */
    OPENCL("opencl", 2);

    private final String wire;
    private final int nativeMode;

    GpuBackend(String wire, int nativeMode) {
        this.wire = wire;
        this.nativeMode = nativeMode;
    }

    public String wireName() {
        return wire;
    }

    public int nativeMode() {
        return nativeMode;
    }

    public boolean isEnabled() {
        return this != OFF;
    }

    public static GpuBackend fromWire(String raw) {
        if (raw == null) return OFF;
        String normalized = raw.trim().toLowerCase(Locale.US);
        for (GpuBackend backend : values()) {
            if (backend.wire.equals(normalized)) return backend;
        }
        return OFF;
    }

    public static GpuBackend fromLegacyToggle(boolean gpuOffload) {
        return gpuOffload ? VULKAN : OFF;
    }
}
