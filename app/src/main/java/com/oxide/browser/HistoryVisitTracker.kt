package com.oxide.browser

/**
 * Visit flags mirrored from GeckoSession.HistoryDelegate. Kept as literals so
 * the filtering rules can be unit tested on the JVM without GeckoView.
 */
object HistoryVisitFilter {

    const val VISIT_TOP_LEVEL = 1 shl 0
    const val VISIT_REDIRECT_TEMPORARY = 1 shl 1
    const val VISIT_REDIRECT_PERMANENT = 1 shl 2
    const val VISIT_REDIRECT_SOURCE = 1 shl 3
    const val VISIT_REDIRECT_SOURCE_PERMANENT = 1 shl 4
    const val VISIT_UNRECOVERABLE_ERROR = 1 shl 5

    private const val REDIRECT_SOURCE_FLAGS =
        VISIT_REDIRECT_SOURCE or VISIT_REDIRECT_SOURCE_PERMANENT
    private const val REDIRECT_TARGET_FLAGS =
        VISIT_REDIRECT_TEMPORARY or VISIT_REDIRECT_PERMANENT

    /**
     * Only top-level web pages that are not redirect sources or error pages
     * may create a history entry. Redirect targets are valid final pages.
     */
    fun shouldStoreVisit(url: String, flags: Int): Boolean =
        isWebUrl(url) &&
            flags and VISIT_TOP_LEVEL != 0 &&
            flags and REDIRECT_SOURCE_FLAGS == 0 &&
            !isFailed(flags)

    fun isRedirectSource(flags: Int): Boolean = flags and REDIRECT_SOURCE_FLAGS != 0

    fun isRedirectTarget(flags: Int): Boolean = flags and REDIRECT_TARGET_FLAGS != 0

    fun isFailed(flags: Int): Boolean = flags and VISIT_UNRECOVERABLE_ERROR != 0

    fun isWebUrl(url: String): Boolean {
        val scheme = ExternalLinks.schemeOf(url) ?: return false
        return scheme == "http" || scheme == "https"
    }

    /** True when GeckoView supplied the URL itself as the page title. */
    fun isRawUrlTitle(title: String, url: String): Boolean {
        val candidate = title.trim()
        if (candidate.isEmpty()) {
            return false
        }
        val rawUrl = url.trim()
        if (candidate.equals(rawUrl, ignoreCase = true) ||
            candidate.equals(rawUrl.trimEnd('/'), ignoreCase = true)
        ) {
            return true
        }
        val withoutScheme = rawUrl.substringAfter("://", "")
        return withoutScheme.isNotEmpty() &&
            (candidate.equals(withoutScheme, ignoreCase = true) ||
                candidate.equals(withoutScheme.trimEnd('/'), ignoreCase = true))
    }

    /** Raw URL titles become blank so the history UI falls back to the URL. */
    fun historyTitle(url: String, title: String): String {
        val trimmed = title.trim()
        return if (trimmed.isEmpty() || isRawUrlTitle(trimmed, url)) "" else trimmed
    }
}

data class HistoryVisitRecord(
    val url: String,
    val title: String,
)

/**
 * Holds a top-level visit until GeckoView finishes the real destination page.
 * Intermediate, redirect-source, subframe, failed and POST trampoline loads are
 * dropped instead of committing an entry for every navigation step.
 */
class HistoryVisitTracker {

    private data class PendingVisit(
        val url: String,
        val redirectTarget: Boolean,
        var title: String = "",
        var rawTitle: Boolean = false,
        var pageLoaded: Boolean = false,
    )

    private var pending: PendingVisit? = null
    private var loadedUrl: String? = null
    private var loadedTitle: String = ""
    private var loadedUrlCommitted: Boolean = false

    fun reset() {
        pending = null
        loadedUrl = null
        loadedTitle = ""
        loadedUrlCommitted = false
    }

    /** NavigationDelegate saw a new top-level load; older pending pages are intermediates. */
    fun onLoadRequest(uri: String, isRedirect: Boolean) {
        val current = pending ?: return
        if (isRedirect || current.url != uri) {
            pending = null
        }
    }

    fun onPageStart(url: String) {
        if (pending?.url != url) {
            pending = null
        }
        loadedUrl = null
        loadedTitle = ""
        loadedUrlCommitted = false
    }

    /** Returns a record when the visit is already loaded, otherwise waits for page stop. */
    fun onVisited(url: String, flags: Int): HistoryVisitRecord? {
        if (!HistoryVisitFilter.shouldStoreVisit(url, flags)) {
            if ((HistoryVisitFilter.isRedirectSource(flags) ||
                    HistoryVisitFilter.isFailed(flags)) &&
                pending?.url == url
            ) {
                pending = null
            }
            return null
        }
        if (loadedUrl == url && loadedUrlCommitted) {
            return null
        }
        val existing = pending?.takeIf { it.url == url }
        val visit = PendingVisit(
            url = url,
            redirectTarget = HistoryVisitFilter.isRedirectTarget(flags),
            title = existing?.title.orEmpty(),
            rawTitle = existing?.rawTitle ?: false,
        )
        if (loadedUrl == url) {
            visit.pageLoaded = true
            applyTitle(visit, loadedTitle)
        }
        pending = visit
        return commitIfReady(visit)
    }

    fun onTitleChange(url: String, title: String): HistoryVisitRecord? {
        val visit = pending?.takeIf { it.url == url } ?: return null
        applyTitle(visit, title)
        return commitIfReady(visit)
    }

    fun onPageStop(url: String, success: Boolean, title: String): HistoryVisitRecord? {
        val current = pending
        if (!success) {
            if (current?.url == url) {
                pending = null
            }
            if (loadedUrl == url) {
                loadedUrl = null
                loadedTitle = ""
            }
            return null
        }
        loadedUrl = url
        loadedTitle = title
        loadedUrlCommitted = false
        if (current?.url != url) {
            return null
        }
        current.pageLoaded = true
        applyTitle(current, title)
        return commitIfReady(current)
    }

    private fun applyTitle(visit: PendingVisit, title: String) {
        val normalized = HistoryVisitFilter.historyTitle(visit.url, title)
        if (normalized.isNotEmpty()) {
            visit.title = normalized
            visit.rawTitle = false
        } else if (visit.title.isEmpty() && HistoryVisitFilter.isRawUrlTitle(title, visit.url)) {
            visit.rawTitle = true
        }
    }

    private fun commitIfReady(visit: PendingVisit): HistoryVisitRecord? {
        if (!visit.pageLoaded) {
            return null
        }
        // Wait for a real title when a redirect destination only has its raw URL.
        if (visit.rawTitle && visit.redirectTarget) {
            return null
        }
        pending = null
        loadedUrlCommitted = loadedUrl == visit.url
        return HistoryVisitRecord(visit.url, if (visit.rawTitle) "" else visit.title)
    }
}
