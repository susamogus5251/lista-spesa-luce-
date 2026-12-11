package com.example.p2p

import com.example.model.Family
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

data class ParsedInviteLink(
    val inviteCode: String,
    val familyName: String? = null,
    val ownerProfileId: String? = null,
    val host: String? = null,
    val port: Int? = null
)

object InviteLinkCodec {
    private const val SCHEME = "spesavicino"
    private const val HOST = "invite"
    private val LINK_REGEX = Regex(
        """(?:spesavicino|https?)://(?:spesavicino\.app/)?invite\?[^\s]+""",
        RegexOption.IGNORE_CASE
    )
    private val PLAIN_CODE_REGEX = Regex("""^[A-Za-z0-9]{4,12}$""")

    fun buildInviteLink(
        family: Family,
        hostAddress: String?,
        port: Int,
        ownerProfileId: String
    ): String {
        val params = buildList {
            add("code=${encode(family.inviteCode.trim().uppercase())}")
            add("name=${encode(family.name.trim())}")
            if (ownerProfileId.isNotBlank()) {
                add("pid=${encode(ownerProfileId.trim())}")
            }
            if (!hostAddress.isNullOrBlank() && port in 1..65535) {
                add("host=${encode(hostAddress.trim())}")
                add("port=$port")
            }
        }
        return "$SCHEME://$HOST?${params.joinToString("&")}"
    }

    fun parse(rawInput: String): ParsedInviteLink? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val matchedUrl = LINK_REGEX.find(trimmed)?.value
        if (matchedUrl != null) {
            return parseUrl(matchedUrl)
        }

        if (trimmed.startsWith("$SCHEME://", ignoreCase = true)) {
            return parseUrl(trimmed)
        }

        val cleanedCode = trimmed
            .replace("codice invito:", "", ignoreCase = true)
            .replace("codice:", "", ignoreCase = true)
            .trim()
            .uppercase()

        if (PLAIN_CODE_REGEX.matches(cleanedCode)) {
            return ParsedInviteLink(inviteCode = cleanedCode)
        }

        return null
    }

    private fun parseUrl(rawUrl: String): ParsedInviteLink? {
        return try {
            val uri = URI(rawUrl)
            val query = uri.rawQuery ?: return null
            val params = mutableMapOf<String, String>()
            query.split("&").forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val key = decode(pair.substring(0, idx)).lowercase()
                    val value = decode(pair.substring(idx + 1))
                    if (value.isNotBlank()) {
                        params[key] = value
                    }
                }
            }
            val code = params["code"]?.trim()?.uppercase()?.takeIf { it.length >= 4 } ?: return null
            val port = params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 }
            val host = params["host"]?.trim()?.takeIf { it.isNotBlank() }
            ParsedInviteLink(
                inviteCode = code,
                familyName = params["name"]?.trim()?.takeIf { it.isNotBlank() },
                ownerProfileId = params["pid"]?.trim()?.takeIf { it.isNotBlank() },
                host = if (port != null) host else null,
                port = if (host != null) port else null
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun decode(value: String): String =
        URLDecoder.decode(value, Charsets.UTF_8.name())
}
