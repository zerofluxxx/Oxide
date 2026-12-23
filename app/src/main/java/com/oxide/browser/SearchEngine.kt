package com.oxide.browser

/**
 * Search engines offered in Settings. [searchUrl] is the prefix that a
 * URL-encoded query is appended to.
 */
enum class SearchEngine(
    val id: String,
    val labelRes: Int,
    val searchUrl: String,
) {
    DUCK_DUCK_GO(
        id = "duckduckgo",
        labelRes = R.string.search_engine_duckduckgo,
        searchUrl = "https://duckduckgo.com/?q=",
    ),
    GOOGLE(
        id = "google",
        labelRes = R.string.search_engine_google,
        searchUrl = "https://www.google.com/search?q=",
    ),
    BING(
        id = "bing",
        labelRes = R.string.search_engine_bing,
        searchUrl = "https://www.bing.com/search?q=",
    ),
    BRAVE(
        id = "brave",
        labelRes = R.string.search_engine_brave,
        searchUrl = "https://search.brave.com/search?q=",
    ),
    ;

    companion object {
        val DEFAULT = DUCK_DUCK_GO

        fun fromId(id: String?): SearchEngine =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}
