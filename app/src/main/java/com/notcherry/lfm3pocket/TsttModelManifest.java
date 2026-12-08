package com.notcherry.lfm3pocket;

/** Pinned spelabs-ai/tstt GitHub Release assets and SHA-256 digests for in-app downloads. */
public final class TsttModelManifest {
    public static final String GITHUB_REPO = "spelabs-ai/tstt";
    public static final String RELEASE_TAG = "v0.2.0";
    public static final String RELEASE_BASE =
            "https://github.com/" + GITHUB_REPO + "/releases/download/" + RELEASE_TAG + "/";

    public enum Variant {
        /** NVIDIA Conformer-CTC Small (~13.9 MB, int8, English). */
        TINY(
                "tiny",
                "tiny.q8.tstt",
                13_939_686L,
                "780722eb868f312ee1725bcd627de8b97627b54db12c932839c42935a83ad3fb"
        ),
        /** NVIDIA Parakeet-TDT/CTC 110M (~116.5 MB, int8, English). */
        ACCURATE(
                "accurate",
                "accurate.q8.tstt",
                116_518_407L,
                "2a817b96d9c9e134d413fbab0d6815bc95dd320a9bafb75f8d03434f04bfbc70"
        );

        public final String wireName;
        public final String fileName;
        public final long expectedBytes;
        public final String sha256;

        Variant(String wireName, String fileName, long expectedBytes, String sha256) {
            this.wireName = wireName;
            this.fileName = fileName;
            this.expectedBytes = expectedBytes;
            this.sha256 = sha256;
        }

        public String downloadUrl() {
            return RELEASE_BASE + fileName;
        }

        public String revisionPin() {
            return RELEASE_TAG + ":" + wireName;
        }

        public static Variant fromWire(String raw) {
            if (raw == null) return TINY;
            String trimmed = raw.trim();
            for (Variant v : values()) {
                if (v.wireName.equalsIgnoreCase(trimmed) || v.name().equalsIgnoreCase(trimmed)) {
                    return v;
                }
            }
            return TINY;
        }
    }

    private TsttModelManifest() {}
}
