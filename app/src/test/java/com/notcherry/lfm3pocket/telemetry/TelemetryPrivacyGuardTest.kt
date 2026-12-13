package com.notcherry.lfm3pocket.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class TelemetryPrivacyGuardTest {

    @Test
    fun redactsPersonalBasenamesUnseparatedPhonesPeselSdCardPathsAndSecrets() {
        val raw = """
            auth=Bearer eyJhbGciOiJIUzI1NiJ9.secretPayloadToken12345
            url=https://alice:hunter2@api.example.com/v1?api_key=sk_live_987654321&ok=1
            contact=alice.smith@example.org phone=+48 601-234-567 barePhone=600700800 pesel=90010112345
            host=192.168.1.42 loopback=127.0.0.1
            file=/data/user/0/dev.notcherry.hanami/files/models/Jan_Kowalski_private.gguf
            doc=/storage/emulated/0/Download/Jan Kowalski umowa.pdf
            sdcard=/storage/ABCD-1234/PrivateVault/secret_notes.md
            uri=content://com.android.externalstorage.documents/tree/primary%3ADocuments
            ts=1765500000
        """.trimIndent()

        val sanitized = TelemetryPrivacyGuard.sanitizeText(raw)

        assertFalse(sanitized.contains("secretPayloadToken12345"))
        assertFalse(sanitized.contains("hunter2"))
        assertFalse(sanitized.contains("sk_live_987654321"))
        assertFalse(sanitized.contains("alice.smith@example.org"))
        assertFalse(sanitized.contains("601-234-567"))
        assertFalse("Unseparated 9-digit phone must be redacted", sanitized.contains("600700800"))
        assertFalse("11-digit PESEL must be redacted", sanitized.contains("90010112345"))
        assertFalse(sanitized.contains("192.168.1.42"))
        assertFalse("Personal basename must not leak", sanitized.contains("Jan_Kowalski"))
        assertFalse("Personal filename with spaces must not leak", sanitized.contains("Kowalski"))
        assertFalse("Personal filename with spaces must not leak", sanitized.contains("umowa"))
        assertFalse("SD card volume ID and filename must not leak", sanitized.contains("ABCD-1234"))
        assertFalse("Personal vault filename must not leak", sanitized.contains("secret_notes"))
        assertFalse(sanitized.contains("/data/user/0/"))
        assertFalse(sanitized.contains("/storage/emulated/0/"))
        assertFalse(sanitized.contains("com.android.externalstorage.documents"))

        assertTrue("Loopback IP remains readable", sanitized.contains("127.0.0.1"))
        assertTrue("Explicit ts= timestamp remains readable", sanitized.contains("ts=1765500000"))
        assertTrue(sanitized.contains("<redacted-path>.pdf"))
        assertTrue(sanitized.contains("<redacted-path>.md"))
        assertTrue(sanitized.contains("[REDACTED_EMAIL]"))
        assertTrue(sanitized.contains("[REDACTED_IP]"))
        assertTrue(sanitized.contains("[REDACTED_ID]"))
        assertTrue(sanitized.contains("content://[REDACTED_URI]"))
    }

    @Test
    fun propertyBasedRedactionNeverLeaksGeneratedSecretsOrPersonalFilenames() {
        val rng = Random(20261213L)
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        repeat(150) { i ->
            val secret = (1..20).map { alphabet[rng.nextInt(alphabet.length)] }.joinToString("")
            val person = "PersonName$i"
            val email = "u$i@domain$i.example"
            val path = "/storage/emulated/0/Docs/${person}_contract_$i.pdf"
            val out = TelemetryPrivacyGuard.sanitizeText("Bearer $secret | $email | $path | token=$secret")
            assertFalse("Secret leaked on iteration $i", out.contains(secret))
            assertFalse("Email leaked on iteration $i", out.contains(email))
            assertFalse("Personal filename leaked on iteration $i", out.contains(person))
        }
    }

    @Test
    fun safeExtensionOnlyNeverReturnsFilenames() {
        assertEquals("gguf", TelemetryPrivacyGuard.safeExtensionOnly("/data/user/0/app/files/Jan_Kowalski_model.gguf"))
        assertEquals("file", TelemetryPrivacyGuard.safeExtensionOnly("/storage/emulated/0/secret.unknownext"))
        assertEquals("", TelemetryPrivacyGuard.safeExtensionOnly("   "))
    }
}
