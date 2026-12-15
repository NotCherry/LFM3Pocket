package com.notcherry.lfm3pocket

import android.content.ContentResolver
import android.content.Context
import android.provider.ContactsContract
import java.util.Locale

/** Queries local Android ContactsContract offline for name, phone, and email matches. */
class AndroidContactsGateway(context: Context?) : ContactsGateway {
    private val context: Context

    init {
        requireNotNull(context) { "Missing context" }
        var app: Context? = null
        @Suppress("TooGenericExceptionCaught")
        try {
            app = context.applicationContext
        } catch (_: RuntimeException) {
            // Contract tests may pass an unattached Context.
        }
        this.context = app ?: context
    }

    @Suppress("TooGenericExceptionCaught")
    override fun search(query: String?, limit: Int): List<ContactsGateway.ContactMatch> {
        val trimmedQuery = query?.trim { it <= ' ' } ?: ""
        val canSearch = trimmedQuery.isNotEmpty() &&
            limit > 0 &&
            AndroidPermissionGate.hasContactsPermission(context)
        val resolver = if (canSearch) resolveContentResolver() else null
        if (resolver == null) return emptyList()
        val needle = "%$trimmedQuery%"
        val cap = minOf(limit, 10)
        val byKey = LinkedHashMap<String, Array<String>>()
        queryPhones(resolver, needle, cap, byKey)
        queryEmails(resolver, needle, cap, byKey)
        return byKey.values.map { row -> ContactsGateway.ContactMatch(row[0], row[1], row[2]) }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun resolveContentResolver(): ContentResolver? =
        try {
            context.contentResolver
        } catch (_: RuntimeException) {
            null
        }

    @Suppress("TooGenericExceptionCaught")
    private fun queryPhones(
        resolver: ContentResolver,
        needle: String,
        cap: Int,
        byKey: LinkedHashMap<String, Array<String>>,
    ) {
        try {
            resolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                ),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR " +
                    "${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?",
                arrayOf(needle, needle),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
            )?.use { cursor -> collectPhones(cursor, cap, byKey) }
        } catch (_: RuntimeException) {
            // Best-effort offline lookup.
        }
    }

    private fun collectPhones(
        cursor: android.database.Cursor,
        cap: Int,
        byKey: LinkedHashMap<String, Array<String>>,
    ) {
        while (cursor.moveToNext() && byKey.size < cap) {
            val name = nonNull(cursor.getString(0)).trim { it <= ' ' }
            val phone = nonNull(cursor.getString(1)).trim { it <= ' ' }
            if (name.isEmpty() && phone.isEmpty()) continue
            val key = "$name|${normalizePhone(phone)}".lowercase(Locale.ROOT)
            byKey.putIfAbsent(key, arrayOf(name, phone, ""))
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun queryEmails(
        resolver: ContentResolver,
        needle: String,
        cap: Int,
        byKey: LinkedHashMap<String, Array<String>>,
    ) {
        try {
            resolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Email.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Email.ADDRESS,
                ),
                "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} LIKE ? OR " +
                    "${ContactsContract.CommonDataKinds.Email.ADDRESS} LIKE ?",
                arrayOf(needle, needle),
                "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} ASC",
            )?.use { cursor -> collectEmails(cursor, cap, byKey) }
        } catch (_: RuntimeException) {
            // Best-effort offline lookup.
        }
    }

    private fun collectEmails(
        cursor: android.database.Cursor,
        cap: Int,
        byKey: LinkedHashMap<String, Array<String>>,
    ) {
        while (cursor.moveToNext()) {
            val name = nonNull(cursor.getString(0)).trim { it <= ' ' }
            val email = nonNull(cursor.getString(1)).trim { it <= ' ' }
            if (email.isEmpty()) continue
            if (!attachEmailToExisting(byKey, name, email) && byKey.size < cap) {
                val key = "$name|email|$email".lowercase(Locale.ROOT)
                byKey.putIfAbsent(key, arrayOf(name, "", email))
            }
        }
    }

    private fun attachEmailToExisting(
        byKey: LinkedHashMap<String, Array<String>>,
        name: String,
        email: String,
    ): Boolean {
        val target = if (name.isEmpty()) {
            null
        } else {
            byKey.values.firstOrNull { existing ->
                name.equals(existing[0], ignoreCase = true) && existing[2].isEmpty()
            }
        }
        if (target != null) target[2] = email
        return target != null
    }

    companion object {
        private val PHONE_STRIP_REGEX = Regex("[\\s\\-().]")

        private fun normalizePhone(raw: String): String =
            PHONE_STRIP_REGEX.replace(raw, "")

        private fun nonNull(value: String?): String = value ?: ""
    }
}
