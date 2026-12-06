package com.vmc.motioncues

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UpdaterTest {

    @Test fun versionComparison() {
        assertTrue(Updater.isNewer("1.2", "1.1"))
        assertTrue(Updater.isNewer("1.10", "1.9"))
        assertTrue(Updater.isNewer("2.0", "1.99"))
        assertTrue(Updater.isNewer("1.2.1", "1.2"))
        assertFalse(Updater.isNewer("1.2", "1.2"))
        assertFalse(Updater.isNewer("1.2", "1.2.0"))
        assertFalse(Updater.isNewer("1.1", "1.2"))
    }

    @Test fun parsesGitHubRelease() {
        val json = """
            {"tag_name":"v1.3","name":"Motion Cues 1.3","body":"Better dots",
             "assets":[{"name":"notes.txt","browser_download_url":"https://x/notes.txt"},
                       {"name":"MotionCues.apk","browser_download_url":"https://github.com/o/r/releases/download/v1.3/MotionCues.apk"}]}
        """.trimIndent()
        val r = Updater.parseRelease(json)!!
        assertEquals("1.3", r.versionName)
        assertEquals("https://github.com/o/r/releases/download/v1.3/MotionCues.apk", r.apkUrl)
        assertEquals("Better dots", r.notes)
    }

    @Test fun releaseWithoutApk_isIgnored() {
        assertNull(Updater.parseRelease("""{"tag_name":"v1.3","assets":[]}"""))
        assertNull(Updater.parseRelease("""{"tag_name":"","assets":[{"name":"a.apk","browser_download_url":"u"}]}"""))
    }

    @Test fun releaseUrlPointsAtThisRepo() {
        assertTrue(BuildConfig.UPDATE_URL.endsWith("/releases/latest"))
    }
}
