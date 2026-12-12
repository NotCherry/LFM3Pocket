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

class NtfyPublisherAndOutboxTest {

    private fun sampleEvent(
        id: String = "evt01",
        category: TelemetryCategory = TelemetryCategory.RUNTIME_ERROR,
        severity: TelemetrySeverity = TelemetrySeverity.ERROR,
        fingerprint: String = "fp_1",
        trace: String = "",
        tsMs: Long = 1_765_459_200_000L,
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
            gitSha = "abc1234",
            installIdHash = "a1b2c3d4e5f6",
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
            modelBasename = "/data/user/0/dev.notcherry.hanami/files/LFM3.gguf",
            projectorLoaded = false,
            inferenceSummary = "ctx=4096",
        ),
        healthMatrix = emptyList(),
        securityFlags = emptyList(),
        breadcrumbs = emptyList(),
        stackOrTrace = trace,
    )

    @Test
    fun publisherPinsToHttpsNtfyShAndUsesPostOrPutBySize() {
        val requests = mutableListOf<NtfyPublisher.PublishRequest>()
        val fakeTransport = NtfyPublisher.Transport { req ->
            requests.add(req)
            NtfyPublisher.PublishResult(200, "{\"id\":\"ok\"}")
        }

        val small = sampleEvent(category = TelemetryCategory.DEV_PING, severity = TelemetrySeverity.INFO)
        val res1 = NtfyPublisher.publish("https://ntfy.sh/hanami-dev-7f3a9c2e8b41d605", small, fakeTransport)
        assertTrue(res1.isSuccess)
        assertEquals("POST", requests[0].method)
        assertEquals("https://ntfy.sh/hanami-dev-7f3a9c2e8b41d605", requests[0].endpointUrl)
        assertEquals("yes", requests[0].headers["Markdown"])
        val bodyText = String(requests[0].body, StandardCharsets.UTF_8)
        assertFalse("Secrets must be redacted before upload", bodyText.contains("leakedSecretValue99999"))
        assertFalse("Absolute paths must be stripped", bodyText.contains("/data/user/0/"))

        val largeTrace = "at com.notcherry.lfm3pocket.ModelRuntime.load(ModelRuntime.java:700)\n".repeat(100)
        val large = sampleEvent(category = TelemetryCategory.CRASH, severity = TelemetrySeverity.CRITICAL, trace = largeTrace)
        val res2 = NtfyPublisher.publish("hanami-dev-7f3a9c2e8b41d605", large, fakeTransport)
        assertTrue(res2.isSuccess)
        assertEquals("PUT", requests[1].method)
        assertEquals("5", requests[1].headers["Priority"])
        assertTrue(requests[1].headers["Filename"].orEmpty().endsWith(".md"))

        try {
            NtfyPublisher.validateEndpoint("http://ntfy.sh/hanami-dev-7f3a9c2e8b41d605")
            fail("Expected cleartext HTTP to be rejected")
        } catch (_: IOException) {}

        try {
            NtfyPublisher.validateEndpoint("https://evil.example.com/hanami-dev-7f3a9c2e8b41d605")
            fail("Expected non-ntfy.sh host to be rejected")
        } catch (_: IOException) {}
    }

    @Test
    fun outboxDeduplicatesRateLimitsEnforcesFifoCapAndDrains() {
        val dir = Files.createTempDirectory("hanami-outbox-test").toFile()
        try {
            val clock = AtomicLong(100_000L)
            val outbox = TelemetryOutbox(
                outboxDir = dir,
                clockMs = clock::get,
                maxFiles = 5,
                dedupeWindowMs = 60_000L,
                minNonCriticalIntervalMs = 10_000L,
            )

            assertNotNull(outbox.enqueue(sampleEvent(id = "e1", fingerprint = "same_fp", tsMs = 100_000L)))
            assertNull("Duplicate fingerprint within window must be suppressed",
                outbox.enqueue(sampleEvent(id = "e2", fingerprint = "same_fp", tsMs = 101_000L)))

            clock.set(102_000L)
            assertNull("Non-critical event within pacing interval must be suppressed",
                outbox.enqueue(sampleEvent(id = "e3", fingerprint = "other_fp", tsMs = 102_000L)))

            assertNotNull("Critical security anomaly must bypass non-critical pacing",
                outbox.enqueue(
                    sampleEvent(
                        id = "sec1",
                        category = TelemetryCategory.SECURITY_ANOMALY,
                        severity = TelemetrySeverity.CRITICAL,
                        fingerprint = "sec_fp",
                        tsMs = 102_500L,
                    ),
                ))

            // Fill past maxFiles=5 with manual bypasses to verify FIFO eviction.
            for (i in 1..6) {
                assertNotNull(
                    outbox.enqueue(
                        sampleEvent(id = "m$i", category = TelemetryCategory.DEV_PING, fingerprint = "m$i", tsMs = 200_000L + i),
                        bypassRateLimit = true,
                    ),
                )
            }
            assertEquals(5, outbox.pendingCount())

            // Drain 2, fail on 3rd, ensure 3 remain on disk.
            var attempts = 0
            val sent = outbox.drain(
                topic = "hanami-dev-7f3a9c2e8b41d605",
                transport = NtfyPublisher.Transport {
                    attempts++
                    if (attempts <= 2) NtfyPublisher.PublishResult(200, "ok")
                    else throw IOException("offline")
                },
            )
            assertEquals(2, sent)
            assertEquals(3, outbox.pendingCount())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun topicNormalizationValidatesStrictly() {
        assertEquals("hanami-dev-7f3a9c2e8b41d605", TelemetryConfigStore.normalizeTopicInput("https://ntfy.sh/hanami-dev-7f3a9c2e8b41d605"))
        assertEquals("my_custom_topic_12", TelemetryConfigStore.normalizeTopicInput("  ntfy.sh/my_custom_topic_12?poll=1  "))
        assertNull(TelemetryConfigStore.normalizeTopicInput("short"))
        assertNull(TelemetryConfigStore.normalizeTopicInput("has spaces invalid"))
        assertNull(TelemetryConfigStore.normalizeTopicInput("https://other.host/valid_topic_name"))
    }
}
