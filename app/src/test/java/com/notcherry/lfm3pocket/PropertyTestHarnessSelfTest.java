package com.notcherry.lfm3pocket;

import static org.junit.Assert.*;

import org.junit.Test;

/** Sanity check for PropertyTestHarness iteration and seed plumbing. */
public final class PropertyTestHarnessSelfTest {
    @Test
    public void harnessRunsAtLeastOneIteration() {
        final int[] count = {0};
        PropertyTestHarness.runNamed("self", 42L, (rng, i) -> count[0]++);
        assertTrue(count[0] >= 1);
    }
}