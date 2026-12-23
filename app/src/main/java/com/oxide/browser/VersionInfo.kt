package com.oxide.browser

object VersionInfo {

    /** Values shown in About; never render an empty string for a version. */
    fun display(raw: String?): String =
        raw?.trim()?.takeIf { it.isNotEmpty() } ?: "—"
}
