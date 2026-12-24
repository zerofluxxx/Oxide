package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun file() = File(folder.root, "downloads.txt")

    private fun entry(
        id: Long,
        status: DownloadStatus,
        url: String = "https://example.com/file.zip",
    ) = DownloadEntry(
        name = "file.zip",
        uri = "",
        size = 100L,
        mimeType = "application/zip",
        downloadedAt = 1000L,
        id = id,
        status = status,
        downloaded = 0L,
        url = url,
    )

    @Test
    fun codecRoundTripKeepsUrlAndPausedStatus() {
        val entries = listOf(
            entry(1L, DownloadStatus.PAUSED)
                .copy(downloaded = 40L, referrer = "https://example.com/page"),
        )
        assertEquals(entries, DownloadCodec.decode(DownloadCodec.encode(entries)))
    }

    @Test
    fun decodesOldEntriesWithoutReferrer() {
        val raw = "oxide-downloads-3\n1|1000|100|40|PAUSED|file.zip||application%2Fzip|https%3A%2F%2Fexample.com%2Ffile.zip"
        val entry = DownloadCodec.decode(raw).single()
        assertEquals("https://example.com/file.zip", entry.url)
        assertEquals("", entry.referrer)
        assertEquals(40L, entry.downloaded)
    }

    @Test
    fun interruptedResumableDownloadLoadsPaused() {
        val store = DownloadStore(file())
        store.add(entry(1L, DownloadStatus.RUNNING))
        val reloaded = DownloadStore(file())
        assertEquals(DownloadStatus.PAUSED, reloaded.find(1L)?.status)
        assertTrue(reloaded.find(1L)!!.canResume)
        assertEquals(listOf(1L), reloaded.consumeInterruptedIds())
        assertTrue(reloaded.consumeInterruptedIds().isEmpty())
    }

    @Test
    fun interruptedNonResumableDownloadLoadsFailed() {
        val store = DownloadStore(file())
        store.add(entry(1L, DownloadStatus.RUNNING, url = "blob:https://example.com/1"))
        val reloaded = DownloadStore(file())
        assertEquals(DownloadStatus.FAILED, reloaded.find(1L)?.status)
        assertFalse(reloaded.find(1L)!!.canResume)
    }

    @Test
    fun clearEmptiesTheListAndPersistsIt() {
        val store = DownloadStore(file())
        var notified = false
        store.addListener { notified = true }
        store.add(entry(1L, DownloadStatus.COMPLETED))
        store.add(entry(2L, DownloadStatus.PAUSED))
        store.clear()
        assertTrue(store.all().isEmpty())
        assertTrue(notified)
        assertTrue(DownloadStore(file()).all().isEmpty())
    }

    @Test
    fun pauseAndResumeToggleRunningStatus() {
        val store = DownloadStore(file())
        store.add(entry(1L, DownloadStatus.RUNNING))
        store.pause(1L)
        assertEquals(DownloadStatus.PAUSED, store.find(1L)?.status)
        assertTrue(store.markRunning(1L))
        assertEquals(DownloadStatus.RUNNING, store.find(1L)?.status)
        assertFalse(store.markRunning(1L))
    }

    @Test
    fun completeFailsAfterRemoval() {
        val store = DownloadStore(file())
        val running = entry(1L, DownloadStatus.RUNNING)
        store.add(running)
        val removed = store.remove(running)
        assertEquals(1L, removed?.id)
        assertNull(store.find(1L))
        assertFalse(store.complete(1L, "file.zip", "content://x", 100L))
        assertTrue(DownloadStore(file()).all().isEmpty())
    }
}
