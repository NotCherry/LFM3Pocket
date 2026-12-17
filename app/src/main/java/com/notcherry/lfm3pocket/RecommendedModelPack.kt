package com.notcherry.lfm3pocket

import java.io.File

/**
 * Bridges the pinned [RecommendedModelManifest] variants (device-fit
 * guard, #507) to the verified-pack download core: a variant is data,
 * the download path only sees [VerifiedPackArtifact]s. Which variant
 * a phone gets is the guard's verdict, never decided here.
 */
object RecommendedModelPack {
    fun artifacts(variant: RecommendedModelVariant): List<VerifiedPackArtifact> =
        variant.files.map { file ->
            VerifiedPackArtifact(
                fileName = file.fileName,
                downloadUrl = file.url,
                expectedBytes = file.sizeBytes,
                sha256 = file.expectedSha256,
            )
        }

    /** Same private directory manual GGUF import copies into. */
    fun modelsDir(filesDir: File): File = File(filesDir, "models")

    fun modelFile(filesDir: File, variant: RecommendedModelVariant): File =
        File(modelsDir(filesDir), variant.modelFile.fileName)

    fun projectorFile(filesDir: File, variant: RecommendedModelVariant): File? =
        variant.projectorFile?.let { File(modelsDir(filesDir), it.fileName) }
}
