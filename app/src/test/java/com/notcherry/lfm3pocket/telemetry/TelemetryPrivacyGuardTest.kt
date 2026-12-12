package com.notcherry.lfm3pocket.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class TelemetryPrivacyGuardTest {

    @Test
    fun redactsSecretsEmailsPhonesIpsPathsAndContentUris() {
        val raw = """
            auth=Bearer eyJhbGciOiJIUzI1NiJ9.secretPayloadToken12345
            url=https://alice:hunter2@api.example.com/v1?api_key=sk_live_987654321&ok=1
            contact=alice.smith@example.org phone=+48 601-234-567
            host=192.168.1.42 loopback=127.0.0.1
            file=/data/user/0/dev.notcherry.hanami/files/models/LFM3-2B.gguf
            doc=/storage/emulated/0/Documents/private_tax_2026.pdf
            uri=content://com.android.externalstorage.documents/tree/primary%3ADocuments
        """.trimIndent()

        val sanitized = TelemetryPrivacyGuard.sanitizeText(raw)

        assertFalse(sanitized.contains("secretPayloadToken12345"))
        assertFalse(sanitized.contains("hunter2"))
        assertFalse(sanitized.contains("sk_live_987654321"))
        assertFalse(sanitized.contains("alice.smith@example.org"))
        assertFalse(sanitized.contains("601-234-567"))
        assertFalse(sanitized.contains("192.168.1.42"))
        assertFalse(sanitized.contains("/data/user/0/"))
        assertFalse(sanitized.contains("/storage/emulated/0/"))
        assertFalse(sanitized.contains("com.android.externalstorage.documents"))

        assertTrue("Loopback IP should remain readable for diagnostics", sanitized.contains("127.0.0.1"))
        assertTrue("Basename should remain readable", sanitized.contains("<path>/LFM3-2B.gguf"))
        assertTrue(sanitized.contains("[REDACTED_EMAIL]"))
        assertTrue(sanitized.contains("[REDACTED_IP]"))
        assertTrue(sanitized.contains("[REDACTED_PHONE]"))
        assertTrue(sanitized.contains("content://[REDACTED_URI]"))
    }

    @Test
    fun propertyBasedRedactionNeverLeaksGeneratedSecretsOrPaths() {
        val rng = Random(20261211L)
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        repeat(150) { i ->
            val secret = (1..20).map { alphabet[rng.nextInt(alphabet.length)] }.joinToString("")
            val user = "user${rng.nextInt(10_000)}"
            val email = "$user@domain$i.example"
            val path = "/data/user/0/dev.notcherry.hanami/files/u$i/$user/model_$i.gguf"
            val input = "Bearer $secret | email=$email | path=$path | token=$secret"
            val out = TelemetryPrivacyGuard.sanitizeText(input)
            assertFalse("Secret leaked on iteration $i", out.contains(secret))
            assertFalse("Email leaked on iteration $i", out.contains(email))
            assertFalse("Absolute path leaked on iteration $i", out.contains("/data/user/0/"))
        }
    }

    @Test
    fun basenameOnlyStripsDirectoriesAndEnforcesCaps() {
        assertEquals("LFM3.gguf", TelemetryPrivacyGuard.basenameOnly("/data/user/0/app/files/LFM3.gguf"))
        assertEquals("file.bin", TelemetryPrivacyGuard.basenameOnly("C:\\Users\\Alice\\file.bin"))
        assertEquals("", TelemetryPrivacyGuard.basenameOnly("   "))
    }
}
