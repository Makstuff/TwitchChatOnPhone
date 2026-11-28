package com.flxrs.dankchat.data.repo.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.annotation.Keep
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.flxrs.dankchat.BuildConfig
import com.flxrs.dankchat.R
import com.flxrs.dankchat.di.DispatchersProvider
import com.flxrs.dankchat.di.WebSocketOkHttpClient
import com.flxrs.dankchat.preferences.DankChatPreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koin.core.annotation.Named
import org.koin.core.annotation.Single

@Single
class AppUpdateChecker(
    private val context: Context,
    @Named(type = WebSocketOkHttpClient::class) private val okHttpClient: OkHttpClient,
    private val preferenceStore: DankChatPreferenceStore,
    private val json: Json,
    private val dispatchersProvider: DispatchersProvider,
) {
    private val scope = CoroutineScope(dispatchersProvider.io + SupervisorJob())
    private val checkMutex = Mutex()

    @Volatile
    private var lastCheckedAtMillis: Long = 0L

    @Keep
    @Serializable
    data class GitHubReleaseDto(
        @SerialName("tag_name") val tagName: String = "",
        val name: String = "",
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val assets: List<GitHubReleaseAssetDto> = emptyList(),
    )

    @Keep
    @Serializable
    data class GitHubReleaseAssetDto(
        val name: String = "",
        @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    )

    fun checkForUpdatesIfNeeded(force: Boolean = false) {
        scope.launch {
            checkMutex.withLock {
                val now = System.currentTimeMillis()
                if (!force && lastCheckedAtMillis > 0L && (now - lastCheckedAtMillis) < CHECK_INTERVAL_MS) {
                    return@withLock
                }
                if (!canPostNotifications()) {
                    return@withLock
                }

                val release = fetchLatestRelease() ?: return@withLock
                lastCheckedAtMillis = now

                if (release.draft || release.prerelease) {
                    return@withLock
                }

                val remoteRawVersion = release.tagName.ifBlank { release.name }
                val normalizedRemoteVersion = normalizeVersionString(remoteRawVersion) ?: return@withLock
                if (!isRemoteVersionNewer(remoteVersion = remoteRawVersion, currentVersion = BuildConfig.VERSION_NAME)) {
                    return@withLock
                }

                val apkAsset = selectApkAsset(release.assets) ?: return@withLock

                val alreadyNotifiedRecently =
                    preferenceStore.lastUpdateNotifiedVersion == normalizedRemoteVersion &&
                        (now - preferenceStore.lastUpdateNotifiedAtMillis) < RENOTIFY_SAME_VERSION_MS
                if (!force && alreadyNotifiedRecently) {
                    return@withLock
                }

                postUpdateNotification(
                    version = normalizedRemoteVersion,
                    apkDownloadUrl = apkAsset.browserDownloadUrl,
                )
                preferenceStore.lastUpdateNotifiedVersion = normalizedRemoteVersion
                preferenceStore.lastUpdateNotifiedAtMillis = now
            }
        }
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private suspend fun fetchLatestRelease(): GitHubReleaseDto? = withContext(dispatchersProvider.io) {
        runCatching {
            val request = Request.Builder()
                .url(LATEST_RELEASE_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "TwitchChatOnPhone/${BuildConfig.VERSION_NAME}")
                .cacheControl(CacheControl.FORCE_NETWORK)
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body.string()
                json.decodeFromString<GitHubReleaseDto>(body)
            }
        }.onFailure {
            Log.w(TAG, "Failed to check latest GitHub release: ${it.message}")
        }.getOrNull()
    }

    private fun postUpdateNotification(version: String, apkDownloadUrl: String) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                UPDATE_CHANNEL_ID,
                context.getString(R.string.update_notification_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            )
            manager.createNotificationChannel(channel)
        }

        val pendingIntentFlags = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            else                                           -> PendingIntent.FLAG_UPDATE_CURRENT
        }

        val downloadIntent = Intent(Intent.ACTION_VIEW, apkDownloadUrl.toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pendingDownloadIntent = PendingIntent.getActivity(
            context,
            UPDATE_NOTIFICATION_INTENT_CODE,
            downloadIntent,
            pendingIntentFlags,
        )

        val notification = NotificationCompat.Builder(context, UPDATE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_icon)
            .setContentTitle(context.getString(R.string.update_notification_title, version))
            .setContentText(context.getString(R.string.update_notification_message))
            .setContentIntent(pendingDownloadIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        manager.notify(UPDATE_NOTIFICATION_ID, notification)
    }

    companion object {
        private const val TAG = "AppUpdateChecker"
        private const val LATEST_RELEASE_API_URL = "https://api.github.com/repos/Makstuff/TwitchChatOnPhone/releases/latest"
        private const val UPDATE_CHANNEL_ID = "com.makstuff.twitchchatonphone.updates"
        const val UPDATE_NOTIFICATION_ID = 88888
        private const val UPDATE_NOTIFICATION_INTENT_CODE = 88889

        private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1_000L
        private const val RENOTIFY_SAME_VERSION_MS = 24 * 60 * 60 * 1_000L
        private val VERSION_REGEX = Regex("""(\d+(?:\.\d+)+)""")

        @VisibleForTesting
        fun normalizeVersionString(raw: String): String? {
            val match = VERSION_REGEX.find(raw.trim()) ?: return null
            return match.groupValues[1]
        }

        @VisibleForTesting
        fun isRemoteVersionNewer(remoteVersion: String, currentVersion: String): Boolean {
            val remoteParts = normalizeVersionString(remoteVersion)
                ?.split('.')
                ?.mapNotNull(String::toIntOrNull)
                ?.takeIf { it.isNotEmpty() }
                ?: return false
            val currentParts = normalizeVersionString(currentVersion)
                ?.split('.')
                ?.mapNotNull(String::toIntOrNull)
                ?.takeIf { it.isNotEmpty() }
                ?: return false

            val maxLen = maxOf(remoteParts.size, currentParts.size)
            for (i in 0 until maxLen) {
                val r = remoteParts.getOrElse(i) { 0 }
                val c = currentParts.getOrElse(i) { 0 }
                if (r != c) return r > c
            }
            return false
        }

        @VisibleForTesting
        fun selectApkAsset(assets: List<GitHubReleaseAssetDto>): GitHubReleaseAssetDto? {
            return assets.firstOrNull {
                it.name.equals("Twitch-Chat-on-Phone.apk", ignoreCase = true) && it.browserDownloadUrl.isNotBlank()
            } ?: assets.firstOrNull {
                it.name.endsWith(".apk", ignoreCase = true) && it.browserDownloadUrl.isNotBlank()
            }
        }
    }
}
