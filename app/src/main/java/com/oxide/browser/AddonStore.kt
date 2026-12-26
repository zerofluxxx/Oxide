package com.oxide.browser

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

/** One AMO add-on result. Install URL is the signed package from addons.mozilla.org. */
data class StoreAddon(
    val guid: String,
    val slug: String,
    val name: String,
    val summary: String,
    val description: String,
    val author: String,
    val license: String,
    val iconUrl: String,
    val version: String,
    val installUrl: String,
)

/**
 * Searches addons.mozilla.org for Android-compatible extensions.
 * Kept free of UI types so parsing can be unit tested.
 */
object AddonStore {

    private const val SEARCH_URL =
        "https://addons.mozilla.org/api/v5/addons/search/?app=android&type=extension&sort=users&page_size=30"
    private const val MAX_RESPONSE_CHARS = 2 * 1024 * 1024

    fun searchUrl(query: String): String {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return SEARCH_URL
        }
        return "$SEARCH_URL&q=${URLEncoder.encode(trimmed, "UTF-8")}"
    }

    @Throws(Exception::class)
    fun fetch(query: String, language: String): List<StoreAddon> {
        val connection = URL(searchUrl(query)).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "Oxide/0.1")
        try {
            if (connection.responseCode != 200) {
                throw IllegalStateException("AMO returned ${connection.responseCode}")
            }
            val json = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val text = StringBuilder()
                val buffer = CharArray(8192)
                while (true) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    text.append(buffer, 0, read)
                    if (text.length > MAX_RESPONSE_CHARS) {
                        throw IllegalStateException("AMO response too large")
                    }
                }
                text.toString()
            }
            return parse(json, language)
        } finally {
            connection.disconnect()
        }
    }

    fun parse(json: String, language: String): List<StoreAddon> {
        val results = JSONObject(json).optJSONArray("results") ?: return emptyList()
        val addons = ArrayList<StoreAddon>(results.length())
        for (index in 0 until results.length()) {
            val item = results.optJSONObject(index) ?: continue
            val guid = string(item, "guid")
            val slug = string(item, "slug")
            val current = item.optJSONObject("current_version")
            val file = current?.optJSONObject("file")
            val installUrl = file?.let { string(it, "url") }.orEmpty()
            if (guid.isEmpty() || !isTrustedInstallUrl(installUrl)) continue
            val summary = localized(item.opt("summary"), language)
            val description = localized(item.opt("description"), language)
            val license = current?.optJSONObject("license")?.let {
                localized(it.opt("name"), language).ifEmpty { string(it, "slug") }
            }.orEmpty()
            addons.add(
                StoreAddon(
                    guid = guid,
                    slug = slug,
                    name = localized(item.opt("name"), language).ifEmpty { slug.ifEmpty { guid } },
                    summary = summary,
                    description = description.ifEmpty { summary },
                    author = authors(item),
                    license = license,
                    iconUrl = string(item, "icon_url"),
                    version = current?.let { string(it, "version") }.orEmpty(),
                    installUrl = installUrl,
                ),
            )
        }
        return addons
    }

    private fun authors(item: JSONObject): String {
        val arr = item.optJSONArray("authors") ?: return ""
        val names = ArrayList<String>()
        for (index in 0 until arr.length()) {
            val author = arr.optJSONObject(index) ?: continue
            val name = string(author, "name")
            if (name.isNotEmpty()) {
                names.add(name)
            }
        }
        return names.joinToString(", ")
    }

    private fun localized(value: Any?, language: String): String {
        if (value is String) return value
        val map = value as? JSONObject ?: return ""
        val candidates = listOf(language, language.substringBefore('-'), "en-US", "en")
        for (candidate in candidates) {
            val text = string(map, candidate)
            if (text.isNotEmpty()) return text
        }
        val keys = map.keys()
        while (keys.hasNext()) {
            val text = string(map, keys.next())
            if (text.isNotEmpty()) return text
        }
        return ""
    }

    private fun string(obj: JSONObject, key: String): String {
        val value = obj.opt(key) ?: return ""
        if (value == JSONObject.NULL) return ""
        return value.toString()
    }

    private fun isTrustedInstallUrl(url: String): Boolean = try {
        val uri = URI(url)
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("addons.mozilla.org", ignoreCase = true)
    } catch (_: Exception) {
        false
    }
}
