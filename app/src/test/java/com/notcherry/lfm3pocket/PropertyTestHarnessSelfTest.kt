package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sanity check for PropertyTestHarness iteration and seed plumbing. */
class PropertyTestHarnessSelfTest {

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun harnessRunsAtLeastOneIteration() {
        val count = intArrayOf(0)
        PropertyTestHarness.runNamed("self", 42L, "com.notcherry.lfm3pocket.PropertyTestHarnessSelfTest.harnessRunsAtLeastOneIteration") { _, _ ->
            count[0]++
        }
        assertTrue(count[0] >= 1)
    }

    @Test(timeout = TestTimeouts.PROPERTY_TEST_MS.toLong())
    fun perCaseSeedPropertyOverridesXor() {
        val key = PropertyTestHarness.SEED_PROPERTY + ".seedOverrideCheck"
        val prior = System.getProperty(key)
        try {
            System.setProperty(key, "99")
            assertEquals(99L, PropertyTestHarness.effectiveSeed("seedOverrideCheck"))
        } finally {
            if (prior == null) System.clearProperty(key) else System.setProperty(key, prior)
        }
    }
}