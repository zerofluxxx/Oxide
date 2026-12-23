package com.oxide.browser

import java.net.URLEncoder

/**
 * Turns whatever the user typed into something loadable.
 *
 * - full URLs with a scheme are used as-is
 * - things that look like a host or an IP go through https:// (http:// for localhost)
 * - anything else becomes a DuckDuckGo search
 */
object UrlUtils {

    const val HOME_URL = "https://duckduckgo.com/"

    private const val SEARCH_URL = "https://duckduckgo.com/?q="

    private val SCHEME_WITH_AUTHORITY = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")
    private val OTHER_SCHEME = Regex("^(about|data|javascript|file|blob|view-source):.*")
    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun toUri(rawInput: String): String {
        val input = rawInput.trim()
        if (input.isEmpty()) {
            return ""
        }

        if (SCHEME_WITH_AUTHORITY.matches(input) || OTHER_SCHEME.matches(input)) {
            return input
        }

        if (looksLikeHost(input)) {
            val host = hostOf(input)
            val scheme = if (host == "localhost" || host == "127.0.0.1") "http://" else "https://"
            return scheme + input
        }

        return SEARCH_URL + URLEncoder.encode(input, "UTF-8")
    }

    /** "example.com/path" yes, "hello world" no. */
    private fun looksLikeHost(input: String): Boolean {
        if (input.any { it.isWhitespace() }) {
            return false
        }
        val host = hostOf(input)
        return host == "localhost" ||
            host.contains('.') ||
            IPV4.matches(host) ||
            (input.startsWith('[') && host.isNotEmpty())
    }

    /** Host part of "host[:port][/path]" without trying to be a full URI parser. */
    private fun hostOf(input: String): String {
        val authority = input.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.startsWith('[')) {
            // IPv6 literal such as [::1]:8080
            return authority.substringAfter('[').substringBefore(']', authority)
        }
        return authority.substringBefore(':')
    }
}
