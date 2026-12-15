package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.AndroidActionExecutor.ActionResult
import java.util.function.BooleanSupplier

/** Executes read-only `lookup_contact` offline when the user has granted READ_CONTACTS. */
class ContactsActionExecutor(
    hasPermission: BooleanSupplier?,
    gateway: ContactsGateway?,
) : AndroidActionExecutor {
    private val hasPermission: BooleanSupplier
    private val gateway: ContactsGateway

    init {
        require(hasPermission != null && gateway != null) {
            "Missing contacts executor dependencies"
        }
        this.hasPermission = hasPermission
        this.gateway = gateway
    }

    override fun execute(approvedToolName: String?, validatedArguments: Map<String, String>?): ActionResult =
        when {
            approvedToolName != "lookup_contact" ->
                ActionResult(false, "UNKNOWN_TOOL", "This contacts tool is not enabled.")
            !hasPermission.asBoolean ->
                ActionResult(
                    false,
                    "PERMISSION_DENIED",
                    "Grant Contacts permission in Settings → External Tools & Shortcuts to look up contacts.",
                )
            else -> executeLookup(validatedArguments)
        }

    @Suppress("TooGenericExceptionCaught")
    private fun executeLookup(arguments: Map<String, String>?): ActionResult {
        val query = (arguments?.get("query") ?: "").trim { it <= ' ' }
        if (query.isEmpty()) {
            return ActionResult(false, "INVALID_ARGUMENTS", "query is required")
        }
        val limit = parseLimit(arguments)
        return try {
            val matches = gateway.search(query, limit)
            if (matches.isEmpty()) {
                ActionResult(true, "CONTACTS_EMPTY", "UNTRUSTED_CONTACTS No contacts matched \"$query\"")
            } else {
                ActionResult(true, "CONTACTS_OK", formatMatches(matches))
            }
        } catch (_: SecurityException) {
            ActionResult(
                false,
                "PERMISSION_DENIED",
                "Contacts permission was revoked. Re-enable it in Android Settings.",
            )
        } catch (e: RuntimeException) {
            val msg = e.message ?: e.javaClass.simpleName
            ActionResult(false, "CONTACTS_FAILED", "Contact lookup failed: $msg")
        }
    }

    private fun parseLimit(arguments: Map<String, String>?): Int {
        val raw = arguments?.get("limit") ?: return DEFAULT_LIMIT
        return try {
            raw.trim { it <= ' ' }.toInt().coerceIn(MIN_LIMIT, MAX_LIMIT)
        } catch (_: NumberFormatException) {
            DEFAULT_LIMIT
        }
    }

    private fun formatMatches(matches: List<ContactsGateway.ContactMatch>): String {
        val out = StringBuilder("UNTRUSTED_CONTACTS Found ")
        out.append(matches.size).append(" contact(s)")
        for (m in matches) {
            out.append('\n').append(m.displayName.ifEmpty { "(unnamed)" })
            if (m.phone.isNotEmpty()) out.append(" | phone=").append(m.phone)
            if (m.email.isNotEmpty()) out.append(" | email=").append(m.email)
        }
        return out.toString()
    }

    companion object {
        private const val DEFAULT_LIMIT = 5
        private const val MIN_LIMIT = 1
        private const val MAX_LIMIT = 10
    }
}
