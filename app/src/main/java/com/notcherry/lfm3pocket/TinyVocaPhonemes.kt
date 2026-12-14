package com.notcherry.lfm3pocket

/** Phoneme token ids + stress parallel array for tiny-voca ONNX inputs. */
class TinyVocaPhonemes(
    @JvmField val ids: LongArray,
    @JvmField val stress: LongArray,
    debug: String?,
) {
    @JvmField
    val debug: String = debug ?: ""
}
