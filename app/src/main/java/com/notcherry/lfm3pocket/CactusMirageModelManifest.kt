package com.notcherry.lfm3pocket

/** Pinned Cactus Mirage Hugging Face revision and SHA-256 for the downloaded vision model. */
object CactusMirageModelManifest {
    const val HF_REPO: String = "Cactus-Compute/mirage"

    /** Hugging Face model revision (commit) pinned for reproducible downloads. */
    const val HF_REVISION: String = "3d03cee88c0acbe4e71b94b567ab14e6e55f40c9"
    const val FILE_NAME: String = "mirage.cact"
    const val HF_BASE: String = "https://huggingface.co/" + HF_REPO + "/resolve/" + HF_REVISION + "/"
    const val SHA256: String = "4249a0f7515272ff76b9414bec17d7e7daf84b15b66c7fb4f17fce1e66f9f237"
    const val EXPECTED_BYTES: Long = 21_611_043L
}
