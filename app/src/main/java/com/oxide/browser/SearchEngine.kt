package com.oxide.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID

/**
 * A search engine offered in Settings. [searchUrl] is the prefix that a
 * URL-encoded query is appended to. Built-in engines use [labelRes] and
 * [iconRes]; custom engines carry a [customLabel] and load their logo from
 * [searchUrl]'s origin.
 */
data class SearchEngine(
    val id: String,
    val searchUrl: String,
    val labelRes: Int? = null,
    val customLabel: String? = null,
    val iconRes: Int? = null,
) {
    val isCustom: Boolean
        get() = customLabel != null

    fun label(context: Context): String =
        customLabel ?: labelRes?.let(context::getString) ?: id

    fun urlForQuery(encodedQuery: String): String =
        if (isCustom) searchUrl.replace("%s", encodedQuery) else searchUrl + encodedQuery

    companion object {
        private const val CUSTOM_ID_PREFIX = "custom:"

        val DUCK_DUCK_GO = SearchEngine(
            id = "duckduckgo",
            searchUrl = "https://duckduckgo.com/?q=",
            labelRes = R.string.search_engine_duckduckgo,
            iconRes = R.drawable.ic_search_engine_duckduckgo,
        )
        val GOOGLE = SearchEngine(
            id = "google",
            searchUrl = "https://www.google.com/search?q=",
            labelRes = R.string.search_engine_google,
            iconRes = R.drawable.ic_search_engine_google,
        )
        val BING = SearchEngine(
            id = "bing",
            searchUrl = "https://www.bing.com/search?q=",
            labelRes = R.string.search_engine_bing,
            iconRes = R.drawable.ic_search_engine_bing,
        )
        val BRAVE = SearchEngine(
            id = "brave",
            searchUrl = "https://search.brave.com/search?q=",
            labelRes = R.string.search_engine_brave,
            iconRes = R.drawable.ic_search_engine_brave,
        )

        val entries: List<SearchEngine> = listOf(DUCK_DUCK_GO, GOOGLE, BING, BRAVE)

        val DEFAULT = DUCK_DUCK_GO

        fun builtInFromId(id: String?): SearchEngine? =
            entries.firstOrNull { it.id == id }

        fun fromId(id: String?): SearchEngine =
            builtInFromId(id) ?: DEFAULT

        fun custom(
            label: String,
            searchUrl: String,
            id: String = CUSTOM_ID_PREFIX + UUID.randomUUID(),
        ): SearchEngine? {
            val name = label.trim()
            val url = searchUrl.trim()
            if (name.isEmpty() || !id.startsWith(CUSTOM_ID_PREFIX) || !isValidCustomUrl(url)) {
                return null
            }
            return SearchEngine(
                id = id,
                searchUrl = url,
                customLabel = name,
            )
        }

        private fun isValidCustomUrl(url: String): Boolean {
            if (!url.contains("%s") || url.any { it.isWhitespace() }) {
                return false
            }
            return try {
                val uri = URI(url.replace("%s", "query"))
                val scheme = uri.scheme?.lowercase()
                (scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty()
            } catch (_: Exception) {
                false
            }
        }
    }
}

/** JSON serialization for user-added search engines in [SettingsStore]. */
object CustomSearchEngineCodec {
    fun encode(engines: List<SearchEngine>): String {
        val array = JSONArray()
        for (engine in engines) {
            if (!engine.isCustom) {
                continue
            }
            array.put(
                JSONObject()
                    .put("id", engine.id)
                    .put("label", engine.customLabel.orEmpty())
                    .put("url", engine.searchUrl),
            )
        }
        return array.toString()
    }

    fun decode(raw: String?): List<SearchEngine> {
        if (raw.isNullOrEmpty()) {
            return emptyList()
        }
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val engine = SearchEngine.custom(
                        label = obj.optString("label"),
                        searchUrl = obj.optString("url"),
                        id = obj.optString("id"),
                    )
                    if (engine != null) {
                        add(engine)
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
