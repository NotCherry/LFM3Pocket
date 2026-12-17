package com.notcherry.lfm3pocket

import android.content.Context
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

    /**
     * Variant chosen by the device-fit verdict at download start. The
     * managed task runs outside the Activity, so the choice is persisted
     * in the same preferences file as the model library.
     */
    fun persistSelectedVariant(context: Context, variant: RecommendedModelVariant) {
        preferences(context).edit().putString(PREF_VARIANT_ID, variant.id).apply()
    }

    fun selectedVariant(context: Context): RecommendedModelVariant =
        RecommendedModelManifest.byId(preferences(context).getString(PREF_VARIANT_ID, null))
            ?: RecommendedModelManifest.OMNI_Q4_K_M

    private fun preferences(context: Context) =
        context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)

    private const val PREF_VARIANT_ID: String = "recommended_model_variant_id"
}
