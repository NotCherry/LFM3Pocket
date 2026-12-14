package com.notcherry.lfm3pocket

import java.nio.charset.StandardCharsets

/** Standard UTF-8 payload for llama.cpp. Malformed UTF-16 uses the Java UTF-8 '?' replacement. */
object PromptEncoding {
    @JvmStatic
    fun encode(prompt: String): ByteArray = prompt.toByteArray(StandardCharsets.UTF_8)
}
