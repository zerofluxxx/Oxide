package com.oxide.browser

import java.net.URLEncoder

/**
 * Turns whatever the user typed into something loadable.
 *
 * - full URLs with a scheme are used as-is
 * - things that look like a host or an IP go through https:// (http:// for localhost)
 * - anything else becomes a search on the selected search engine
 */
object UrlUtils {

    private val SCHEME_WITH_AUTHORITY = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")
    private val OTHER_SCHEME = Regex("^(about|data|javascript|file|blob|view-source):.*")
    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun toUri(rawInput: String, searchEngine: SearchEngine = SearchEngine.DEFAULT): String {
        val input = rawInput.trim()
        if (input.isEmpty()) {
            return ""
        }

        if (SCHEME_WITH_AUTHORITY.matches(input)) {
            return stripTrackingParams(input)
        }
        if (OTHER_SCHEME.matches(input)) {
            return input
        }

        if (looksLikeHost(input)) {
            val host = hostOf(input)
            val scheme = if (host == "localhost" || host == "127.0.0.1") "http://" else "https://"
            return stripTrackingParams(scheme + input)
        }

        return searchEngine.urlForQuery(URLEncoder.encode(input, "UTF-8"))
    }

    private val TRACKING_PARAMS = setOf("fbclid", "gclid")

    /** Drops utm_*, fbclid and gclid query parameters, keeping the fragment. */
    fun stripTrackingParams(uri: String): String {
        val hashIndex = uri.indexOf('#')
        val beforeHash = if (hashIndex >= 0) uri.substring(0, hashIndex) else uri
        val fragment = if (hashIndex >= 0) uri.substring(hashIndex) else ""
        val queryIndex = beforeHash.indexOf('?')
        if (queryIndex < 0) {
            return uri
        }
        val base = beforeHash.substring(0, queryIndex)
        val query = beforeHash.substring(queryIndex + 1)
        val kept = query.split('&').filter { part ->
            val key = part.substringBefore('=').lowercase()
            key.isNotEmpty() && !key.startsWith("utm_") && key !in TRACKING_PARAMS
        }
        return if (kept.isEmpty()) {
            base + fragment
        } else {
            base + "?" + kept.joinToString("&") + fragment
        }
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
