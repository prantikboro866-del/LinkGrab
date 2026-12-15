package com.example.security

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale

sealed interface UrlValidationResult {
  data class Valid(val normalizedUrl: String, val host: String) : UrlValidationResult
  data class Invalid(val reason: String) : UrlValidationResult
}

object UrlSafetyValidator {
  private const val MAX_URL_LENGTH = 4096

  private val blockedHostnames =
    setOf(
      "localhost",
      "localhost.localdomain",
      "ip6-localhost",
      "ip6-loopback",
      "metadata.google.internal",
      "metadata",
    )

  fun validate(rawInput: String): UrlValidationResult {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) {
      return UrlValidationResult.Invalid("Paste a media or playlist URL to continue.")
    }
    if (trimmed.length > MAX_URL_LENGTH) {
      return UrlValidationResult.Invalid("URL is too long (max $MAX_URL_LENGTH characters).")
    }

    val lower = trimmed.lowercase(Locale.US)
    if (
      lower.startsWith("javascript:") ||
        lower.startsWith("data:") ||
        lower.startsWith("file:") ||
        lower.startsWith("ftp:") ||
        lower.startsWith("content:")
    ) {
      return UrlValidationResult.Invalid("Only http:// and https:// URLs are supported.")
    }

    val candidate =
      if (lower.startsWith("http://") || lower.startsWith("https://")) trimmed
      else if (trimmed.contains("://")) {
        return UrlValidationResult.Invalid("Only http:// and https:// URLs are supported.")
      } else {
        "https://$trimmed"
      }

    val httpUrl =
      candidate.toHttpUrlOrNull()
        ?: return UrlValidationResult.Invalid("Enter a valid web URL (e.g. https://example.com/video.mp4).")

    val scheme = httpUrl.scheme.lowercase(Locale.US)
    if (scheme != "http" && scheme != "https") {
      return UrlValidationResult.Invalid("Only http:// and https:// URLs are supported.")
    }

    val host = httpUrl.host.lowercase(Locale.US).trimEnd('.')
    if (host.isBlank() || !host.contains('.')) {
      return UrlValidationResult.Invalid("Enter a full public domain URL.")
    }

    if (isBlockedHost(host)) {
      return UrlValidationResult.Invalid("Local, loopback, and private network URLs are blocked for safety.")
    }

    return UrlValidationResult.Valid(normalizedUrl = httpUrl.toString(), host = host)
  }

  fun isBlockedHost(rawHost: String): Boolean {
    val host = rawHost.lowercase(Locale.US).trim().trim('[', ']').trimEnd('.')
    if (host in blockedHostnames) return true
    if (host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".localhost")) {
      return true
    }
    // Block pure decimal / hex / octal IPv4 obfuscation (e.g. 2130706433 or 0x7f000001)
    if (host.all { it.isDigit() } || host.startsWith("0x")) return true

    val ipv4 = parseIpv4Literal(host)
    if (ipv4 != null && isPrivateOrReservedIpv4(ipv4)) {
      return true
    }

    if (host.contains(':')) {
      return try {
        val addr = InetAddress.getByName(host)
        !isSafePublicAddress(addr)
      } catch (_: Exception) {
        true
      }
    }

    return false
  }

  fun isSafePublicAddress(address: InetAddress): Boolean {
    if (
      address.isAnyLocalAddress ||
        address.isLoopbackAddress ||
        address.isLinkLocalAddress ||
        address.isSiteLocalAddress ||
        address.isMulticastAddress
    ) {
      return false
    }

    return when (address) {
      is Inet4Address -> !isPrivateOrReservedIpv4(address.address)
      is Inet6Address -> {
        val bytes = address.address
        // Unique Local Addresses fc00::/7
        val isUla = (bytes[0].toInt() and 0xfe) == 0xfc
        // IPv4-mapped IPv6 ::ffff:0:0/96
        val isV4Mapped =
          (0..9).all { bytes[it] == 0.toByte() } &&
            bytes[10] == 0xff.toByte() &&
            bytes[11] == 0xff.toByte()
        if (isUla) return false
        if (isV4Mapped) {
          val v4 = byteArrayOf(bytes[12], bytes[13], bytes[14], bytes[15])
          return !isPrivateOrReservedIpv4(v4)
        }
        true
      }
      else -> false
    }
  }

  private fun parseIpv4Literal(host: String): ByteArray? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    val bytes = ByteArray(4)
    for (i in 0 until 4) {
      val value = parts[i].toIntOrNull() ?: return null
      if (value !in 0..255) return null
      bytes[i] = value.toByte()
    }
    return bytes
  }

  private fun isPrivateOrReservedIpv4(bytes: ByteArray): Boolean {
    val a = bytes[0].toInt() and 0xFF
    val b = bytes[1].toInt() and 0xFF
    return when {
      a == 0 -> true // 0.0.0.0/8
      a == 10 -> true // 10.0.0.0/8
      a == 100 && b in 64..127 -> true // 100.64.0.0/10 CGNAT
      a == 127 -> true // 127.0.0.0/8 loopback
      a == 169 && b == 254 -> true // 169.254.0.0/16 link-local & cloud metadata
      a == 172 && b in 16..31 -> true // 172.16.0.0/12
      a == 192 && b == 168 -> true // 192.168.0.0/16
      a >= 224 -> true // multicast & reserved
      else -> false
    }
  }
}
