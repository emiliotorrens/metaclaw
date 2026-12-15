package com.keonyrus.tupovision

import java.net.URI

/**
 * The bridge carries a bearer token, questions, pictures and the location, so its address has to be
 * https. Plain http is accepted only to a private address: a Tailscale IP (100.64.0.0/10, the
 * WireGuard tunnel already encrypts it), a LAN, or localhost. That way the app can use the bridge's
 * Tailscale IP and does not depend on MagicDNS resolving the .ts.net name.
 */
object BridgeUrl {
  /** Null when the address is usable, or a short reason when it is not. */
  fun problem(url: String): String? {
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return "Invalid bridge address"
    val host = uri.host ?: return "Invalid bridge address"
    return when (uri.scheme?.lowercase()) {
      "https" -> null
      "http" -> if (isPrivateHost(host)) null else "Use https (http only to a Tailscale or local IP)"
      else -> "The bridge address must start with https:// or http://"
    }
  }

  fun isPrivateHost(host: String): Boolean {
    val h = host.lowercase().trim('[', ']')
    if (h == "localhost" || h.endsWith(".local") || h == "::1") return true
    val parts = h.split(".").map { it.toIntOrNull() ?: return false }
    if (parts.size != 4 || parts.any { it !in 0..255 }) return false
    val (a, b) = parts
    return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) ||
        (a == 100 && b in 64..127)
  }
}
