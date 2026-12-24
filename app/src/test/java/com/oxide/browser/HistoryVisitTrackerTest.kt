package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryVisitTrackerTest {

    private val top = HistoryVisitFilter.VISIT_TOP_LEVEL
    private val source = top or HistoryVisitFilter.VISIT_REDIRECT_SOURCE
    private val sourcePermanent = top or HistoryVisitFilter.VISIT_REDIRECT_SOURCE_PERMANENT
    private val targetTemporary = top or HistoryVisitFilter.VISIT_REDIRECT_TEMPORARY
    private val targetPermanent = top or HistoryVisitFilter.VISIT_REDIRECT_PERMANENT

    @Test
    fun redirectSourcesAreNeverRecorded() {
        val tracker = HistoryVisitTracker()
        tracker.onPageStart("https://short.test/")
        assertNull(tracker.onVisited("https://short.test/", source))
        assertNull(tracker.onPageStop("https://short.test/", true, "Short"))

        tracker.onPageStart("https://old.test/")
        assertNull(tracker.onVisited("https://old.test/", sourcePermanent))
        assertNull(tracker.onPageStop("https://old.test/", true, "Old"))
    }

    @Test
    fun onlyFinalDestinationOfRedirectChainIsCommitted() {
        val tracker = HistoryVisitTracker()
        tracker.onPageStart("https://short.test/")
        assertNull(tracker.onVisited("https://short.test/", source))

        tracker.onLoadRequest("https://middle.test/", isRedirect = true)
        assertNull(tracker.onVisited("https://middle.test/", source))

        tracker.onLoadRequest("https://final.test/", isRedirect = true)
        assertNull(tracker.onVisited("https://final.test/", targetTemporary))
        assertEquals(
            HistoryVisitRecord("https://final.test/", "Final"),
            tracker.onPageStop("https://final.test/", true, "Final"),
        )
    }

    @Test
    fun redirectTargetsAreValidFinalPages() {
        for (flags in listOf(targetTemporary, targetPermanent)) {
            val tracker = HistoryVisitTracker()
            tracker.onPageStart("https://target.test/")
            assertNull(tracker.onVisited("https://target.test/", flags))
            assertEquals(
                HistoryVisitRecord("https://target.test/", "Target"),
                tracker.onPageStop("https://target.test/", true, "Target"),
            )
        }
    }

    @Test
    fun subframesErrorsAndNonWebUrlsAreSkipped() {
        val tracker = HistoryVisitTracker()
        assertFalse(HistoryVisitFilter.shouldStoreVisit("https://frame.test/", 0))
        assertFalse(
            HistoryVisitFilter.shouldStoreVisit(
                "https://broken.test/",
                top or HistoryVisitFilter.VISIT_UNRECOVERABLE_ERROR,
            ),
        )
        assertFalse(HistoryVisitFilter.shouldStoreVisit("about:blank", top))
        assertFalse(HistoryVisitFilter.shouldStoreVisit("file:///tmp/a.html", top))

        tracker.onPageStart("https://frame.test/")
        assertNull(tracker.onVisited("https://frame.test/", 0))
        assertNull(tracker.onPageStop("https://frame.test/", true, "Frame"))
    }

    @Test
    fun postTrampolineIsSkippedWhenNextRequestStarts() {
        val tracker = HistoryVisitTracker()
        tracker.onPageStart("https://form.test/submit")
        tracker.onVisited("https://form.test/submit", top)

        tracker.onLoadRequest("https://result.test/", isRedirect = true)
        assertNull(tracker.onPageStop("https://form.test/submit", true, "https://form.test/submit"))

        tracker.onVisited("https://result.test/", targetTemporary)
        assertEquals(
            HistoryVisitRecord("https://result.test/", "Result"),
            tracker.onPageStop("https://result.test/", true, "Result"),
        )
    }

    @Test
    fun failedPageLoadDiscardsPendingVisit() {
        val tracker = HistoryVisitTracker()
        tracker.onPageStart("https://broken.test/")
        tracker.onVisited("https://broken.test/", top)
        assertNull(tracker.onPageStop("https://broken.test/", success = false, "Broken"))
        assertNull(tracker.onPageStop("https://broken.test/", success = true, "Broken"))
    }

    @Test
    fun rawUrlTitleOnRedirectWaitsForRealTitle() {
        val tracker = HistoryVisitTracker()
        tracker.onPageStart("https://final.test/")
        tracker.onVisited("https://final.test/", targetTemporary)
        assertNull(tracker.onPageStop("https://final.test/", true, "https://final.test/"))
        assertNull(tracker.onTitleChange("https://final.test/", "https://final.test/"))

        assertEquals(
            HistoryVisitRecord("https://final.test/", "Final"),
            tracker.onTitleChange("https://final.test/", "Final"),
        )
        assertNull(tracker.onTitleChange("https://final.test/", "Later"))
    }

    @Test
    fun rawUrlTitleOnDirectVisitIsStoredAsBlank() {
        val tracker = HistoryVisitTracker()
        tracker.onPageStart("https://direct.test/")
        tracker.onVisited("https://direct.test/", top)
        assertEquals(
            HistoryVisitRecord("https://direct.test/", ""),
            tracker.onPageStop("https://direct.test/", true, "direct.test"),
        )
        assertTrue(HistoryVisitFilter.historyTitle("https://direct.test/", "https://direct.test/").isEmpty())
    }

    @Test
    fun visitArrivingAfterPageStopStillCommitsOnce() {
        val tracker = HistoryVisitTracker()
        tracker.onPageStart("https://late.test/")
        assertNull(tracker.onPageStop("https://late.test/", true, "Late"))
        assertEquals(
            HistoryVisitRecord("https://late.test/", "Late"),
            tracker.onVisited("https://late.test/", top),
        )
        assertNull(tracker.onVisited("https://late.test/", top))
    }
}
