package com.oxide.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadInfoTest {

    private fun info(name: String, mimeType: String = "application/octet-stream") =
        DownloadInfo(fileName = name, mimeType = mimeType, size = null)

    @Test
    fun warnsOnlyForInstallableOrRunnableFiles() {
        assertTrue(isDangerousDownload(info("app.apk")))
        assertTrue(isDangerousDownload(info("setup.EXE")))
        assertTrue(isDangerousDownload(info("package.bin", "application/vnd.android.package-archive")))
        assertFalse(isDangerousDownload(info("report.pdf")))
        assertFalse(isDangerousDownload(info("archive.zip")))
        assertFalse(isDangerousDownload(info("apk")))
    }

    @Test
    fun fileBadgeShowsExtensionAndTypeColor() {
        assertEquals("APK", downloadFileBadge("app.apk", "application/octet-stream").label)
        assertEquals("RAR", downloadFileBadge("bundle.RAR", "application/octet-stream").label)
        assertEquals("ZIP", downloadFileBadge("archive.zip", "application/zip").label)
        assertEquals("PDF", downloadFileBadge("document.pdf", "application/pdf").label)
        assertEquals("APK", downloadFileBadge("download", "application/vnd.android.package-archive").label)
        assertEquals("ZIP", downloadFileBadge("download", "application/zip").label)
        assertTrue(downloadFileBadge("app.apk", "").color != downloadFileBadge("x.zip", "").color)
        assertTrue(downloadFileBadge("x.rar", "").color != downloadFileBadge("x.zip", "").color)
    }

    @Test
    fun detectsApkByExtensionOrMimeType() {
        assertTrue(isApkDownload("app.apk", "application/octet-stream"))
        assertTrue(isApkDownload("APP.APK", ""))
        assertTrue(isApkDownload("download", "application/vnd.android.package-archive"))
        assertFalse(isApkDownload("archive.zip", "application/zip"))
        assertFalse(isApkDownload("apk", "text/plain"))
    }
}
