package com.notcherry.lfm3pocket

import java.util.Collections
import java.util.UUID

/** Immutable in-memory drafts for voice message actions (not persisted). */
class MessageDraftStore {
    class Draft(
        @JvmField val id: String,
        /** `"sms"` or `"share"`. */
        @JvmField val channel: String?,
        @JvmField val to: String,
        @JvmField val body: String?,
        /** Non-null for share. */
        @JvmField val sharePackage: String?,
    )

    private val drafts: MutableMap<String, Draft> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Draft>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Draft>?): Boolean =
                size > MAX_DRAFTS
        },
    )

    fun create(channel: String?, to: String?, body: String?, sharePackage: String?): Draft {
        val id = UUID.randomUUID().toString()
        val draft = Draft(id, channel, to ?: "", body, sharePackage)
        drafts[id] = draft
        return draft
    }

    fun get(id: String?): Draft? = if (id == null) null else drafts[id]

    companion object {
        private const val MAX_DRAFTS = 64
    }
}
