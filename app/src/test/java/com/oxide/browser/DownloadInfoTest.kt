package com.oxide.browser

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
}
