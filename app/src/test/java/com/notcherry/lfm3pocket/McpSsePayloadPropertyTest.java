package com.notcherry.lfm3pocket;

import static org.junit.Assert.*;

import java.util.Random;

import org.junit.Test;

/** Property tests for {@link McpClient#extractSseJsonPayload(String)} (trust-boundary SSE parsing). */
public final class McpSsePayloadPropertyTest {

    @Test
    public void extractSseNeverThrowsAndReturnsObjectOrEmpty() {
        PropertyTestHarness.run("sseExtractSafety", (Random rng, Integer i) -> {
            String sse = buildRandomSse(rng);
            String payload;
            try {
                payload = McpClient.extractSseJsonPayload(sse);
            } catch (Throwable bad) {
                fail("extractSseJsonPayload threw " + bad.getClass().getSimpleName());
                return;
            }
            if (!payload.isEmpty()) {
                assertTrue("payload must look like JSON object", payload.startsWith("{") && payload.endsWith("}"));
            }
        });
    }

    @Test
    public void lastWellFormedDataLineWins() {
        PropertyTestHarness.run("sseLastDataLine", (Random rng, Integer i) -> {
            String good = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}";
            String noise = PropertyTestHarness.randomText(rng, 40);
            String sse = "event: message\r\n"
                    + "data: " + noise + "\r\n"
                    + "data: " + good + "\r\n"
                    + "\r\n";
            assertEquals(good, McpClient.extractSseJsonPayload(sse));
        });
    }

    private static String buildRandomSse(Random rng) {
        int lines = rng.nextInt(12);
        StringBuilder sb = new StringBuilder();
        String lastGood = "";
        for (int i = 0; i < lines; i++) {
            switch (rng.nextInt(4)) {
                case 0:
                    sb.append("event: message\n");
                    break;
                case 1: {
                    String data = PropertyTestHarness.randomJsonLike(rng, 200);
                    sb.append("data: ").append(data).append('\n');
                    if (data.trim().startsWith("{") && data.trim().endsWith("}")) {
                        lastGood = data.trim();
                    }
                    break;
                }
                case 2:
                    sb.append("id: ").append(rng.nextInt(100)).append('\n');
                    break;
                default:
                    sb.append('\n');
                    break;
            }
        }
        if (rng.nextBoolean() && lastGood.isEmpty()) {
            lastGood = "{\"a\":1}";
            sb.append("data: ").append(lastGood).append("\n\n");
        }
        return sb.toString();
    }
}