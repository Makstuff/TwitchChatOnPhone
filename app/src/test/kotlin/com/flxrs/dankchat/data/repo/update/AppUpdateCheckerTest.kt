package com.flxrs.dankchat.data.repo.update

import com.flxrs.dankchat.data.repo.update.AppUpdateChecker.GitHubReleaseAssetDto
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class AppUpdateCheckerTest {

    @Test
    fun `compares semantic versions with or without v prefix`() {
        assertTrue(AppUpdateChecker.isRemoteVersionNewer("v1.0.2", "1.0.1"))
        assertTrue(AppUpdateChecker.isRemoteVersionNewer("1.1.0", "1.0.9"))
        assertTrue(AppUpdateChecker.isRemoteVersionNewer("v2.0", "1.9.9"))
        assertFalse(AppUpdateChecker.isRemoteVersionNewer("v1.0.1", "1.0.1"))
        assertFalse(AppUpdateChecker.isRemoteVersionNewer("v1.0.0", "1.0.1"))
        assertFalse(AppUpdateChecker.isRemoteVersionNewer("invalid", "1.0.1"))
    }

    @Test
    fun `normalizes version string from release tags`() {
        assertEquals("1.0.1", AppUpdateChecker.normalizeVersionString("v1.0.1"))
        assertEquals("1.2.3", AppUpdateChecker.normalizeVersionString("Release v1.2.3"))
        assertNull(AppUpdateChecker.normalizeVersionString("latest"))
    }

    @Test
    fun `prefers Twitch-Chat-on-Phone apk asset and falls back to any apk`() {
        val preferred = GitHubReleaseAssetDto(
            name = "Twitch-Chat-on-Phone.apk",
            browserDownloadUrl = "https://github.com/Makstuff/TwitchChatOnPhone/releases/download/v1.0.2/Twitch-Chat-on-Phone.apk",
        )
        val other = GitHubReleaseAssetDto(
            name = "other.apk",
            browserDownloadUrl = "https://example.com/other.apk",
        )
        assertEquals(preferred, AppUpdateChecker.selectApkAsset(listOf(other, preferred)))
        assertEquals(other, AppUpdateChecker.selectApkAsset(listOf(other)))
        assertNull(AppUpdateChecker.selectApkAsset(listOf(GitHubReleaseAssetDto(name = "notes.txt", browserDownloadUrl = "https://example.com/notes.txt"))))
    }
}
