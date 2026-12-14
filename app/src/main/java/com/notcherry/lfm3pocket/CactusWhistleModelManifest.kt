package com.notcherry.lfm3pocket

/** Pinned Cactus Whistle Hugging Face revision and SHA-256 for the downloaded model. */
object CactusWhistleModelManifest {
    const val HF_REPO: String = "Cactus-Compute/whistle"

    /** Hugging Face model revision (commit) pinned for reproducible downloads. */
    const val HF_REVISION: String = "88cb00eeb8928ddbcd410b491584f938ba030b07"
    const val FILE_NAME: String = "whistle.cact"
    const val HF_BASE: String = "https://huggingface.co/" + HF_REPO + "/resolve/" + HF_REVISION + "/"
    const val SHA256: String = "b6e02f048568ac5d01a2042556c658061e699acbc0aa2a1439f52f3d461dffeb"
}
