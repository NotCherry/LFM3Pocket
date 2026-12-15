package com.notcherry.lfm3pocket

import java.net.URI
import java.util.Locale
import java.util.regex.Pattern

/**
 * Offline-first endpoint validation for MCP servers:
 * - Loopback (`127.0.0.1`, `localhost`, `::1`) is allowed over HTTP or HTTPS
 *   for 100% offline local Termux / on-device MCP servers.
 * - Private RFC1918 LAN addresses (`10.x`, `192.168.x`, `172.16-31.x`,
 *   `*.local`) are allowed over HTTP only when explicitly opted-in via `allowLanHttp`.
 * - All public hosts (including remote hubs like Composio MCP, GitHub MCP, Notion MCP)
 *   strictly require `https://`.
 */
object McpEndpointPolicy {
    private const val MAX_URL_LENGTH = 512
    private const val IPV4_PARTS = 4
    private const val MAX_OCTET = 255
    private const val LAN_CLASS_A = 10
    private const val LAN_CLASS_B_FIRST = 172
    private const val LAN_CLASS_B_MIN = 16
    private const val LAN_CLASS_B_MAX = 31
    private const val LAN_CLASS_C_FIRST = 192
    private const val LAN_CLASS_C_SECOND = 168
    private val DOT_PATTERN = Pattern.compile("\\.")

    @JvmStatic
    fun validationError(rawUrl: String?, allowLanHttp: Boolean): String? {
        val trimmed = rawUrl?.trim { it <= ' ' }
        return when {
            trimmed.isNullOrEmpty() -> "Enter an MCP server URL."
            trimmed.length > MAX_URL_LENGTH -> "MCP server URL is too long."
            else -> validateUri(trimmed, allowLanHttp)
        }
    }

    private fun validateUri(trimmed: String, allowLanHttp: Boolean): String? {
        val uri = try {
            URI.create(trimmed)
        } catch (_: IllegalArgumentException) {
            return "Invalid MCP server URL."
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: ""
        val host = uri.host?.lowercase(Locale.ROOT) ?: ""
        return when {
            host.isEmpty() -> "MCP server URL must include a host."
            scheme == "https" -> null
            scheme != "http" -> "MCP server URL must use https:// (or http:// for localhost/Termux)."
            isLoopback(host) -> null
            allowLanHttp && isPrivateLan(host) -> null
            isPrivateLan(host) -> "Enable 'Allow local LAN HTTP' or use HTTPS for LAN MCP servers."
            else -> "Public MCP servers must use HTTPS."
        }
    }

    @JvmStatic
    fun isAllowed(rawUrl: String?, allowLanHttp: Boolean): Boolean =
        validationError(rawUrl, allowLanHttp) == null

    @JvmStatic
    fun isLoopback(host: String?): Boolean {
        val h = host?.lowercase(Locale.ROOT) ?: return false
        return h == "127.0.0.1" || h == "localhost" || h == "::1" || h == "[::1]"
    }

    @JvmStatic
    fun isPrivateLan(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        val h = host.lowercase(Locale.ROOT)
        return h.endsWith(".local") || h.endsWith(".lan") || isPrivateIpv4(h)
    }

    private fun isPrivateIpv4(host: String): Boolean {
        val parts = DOT_PATTERN.split(host)
        if (parts.size != IPV4_PARTS) return false
        return try {
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            val c = parts[2].toInt()
            val d = parts[3].toInt()
            val validOctets = a in 0..MAX_OCTET &&
                b in 0..MAX_OCTET &&
                c in 0..MAX_OCTET &&
                d in 0..MAX_OCTET
            validOctets && (
                a == LAN_CLASS_A ||
                    (a == LAN_CLASS_C_FIRST && b == LAN_CLASS_C_SECOND) ||
                    (a == LAN_CLASS_B_FIRST && b in LAN_CLASS_B_MIN..LAN_CLASS_B_MAX)
                )
        } catch (_: NumberFormatException) {
            false
        }
    }
}
