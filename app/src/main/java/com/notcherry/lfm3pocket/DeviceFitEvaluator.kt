package com.notcherry.lfm3pocket

import android.content.Context
import android.os.Build
import android.os.StatFs

/** CPU instruction-set tier relevant to Hanami's dynamic ARM64 CPU backend (ADR 0048). */
enum class CpuTier {
    ARM64_I8MM,
    ARM64_DOTPROD,
    ARM64_BASELINE,
    X86_64_EMULATOR,
    UNSUPPORTED,
}

/** Pure, Android-free hardware snapshot evaluated before offering a model download. */
data class DeviceCapabilities(
    val totalRamMb: Long,
    val availRamMb: Long,
    val lowMemory: Boolean,
    val freeStorageBytes: Long,
    val cpuTier: CpuTier,
    /** Bytes already persisted in `.partial` or completed files for an in-progress resume. */
    val existingPartialBytes: Long = 0L,
)

/** Why a device cannot safely download/load any recommended variant. */
enum class BlockReason {
    UNSUPPORTED_ARCH,
    INSUFFICIENT_RAM,
    INSUFFICIENT_STORAGE,
}

/** Why the evaluator fell back from the preferred variant to the compact text-only model. */
enum class RamFallbackReason {
    TIGHT_TOTAL_RAM,
    LOW_AVAILABLE_RAM,
}

/** Pre-download device-fit verdict shown on the empty chat state and in Settings. */
sealed interface FitVerdict {
    data class Recommended(
        val variant: RecommendedModelVariant,
        val cpuSlowWarning: Boolean,
    ) : FitVerdict

    data class TightRamFallback(
        val variant: RecommendedModelVariant,
        val reason: RamFallbackReason,
        val cpuSlowWarning: Boolean,
    ) : FitVerdict

    data class TightStorageFallback(
        val variant: RecommendedModelVariant,
        val preferredVariant: RecommendedModelVariant,
        val requiredBytesForPreferred: Long,
        val availableBytes: Long,
        val cpuSlowWarning: Boolean,
    ) : FitVerdict

    data class Blocked(
        val reason: BlockReason,
        val requiredRamMb: Long = 0L,
        val totalRamMb: Long = 0L,
        val requiredStorageBytes: Long = 0L,
        val availableStorageBytes: Long = 0L,
    ) : FitVerdict
}

/**
 * Pure device-fit guard mapping hardware capabilities to the safest recommended
 * LFM3/LFM3-Omni pack.
 *
 * RAM thresholds account for typical Android kernel/GPU carveouts (e.g. a
 * nominal 6 GB device reports ~5,400–5,800 MB; 4 GB reports ~3,600–4,096 MB;
 * 12 GB reports ~11,200–11,800 MB).
 */
@Suppress("ReturnCount")
object DeviceFitEvaluator {
    private const val LOW_AVAIL_RAM_OMNI_THRESHOLD_MB: Long = 2_200L

    fun evaluate(caps: DeviceCapabilities): FitVerdict {
        if (caps.cpuTier == CpuTier.UNSUPPORTED) {
            return FitVerdict.Blocked(reason = BlockReason.UNSUPPORTED_ARCH)
        }
        val slowCpu = caps.cpuTier == CpuTier.ARM64_BASELINE ||
            caps.cpuTier == CpuTier.X86_64_EMULATOR
        val smallest = RecommendedModelManifest.TEXT_QAD_Q4_0
        if (caps.totalRamMb < smallest.minTightRamMb) {
            return FitVerdict.Blocked(
                reason = BlockReason.INSUFFICIENT_RAM,
                requiredRamMb = smallest.minTightRamMb,
                totalRamMb = caps.totalRamMb,
            )
        }
        val ramFallback = ramFallbackReason(caps)
        if (ramFallback != null) {
            return evaluateTightRam(caps, smallest, ramFallback, slowCpu)
        }
        return evaluateComfortableRam(caps, slowCpu)
    }

    fun requiredStorageBytes(
        variant: RecommendedModelVariant,
        existingPartialBytes: Long = 0L,
    ): Long {
        val remaining = (variant.totalBytes - existingPartialBytes.coerceAtLeast(0L)).coerceAtLeast(0L)
        return remaining + RecommendedModelManifest.STORAGE_HEADROOM_BYTES
    }

