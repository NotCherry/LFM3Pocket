package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * Opt-in GPU offload backend selection (ADR 0051 Vulkan, ADR 0052 Qualcomm Adreno OpenCL).
 * Defaults to [OFF] (CPU-only) so GPU drivers and backend plugins are never touched
 * unless explicitly requested by the user.
 */
enum class GpuBackend(
    private val wire: String,
    private val nativeMode: Int,
) {
    /** CPU-only execution (default). */
    OFF("off", 0),

    /** Opt-in Vulkan GPU offload (Android 10+ / Vulkan 1.1+, Mali coopmat auto-tuned). */
    VULKAN("vulkan", 1),

    /** Opt-in Qualcomm Adreno OpenCL offload (strictly gated to verified Adreno 750/810/830/840+ GPUs). */
    OPENCL("opencl", 2),
    ;

    fun wireName(): String = wire

    fun nativeMode(): Int = nativeMode

    fun isEnabled(): Boolean = this != OFF

    companion object {
        @JvmStatic
        fun fromWire(raw: String?): GpuBackend {
            val normalized = raw?.trim { it <= ' ' }?.lowercase(Locale.US) ?: return OFF
            return entries.firstOrNull { it.wire == normalized } ?: OFF
        }

        @JvmStatic
        fun fromLegacyToggle(gpuOffload: Boolean): GpuBackend =
            if (gpuOffload) VULKAN else OFF
    }
}
