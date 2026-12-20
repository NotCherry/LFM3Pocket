package com.notcherry.lfm3pocket;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Process-wide coordination for the single global Cactus runtime.
 *
 * <p>The Cactus C API has no model handle: {@code cactus_load} replaces the one
 * resident model, so Whistle and Mirage cannot both stay loaded. Both bridges
 * therefore share this lock for the whole load+call sequence (the native mutex
 * in cactus_runtime_lock.h serialises individual C calls) and a load
 * generation: every successful or failed load bumps the generation, which
 * invalidates the other bridge's cached "model loaded" state so it reloads
 * its own weights instead of running on the sibling model.
 */
final class CactusRuntimeLock {
    static final Object LOCK = new Object();

    private static final AtomicLong LOAD_GENERATION = new AtomicLong(0L);

    private CactusRuntimeLock() {}

    static long currentGeneration() {
        return LOAD_GENERATION.get();
    }

    /** Records that a load replaced (or may have replaced) the resident model. */
    static long markLoaded() {
        return LOAD_GENERATION.incrementAndGet();
    }
}
