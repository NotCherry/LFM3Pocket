@file:Suppress("ReturnCount", "LongParameterList")
package com.notcherry.lfm3pocket

/**
 * Model-pack manifest structure for the optional PaddleOCR quality pack
 * (spec section 5). Prep state only: **no file is pinned yet**.
 *
 * The runtime choice (ONNX Runtime Mobile vs NCNN vs Paddle Lite, ADR 0072
 * draft) decides file formats, so this manifest deliberately carries slot
 * structure with null pin fields instead of invented names, URLs, sizes, or
 * hashes. A slot becomes downloadable only when a real upstream file has
 * been fetched, hashed, and recorded here in the same change that updates
 * the ADR — the Mirage/Whistle pin pattern (ADR 0071, ADR 0021). Until
 * then [isPinned] is false and every consumer must report the pack as
 * pin-required/unavailable; there is no download path to fall through to.
 */
enum class PaddleOcrPackRole {
    DETECTION,
    RECOGNITION_LATIN,
    RECOGNITION_GENERIC,
    DICTIONARY,
}

/**
 * One file slot in the pack. Pin fields stay null until the real file is
 * verified; a partially filled slot is a pin problem, never a download.
 */
data class PaddleOcrPackFile(
    val slotId: String,
    val role: PaddleOcrPackRole,
    val fileName: String? = null,
    val sourceUrl: String? = null,
    val sha256: String? = null,
    val expectedBytes: Long? = null,
) {
    init {
        require(slotId.isNotBlank() && '/' !in slotId && '\\' !in slotId) {
            "OCR pack slot id must be a plain name: $slotId"
        }
        require(fileName == null || (fileName.isNotBlank() && '/' !in fileName && '\\' !in fileName)) {
            "OCR pack file name must be a plain name: $fileName"
        }
    }

    val isPinned: Boolean
        get() = fileName != null &&
            sourceUrl != null &&
            sha256 != null &&
            expectedBytes != null &&
            pinProblems().isEmpty()

    /** Human-readable reasons this slot cannot be downloaded yet. */
    fun pinProblems(): List<String> {
        val problems = ArrayList<String>()
        if (fileName.isNullOrBlank()) problems.add("$slotId: file name not pinned")
        if (sourceUrl.isNullOrBlank()) {
            problems.add("$slotId: source URL not pinned")
        } else if (!sourceUrl.startsWith("https://")) {
            problems.add("$slotId: source URL must be https")
        }
        if (sha256.isNullOrBlank()) {
            problems.add("$slotId: SHA-256 not pinned")
        } else if (!SHA256_FORMAT.matches(sha256)) {
            problems.add("$slotId: SHA-256 must be 64 lowercase hex characters")
        }
        if (expectedBytes == null) {
            problems.add("$slotId: expected size not pinned")
        } else if (expectedBytes <= 0L) {
            problems.add("$slotId: expected size must be positive")
        }
        return problems
    }

    companion object {
        val SHA256_FORMAT: Regex = Regex("[0-9a-f]{64}")
    }
}

object PaddleOcrModelManifest {
    const val ENGINE: String = "PaddleOCR"

    /** Target family from the spec; the exact revision is a pin-time choice. */
    const val MODEL_FAMILY: String = "PP-OCRv5 mobile"

    /** Spec section 5 target: detection + latin recognition + dictionary. */
    const val TARGET_MAX_PACK_BYTES: Long = 15L * 1024L * 1024L

    /** Roles a usable pack must contain; generic recognition stays optional. */
    val REQUIRED_ROLES: Set<PaddleOcrPackRole> = setOf(
        PaddleOcrPackRole.DETECTION,
        PaddleOcrPackRole.RECOGNITION_LATIN,
        PaddleOcrPackRole.DICTIONARY,
    )

    /**
     * Slot structure with every pin field null. Do not fill these from
     * documentation or memory: only from a downloaded, hashed real file.
     */
    val FILES: List<PaddleOcrPackFile> = listOf(
        PaddleOcrPackFile(slotId = "det", role = PaddleOcrPackRole.DETECTION),
        PaddleOcrPackFile(slotId = "rec-latin", role = PaddleOcrPackRole.RECOGNITION_LATIN),
        PaddleOcrPackFile(slotId = "dict-latin", role = PaddleOcrPackRole.DICTIONARY),
    )

    /** True only when every required slot carries a complete, valid pin. */
    val isPinned: Boolean get() = pinProblems(FILES).isEmpty()

    /** Stable identifier recorded in ledger entries once a pin exists. */
    val pinLabel: String
        get() = if (isPinned) "$ENGINE $MODEL_FAMILY" else "$ENGINE $MODEL_FAMILY (unpinned)"

    /**
     * All reasons [files] is not a downloadable pack: missing or duplicate
     * required roles, incomplete slot pins, or a total size over target.
     * Empty means pinned. Pure, so tests can exercise it with synthetic
     * slots without touching the real manifest.
     */
    fun pinProblems(files: List<PaddleOcrPackFile>): List<String> {
        val problems = ArrayList<String>()
        val slotIds = files.map { it.slotId }
        if (slotIds.size != slotIds.toSet().size) problems.add("duplicate pack slot ids")
        for (role in REQUIRED_ROLES) {
            val count = files.count { it.role == role }
            if (count == 0) problems.add("missing required role: $role")
            if (count > 1) problems.add("duplicate required role: $role")
        }
        for (file in files) problems.addAll(file.pinProblems())
        val totalBytes = files.sumOf { it.expectedBytes ?: 0L }
        if (files.all { it.expectedBytes != null } && totalBytes > TARGET_MAX_PACK_BYTES) {
            problems.add("pack size $totalBytes exceeds target $TARGET_MAX_PACK_BYTES")
        }
        return problems
    }
}
