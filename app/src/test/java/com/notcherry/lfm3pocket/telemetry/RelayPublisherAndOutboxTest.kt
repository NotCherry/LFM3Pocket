package com.notcherry.lfm3pocket.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong

class RelayPublisherAndOutboxTest {

    private fun sampleEvent(
        id: String = "evt01",
        category: TelemetryCategory = TelemetryCategory.RUNTIME_ERROR,
        severity: TelemetrySeverity = TelemetrySeverity.ERROR,
        fingerprint: String = "fp_1",
        tsMs: Long = 1_765_500_000_000L,
    ): TelemetryEvent = TelemetryEvent(
        id = id,
        timestampMs = tsMs,
        category = category,
        severity = severity,
        fingerprint = fingerprint,
        title = "Sample $category",
        summary = "Summary with Bearer leakedSecretValue99999",
        device = DeviceTelemetrySnapshot(
            appVersion = "1.9.0",
            sessionId = "ephemeral123",
            deviceModel = "Pixel 9",
            androidSdk = 35,
            androidRelease = "15",
            abis = "arm64-v8a",
            totalRamMb = 12288,
            availRamMb = 4096,
            appRssMb = 900,
            lowMemory = false,
            thermalState = "none",
            freeStorageMb = 16000,
            modelExtension = "gguf",
            projectorLoaded = false,
            inferenceSummary = "ctx=4096",
        ),
        healthMatrix = emptyList(),
        securityFlags = emptyList(),
        breadcrumbs = emptyList(),
    )

    @Test
    fun relayUrlValidationRequiresHttpsAndRejectsPublicNtfySh() {
        assertEquals(
            "https://hanami-relay.example.workers.dev/v1/report",
            TelemetryConfigStore.normalizeRelayUrl("https://hanami-relay.example.workers.dev"),
        )
        assertEquals(
            "https://hanami-relay.example.workers.dev/v1/report",
            TelemetryConfigStore.normalizeRelayUrl("https://hanami-relay.example.workers.dev/v1/report"),
        )
        assertNull("Cleartext HTTP must be rejected",
            TelemetryConfigStore.normalizeRelayUrl("http://hanami-relay.example.workers.dev/v1/report"))
        assertNull("Public ntfy.sh must be rejected",
            TelemetryConfigStore.normalizeRelayUrl("https://ntfy.sh/some-topic-1234"))
        assertNull("URLs with embedded credentials must be rejected",
            TelemetryConfigStore.normalizeRelayUrl("https://user:pass@relay.example.com/v1/report"))
    }

    @Test
    fun outboxEvictsPermanent4xxPoisonMessagesWithoutHeadOfLineBlocking() {
        val dir = Files.createTempDirectory("hanami-outbox-poison-test").toFile()
        try {
            val outbox = TelemetryOutbox(outboxDir = dir)
            assertNotNull(outbox.enqueue(sampleEvent(id = "poison1", fingerprint = "p1", tsMs = 1000L), bypassRateLimit = true))
            assertNotNull(outbox.enqueue(sampleEvent(id = "good2", fingerprint = "g2", tsMs = 2000L), bypassRateLimit = true))
            assertEquals(2, outbox.pendingCount())

            val seenBodies = mutableListOf<String>()
            val outcome = outbox.drain(
                relayUrl = "https://hanami-relay.example.workers.dev/v1/report",
                transport = RelayPublisher.Transport { req ->
                    val body = String(req.body, StandardCharsets.UTF_8)
                    seenBodies.add(body)
                    if (body.contains("poison1")) {
                        throw RelayPublisher.HttpPublishException(400, 0L, "bad schema")
                    }
                    RelayPublisher.PublishResult(202, "{\"ok\":true}")
                },
            )
            assertEquals(1, outcome.evictedPoisonCount)
            assertEquals(1, outcome.sentCount)
            assertFalse(outcome.transientFailure)
            assertEquals(0, outbox.pendingCount())
            assertFalse("Secrets must be redacted before upload", seenBodies.any { it.contains("leakedSecretValue99999") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun outboxStopsOn429WithRetryAfterAndReleasesClaimedFile() {
        val dir = Files.createTempDirectory("hanami-outbox-429-test").toFile()
        try {
            val outbox = TelemetryOutbox(outboxDir = dir)
            assertNotNull(outbox.enqueue(sampleEvent(id = "e1", fingerprint = "f1", tsMs = 1000L), bypassRateLimit = true))
            assertNotNull(outbox.enqueue(sampleEvent(id = "e2", fingerprint = "f2", tsMs = 2000L), bypassRateLimit = true))

            val outcome = outbox.drain(
                relayUrl = "https://hanami-relay.example.workers.dev/v1/report",
                transport = RelayPublisher.Transport {
                    throw RelayPublisher.HttpPublishException(429, 60L, "rate limited")
                },
            )
            assertTrue(outcome.transientFailure)
            assertEquals(60L, outcome.retryAfterSeconds)
            assertEquals(0, outcome.sentCount)
            assertEquals("Claimed .sending file must be released back to .json for retry", 2, outbox.pendingCount())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun relayPublisherRejectsNonHttps() {
        try {
            RelayPublisher.publish("http://insecure.example/v1/report", sampleEvent())
            fail("Expected non-HTTPS URL to fail")
        } catch (expected: RelayPublisher.HttpPublishException) {
            assertEquals(400, expected.statusCode)
        }
    }
}
