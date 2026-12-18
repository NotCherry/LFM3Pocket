package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * L0/L7 static manifest + egress gate as a unit test, so the existing CI
 * unit job enforces it without a workflow change. The single source of
 * truth is .github/scripts/check-manifest-egress.py (docs/VALIDATION.md).
 */
class ManifestEgressGateTest {
    @Test
    fun manifestAndEgressStayWithinReviewedAllowlist() {
        val root = repoRoot()
        val process = ProcessBuilder(
            "python3",
            root.resolve(".github/scripts/check-manifest-egress.py").toString(),
        ).directory(root.toFile()).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals("manifest/egress gate failed:\n$output", 0, process.waitFor())
    }

    private fun repoRoot(): Path {
        var dir: Path? = Path.of("").toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) {
            dir = dir.parent
        }
        assertNotNull("settings.gradle not found above working dir", dir)
        return dir!!
    }
}
