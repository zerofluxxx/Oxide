package com.oxide.browser

/**
 * Classifies URIs that GeckoView should hand to another Android app instead of
 * loading itself. Kept free of Android types so the rules are unit tested.
 */
object ExternalLinks {

    private val INTERNAL_SCHEMES = setOf(
        "http",
        "https",
        "about",
        "file",
        "blob",
        "data",
        "javascript",
        "resource",
        "moz-extension",
        "view-source",
        "wyciwyg",
        "jar",
    )

    fun isExternal(uri: String): Boolean {
        val scheme = schemeOf(uri) ?: return false
        return scheme !in INTERNAL_SCHEMES
    }

    fun schemeOf(uri: String): String? {
        val separator = uri.indexOf(':')
        if (separator <= 0) {
            return null
        }
        val scheme = uri.substring(0, separator)
        val valid = scheme.all { character ->
            character.isLetterOrDigit() || character == '+' || character == '-' || character == '.'
        } && scheme.first().isLetter()
        return if (valid) scheme.lowercase() else null
    }
}
