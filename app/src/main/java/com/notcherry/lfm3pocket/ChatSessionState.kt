package com.notcherry.lfm3pocket

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * StateFlow view of chat state (ADR 0070 stage 2).
 *
 * [ChatSession] publishes every emitted [ChatSnapshot] here alongside the
 * legacy flat-string [ChatSession.Listener] and [ChatSession.SnapshotListener]
 * callbacks, which stay unchanged for MainActivity / ChatPanel / E2E.
 * New Kotlin consumers should collect [snapshots] instead of registering
 * a listener. The flow is conflated: slow collectors see the latest
 * snapshot, matching the listener's latest-wins UI semantics.
 * This is state, not events: transient statuses may be conflated away;
 * listeners still receive every emit synchronously. Collect on
 * Main/lifecycle scope only, never Unconfined (publish runs under the
 * session monitor). The flow never completes; tie collection to lifecycle.
 */
class ChatSessionState(initial: ChatSnapshot) {
    private val mutableSnapshots = MutableStateFlow(initial)

    val snapshots: StateFlow<ChatSnapshot> = mutableSnapshots.asStateFlow()

    fun publish(snapshot: ChatSnapshot) {
        mutableSnapshots.value = snapshot
    }
}
