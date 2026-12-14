package com.notcherry.lfm3pocket

/** Offline read-only contacts lookup gateway backed by Android ContactsContract in production. */
fun interface ContactsGateway {
    class ContactMatch(displayName: String?, phone: String?, email: String?) {
        @JvmField
        val displayName: String = displayName?.trim { it <= ' ' } ?: ""

        @JvmField
        val phone: String = phone?.trim { it <= ' ' } ?: ""

        @JvmField
        val email: String = email?.trim { it <= ' ' } ?: ""
    }

    fun search(query: String?, limit: Int): List<ContactMatch>
}
