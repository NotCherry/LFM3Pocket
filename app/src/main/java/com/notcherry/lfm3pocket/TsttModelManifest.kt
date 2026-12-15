package com.notcherry.lfm3pocket

/** Pinned spelabs-ai/tstt GitHub Release assets and SHA-256 digests for in-app downloads. */
object TsttModelManifest {
    const val GITHUB_REPO = "spelabs-ai/tstt"
    const val RELEASE_TAG = "v0.2.0"
    const val RELEASE_BASE =
        "https://github.com/$GITHUB_REPO/releases/download/$RELEASE_TAG/"

    enum class Variant(
        @JvmField val wireName: String,
        @JvmField val fileName: String,
        @JvmField val expectedBytes: Long,
        @JvmField val sha256: String,
    ) {
        /** NVIDIA Conformer-CTC Small (~13.9 MB, int8, English). */
        TINY(
            "tiny",
            "tiny.q8.tstt",
            13_939_686L,
            "780722eb868f312ee1725bcd627de8b97627b54db12c932839c42935a83ad3fb",
        ),

        /** NVIDIA Parakeet-TDT/CTC 110M (~116.5 MB, int8, English). */
        ACCURATE(
            "accurate",
            "accurate.q8.tstt",
            116_518_407L,
            "2a817b96d9c9e134d413fbab0d6815bc95dd320a9bafb75f8d03434f04bfbc70",
        ),
        ;

        fun downloadUrl(): String = RELEASE_BASE + fileName

        fun revisionPin(): String = "$RELEASE_TAG:$wireName"

        companion object {
            @JvmStatic
            fun fromWire(raw: String?): Variant {
                val trimmed = raw?.trim { it <= ' ' } ?: return TINY
                return entries.firstOrNull { v ->
                    v.wireName.equals(trimmed, ignoreCase = true) ||
                        v.name.equals(trimmed, ignoreCase = true)
                } ?: TINY
            }
        }
    }
}
