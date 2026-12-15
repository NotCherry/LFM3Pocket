package com.notcherry.lfm3pocket

import java.util.concurrent.ConcurrentHashMap

/** Tracks the active system TTS instance so late teardown cannot shut down a newer engine. */
class SystemSpeechEngineSlot<E>(
    private val main: MainPoster,
    private val ops: EngineOps<E>,
) {
    fun interface MainPoster {
        fun post(task: Runnable)
    }

    interface EngineOps<E> {
        fun stopEngine(engine: E)
        fun shutdownEngine(engine: E)
    }

    private val lock = Any()
    private val cancelledSessions: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var engine: E? = null

    @Volatile
    private var activeSessionIdValue: Long = 0L

    fun currentEngine(): E? = engine

    fun activeSessionId(): Long = activeSessionIdValue

    fun cancelSession(sessionId: Long) {
        cancelledSessions.add(sessionId)
    }

    fun isSessionCancelled(sessionId: Long): Boolean =
        cancelledSessions.contains(sessionId)

    fun prepareNewEngine(sessionId: Long, created: E): E? {
        synchronized(lock) {
            if (cancelledSessions.contains(sessionId)) {
                ops.shutdownEngine(created)
                return null
            }
            val previous = engine
            if (previous != null) {
                ops.shutdownEngine(previous)
            }
            engine = created
            activeSessionIdValue = sessionId
        }
        return created
    }

    /** Shut down only [victim]; clear the field only when it still refers to [victim]. */
    fun shutdownOnMain(victim: E?, sessionId: Long, clearSessionSpeaking: Runnable) {
        cancelSession(sessionId)
        main.post {
            synchronized(lock) {
                var target = victim
                if (target == null && activeSessionIdValue == sessionId) {
                    target = engine
                }
                if (target != null) {
                    ops.stopEngine(target)
                    ops.shutdownEngine(target)
                }
                if (target != null && engine === target) {
                    engine = null
                }
            }
            var clearFlags = activeSessionIdValue == sessionId
            if (!clearFlags && cancelledSessions.remove(sessionId)) {
                clearFlags = true
            } else if (clearFlags) {
                cancelledSessions.remove(sessionId)
            }
            if (clearFlags) {
                clearSessionSpeaking.run()
            }
        }
    }
}