    fun classifyCpuTier(supportedAbis: List<String>, cpuFeatures: String): CpuTier {
        val hasArm64 = supportedAbis.any { it.equals("arm64-v8a", ignoreCase = true) }
        if (hasArm64) {
            return when {
                CpuTopology.hasI8mm(cpuFeatures) -> CpuTier.ARM64_I8MM
                CpuTopology.hasDotProd(cpuFeatures) -> CpuTier.ARM64_DOTPROD
                else -> CpuTier.ARM64_BASELINE
            }
        }
        val hasX8664 = supportedAbis.any { it.equals("x86_64", ignoreCase = true) }
        return if (hasX8664) CpuTier.X86_64_EMULATOR else CpuTier.UNSUPPORTED
    }

    private fun ramFallbackReason(caps: DeviceCapabilities): RamFallbackReason? {
        val omni = RecommendedModelManifest.OMNI_Q4_K_M
        if (caps.totalRamMb < omni.minRecommendedRamMb) {
            return RamFallbackReason.TIGHT_TOTAL_RAM
        }
        val lowAvail = caps.lowMemory &&
            caps.availRamMb > 0L &&
            caps.availRamMb < LOW_AVAIL_RAM_OMNI_THRESHOLD_MB
        return if (lowAvail) RamFallbackReason.LOW_AVAILABLE_RAM else null
    }

    private fun evaluateTightRam(
        caps: DeviceCapabilities,
        smallest: RecommendedModelVariant,
        reason: RamFallbackReason,
        slowCpu: Boolean,
    ): FitVerdict {
        val needed = requiredStorageBytes(smallest, caps.existingPartialBytes)
        if (caps.freeStorageBytes < needed) {
            return FitVerdict.Blocked(
                reason = BlockReason.INSUFFICIENT_STORAGE,
                requiredStorageBytes = needed,
                availableStorageBytes = caps.freeStorageBytes,
            )
        }
        return FitVerdict.TightRamFallback(
            variant = smallest,
            reason = reason,
            cpuSlowWarning = slowCpu,
        )
    }

    private fun evaluateComfortableRam(
        caps: DeviceCapabilities,
        slowCpu: Boolean,
    ): FitVerdict {
        val eligible = RecommendedModelManifest.ALL_BY_PREFERENCE.filter {
            caps.totalRamMb >= it.minRecommendedRamMb
        }
        val preferred = eligible.first()
        val chosen = eligible.firstOrNull {
            caps.freeStorageBytes >= requiredStorageBytes(it, caps.existingPartialBytes)
        }
        if (chosen == null) {
            val smallestNeeded = requiredStorageBytes(eligible.last(), caps.existingPartialBytes)
            return FitVerdict.Blocked(
                reason = BlockReason.INSUFFICIENT_STORAGE,
                requiredStorageBytes = smallestNeeded,
                availableStorageBytes = caps.freeStorageBytes,
            )
        }
        if (chosen.id == preferred.id) {
            return FitVerdict.Recommended(variant = chosen, cpuSlowWarning = slowCpu)
        }
        return FitVerdict.TightStorageFallback(
            variant = chosen,
            preferredVariant = preferred,
            requiredBytesForPreferred = requiredStorageBytes(preferred, caps.existingPartialBytes),
            availableBytes = caps.freeStorageBytes,
            cpuSlowWarning = slowCpu,
        )
    }
}

/** Reads live [DeviceCapabilities] using Hanami's existing platform helpers. */
@Suppress("TooGenericExceptionCaught")
object DeviceCapabilitiesReader {
    fun read(context: Context, existingPartialBytes: Long = 0L): DeviceCapabilities {
        val mem = DeviceResourceMonitor.sample(context)
        val freeBytes = try {
            StatFs(context.filesDir.absolutePath).availableBytes
        } catch (_: Throwable) {
            0L
        }
        val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        val tier = DeviceFitEvaluator.classifyCpuTier(abis, CpuTopology.cpuFeatures())
        return DeviceCapabilities(
            totalRamMb = mem.totalRamMb,
            availRamMb = mem.availRamMb,
            lowMemory = mem.lowMemory,
            freeStorageBytes = freeBytes.coerceAtLeast(0L),
            cpuTier = tier,
            existingPartialBytes = existingPartialBytes.coerceAtLeast(0L),
        )
    }
}
