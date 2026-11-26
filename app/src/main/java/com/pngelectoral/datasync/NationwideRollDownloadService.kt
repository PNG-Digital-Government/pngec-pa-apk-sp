package com.pngelectoral.datasync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.pngelectoral.BuildConfig
import com.pngelectoral.R
import com.pngelectoral.data.offline.NationwideRollManager
import com.pngelectoral.ui.activity.SettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.text.NumberFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Background Foreground Service for downloading and installing the 5M+ Nationwide Offline Roll.
 * Survives screen-off / sleep with a partial WakeLock, prevents duplicate parallel sessions,
 * and posts completion notifications.
 */
class NationwideRollDownloadService : Service() {

    companion object {
        const val CHANNEL_ID = "PNGEC_ROLL_DOWNLOAD_CHANNEL"
        const val NOTIFICATION_PROGRESS_ID = 2001
        const val NOTIFICATION_COMPLETE_ID = 2002
        const val ACTION_STATUS_BROADCAST = "com.pngelectoral.NATIONWIDE_ROLL_DOWNLOAD_STATUS"
        const val EXTRA_STATUS = "status" // RUNNING, COMPLETED, FAILED
        const val EXTRA_PROGRESS = "progress"
        const val EXTRA_MESSAGE = "message"

        @Volatile
        var isDownloading: Boolean = false
            private set

        /**
         * Starts the download service unless a download is already in progress.
         * Returns true if a new download session was started, false if already running.
         */
        fun startDownload(context: Context): Boolean {
            if (isDownloading) {
                return false
            }
            val intent = Intent(context, NationwideRollDownloadService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            return true
        }
    }

    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()

        if (isDownloading) {
            return START_NOT_STICKY
        }

        isDownloading = true
        startForeground(
            NOTIFICATION_PROGRESS_ID,
            buildProgressNotification("Downloading National Roll", "Connecting to server...", 0, indeterminate = true)
        )
        BackgroundJobTracker.updateDownloadProgress(true, 0, "Connecting to server...")
        broadcastStatus("RUNNING", 0, "Connecting to server...")

        serviceScope.launch {
            acquireWakeLock()
            try {
                executeDownload()
            } finally {
                releaseWakeLock()
                isDownloading = false
                stopForeground(true)
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceJob.cancel()
        releaseWakeLock()
        isDownloading = false
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PNGEC::NationwideRollDownloadLock")
            wakeLock?.setReferenceCounted(false)
            wakeLock?.acquire(45 * 60 * 1000L) // max 45 minutes safety cap
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun executeDownload() {
        val targetFile = NationwideRollManager.getDefaultStorageFile(this)
        if (targetFile.parentFile?.exists() == false) {
            targetFile.parentFile?.mkdirs()
        }
        val tempFile = File(targetFile.parentFile, "temp_nationwide_roll.download")
        val tempZipFile = File(targetFile.parentFile, "temp_nationwide_roll.zip")
        val stagedDbFile = File(targetFile.parentFile, "temp_nationwide_roll_extracted.db")

        var success = false
        var errorMsg = ""

        try {
            val rawBase = BuildConfig.BASE_URL
            val hostUri = URI(rawBase)
            val rootUrl = "${hostUri.scheme}://${hostUri.host}${if (hostUri.port > 0) ":${hostUri.port}" else ""}"

            val candidateUrls = listOf(
                "$rootUrl/uploads/offline_roll/pngec_nationwide_roll.zip",
                "$rootUrl/uploads/OfflineRolls/pngec_nationwide_roll.zip",
                "$rootUrl/uploads/offline_roll/pngec_nationwide_roll.db",
                "$rootUrl/uploads/OfflineRolls/pngec_nationwide_roll.db",
                "${rawBase}Voter/DownloadNationwideRoll"
            )

            var connectedConn: HttpURLConnection? = null
            var activeUrl = ""

            for (testUrl in candidateUrls) {
                try {
                    val conn = URL(testUrl).openConnection() as HttpURLConnection
                    conn.requestMethod = "GET"
                    conn.connectTimeout = 15000
                    conn.readTimeout = 120000
                    conn.connect()
                    if (conn.responseCode in 200..299) {
                        connectedConn = conn
                        activeUrl = testUrl
                        break
                    } else {
                        conn.disconnect()
                    }
                } catch (_: Exception) {
                }
            }

            if (connectedConn == null) {
                errorMsg = "National roll database file is not available on the server."
            } else {
                val isZip = activeUrl.endsWith(".zip", ignoreCase = true)
                val destination = if (isZip) tempZipFile else tempFile
                if (destination.exists()) destination.delete()

                val contentLength = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    connectedConn.contentLengthLong
                } else {
                    connectedConn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                }

                BufferedInputStream(connectedConn.inputStream, 32768).use { input ->
                    FileOutputStream(destination).use { output ->
                        val buffer = ByteArray(32768)
                        var bytesRead: Int
                        var totalDownloaded = 0L
                        var lastNotifyTime = 0L

                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                            totalDownloaded += bytesRead

                            val now = System.currentTimeMillis()
                            if (now - lastNotifyTime >= 600L) {
                                lastNotifyTime = now
                                val downloadedMb = totalDownloaded / (1024L * 1024L)
                                if (contentLength > 0) {
                                    val totalMb = contentLength / (1024L * 1024L)
                                    val progress = ((totalDownloaded * 100L) / contentLength).toInt().coerceIn(0, 100)
                                    val msg = "Downloading National Roll: $downloadedMb MB / $totalMb MB ($progress%)"
                                    notifyProgress("Downloading National Roll", msg, progress, false)
                                    BackgroundJobTracker.updateDownloadProgress(true, progress, msg)
                                    broadcastStatus("RUNNING", progress, msg)
                                } else {
                                    val msg = "Downloaded: $downloadedMb MB..."
                                    notifyProgress("Downloading National Roll", msg, 0, true)
                                    BackgroundJobTracker.updateDownloadProgress(true, 0, msg)
                                    broadcastStatus("RUNNING", 0, msg)
                                }
                            }
                        }
                        output.flush()
                    }
                }
                connectedConn.disconnect()

                notifyProgress("Installing National Roll", "Extracting and verifying database...", 100, true)
                BackgroundJobTracker.updateDownloadProgress(true, 100, "Extracting and verifying database...")
                broadcastStatus("RUNNING", 100, "Extracting and verifying database...")

                if (stagedDbFile.exists()) stagedDbFile.delete()

                if (isZip) {
                    ZipInputStream(BufferedInputStream(FileInputStream(tempZipFile), 32768)).use { zis ->
                        var ze: ZipEntry? = zis.nextEntry
                        while (ze != null) {
                            if (ze.name.endsWith(".db", ignoreCase = true) || ze.name.contains("pngec_nationwide_roll")) {
                                FileOutputStream(stagedDbFile).use { fos ->
                                    val zBuffer = ByteArray(32768)
                                    var zRead: Int
                                    while (zis.read(zBuffer).also { zRead = it } != -1) {
                                        fos.write(zBuffer, 0, zRead)
                                    }
                                    fos.flush()
                                }
                                break
                            }
                            ze = zis.nextEntry
                        }
                    }
                    tempZipFile.delete()
                } else {
                    tempFile.renameTo(stagedDbFile)
                }

                if (stagedDbFile.exists() && stagedDbFile.length() > 0) {
                    if (targetFile.exists()) targetFile.delete()
                    stagedDbFile.renameTo(targetFile)

                    val voterCount = NationwideRollManager.getInstalledVoterCount(this)
                    if (voterCount >= 0L) {
                        success = true
                    } else {
                        if (targetFile.exists()) targetFile.delete()
                        errorMsg = "Downloaded file is not a valid National Roll SQLite database."
                    }
                } else {
                    errorMsg = "Downloaded package did not contain a valid SQLite database."
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            errorMsg = e.localizedMessage ?: "Unexpected download error"
        }

        if (success) {
            val sizeLabel = NationwideRollManager.getInstalledSizeFormatted(this)
            val voterCount = NationwideRollManager.getInstalledVoterCount(this)
            val formattedCount = NumberFormat.getInstance().format(voterCount.coerceAtLeast(0L))
            val msg = if (voterCount == 0L) {
                "National Electoral Roll downloaded ($sizeLabel), but contains 0 voter records."
            } else {
                "National Electoral Roll installed ($sizeLabel, $formattedCount voters). Offline search is ready."
            }
            val statusFlag = if (voterCount == 0L) "WARNING" else "SUCCESS"
            BackgroundJobTracker.updateDownloadProgress(false, 100, msg)
            BackgroundJobTracker.recordEvent(
                this,
                category = "DOWNLOAD",
                title = "National Roll Download Complete",
                detail = msg,
                status = statusFlag
            )
            postCompletionNotification("National Roll Download Complete", msg)
            broadcastStatus("COMPLETED", 100, msg)
        } else {
            val finalErr = if (errorMsg.isNotEmpty()) errorMsg else "Download failed. Please check connection and retry."
            BackgroundJobTracker.updateDownloadProgress(false, 0, finalErr)
            BackgroundJobTracker.recordEvent(
                this,
                category = "DOWNLOAD",
                title = "National Roll Download Failed",
                detail = finalErr,
                status = "FAILED"
            )
            postCompletionNotification("National Roll Download Failed", finalErr)
            broadcastStatus("FAILED", 0, finalErr)
        }
    }

    private fun broadcastStatus(status: String, progress: Int, message: String) {
        val intent = Intent(ACTION_STATUS_BROADCAST).apply {
            putExtra(EXTRA_STATUS, status)
            putExtra(EXTRA_PROGRESS, progress)
            putExtra(EXTRA_MESSAGE, message)
        }
        sendBroadcast(intent)
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "PNGEC Offline Roll Download",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildProgressNotification(
        title: String,
        content: String,
        progress: Int,
        indeterminate: Boolean
    ) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setContentTitle(title)
        .setContentText(content)
        .setStyle(NotificationCompat.BigTextStyle().bigText(content))
        .setSmallIcon(R.mipmap.ic_launcher)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setProgress(100, progress, indeterminate)
        .build()

    private fun notifyProgress(title: String, content: String, progress: Int, indeterminate: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_PROGRESS_ID, buildProgressNotification(title, content, progress, indeterminate))
    }

    private fun postCompletionNotification(title: String, content: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, SettingsActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getActivity(this, 0, openIntent, flags)

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        nm.notify(NOTIFICATION_COMPLETE_ID, notification)
    }
}
