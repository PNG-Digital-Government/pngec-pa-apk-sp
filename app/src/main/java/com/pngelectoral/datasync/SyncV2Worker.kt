package com.pngelectoral.datasync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.pngelectoral.R
import com.pngelectoral.data.db.DatabaseClient
import com.pngelectoral.ui.model.DPOUserData
import com.pngelectoral.ui.model.VotersList
import ApiConstants
import android.provider.Settings
import com.pngelectoral.utility.sharedPreference.SecuredSharedPreferenceWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Phase 1: Kotlin WorkManager Background Sync Worker
 * Operates offline-first (like WhatsApp media upload):
 * 1. Data first: Uploads voter demographic batches via SyncV2Manager
 * 2. Images second: Asynchronously uploads profile & form photos
 * 3. Chained and retried with exponential backoff on network failures
 */
class SyncV2Worker(
    private val appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val CHANNEL_ID = "PNGEC_SYNC_CHANNEL"
        const val NOTIFICATION_ID = 1001
        const val TAG = "PNGEC_SYNC_V2_WORKER"
        const val KEY_WARD_ID = "KEY_WARD_ID"

        /**
         * Enqueues background sync job when a Ward is marked complete or user taps "Sync Now".
         */
        fun enqueueWardSync(context: Context, wardId: Int = 0, isImmediate: Boolean = false) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()

            val data = workDataOf(KEY_WARD_ID to wardId)

            val syncRequest = OneTimeWorkRequestBuilder<SyncV2Worker>()
                .setConstraints(constraints)
                .setInputData(data)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .addTag(TAG)
                .build()

            val workManager = WorkManager.getInstance(context)
            if (isImmediate) {
                workManager.enqueueUniqueWork(
                    "PNGEC_IMMEDIATE_SYNC",
                    ExistingWorkPolicy.REPLACE,
                    syncRequest
                )
            } else {
                workManager.enqueueUniqueWork(
                    "PNGEC_WARD_SYNC_${wardId}",
                    ExistingWorkPolicy.KEEP,
                    syncRequest
                )
            }
        }

        /**
         * Enqueues periodic background sync (every 15 minutes when CONNECTED)
         * Automatically pushes unsynced records to server whenever field network becomes available.
         */
        fun enqueuePeriodicSync(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val periodicSyncRequest = PeriodicWorkRequestBuilder<SyncV2Worker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(TAG)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "PNGEC_PERIODIC_SYNC",
                ExistingPeriodicWorkPolicy.KEEP,
                periodicSyncRequest
            )
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        showProgressNotification("Voter Sync in Progress", "Preparing records...", ongoing = true)
        BackgroundJobTracker.updateSyncProgress(true, "Checking pending voter records...")

        val db = DatabaseClient.getInstance(appContext).appDatabase.votersListDao()
        val pref = SecuredSharedPreferenceWrapper(appContext, "png_electoral")
        val userData = pref.getObject(ApiConstants.DPO_LOGGED_IN_USER_DATA, DPOUserData::class.java)
        val userId = userData?.userId?.toIntOrNull() ?: 1
        val deviceId = Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID) ?: "MOBILE_DEVICE"

        var totalDataSuccess = 0
        var totalDataFailed = 0
        var totalImageSuccess = 0
        var totalImageFailed = 0
        val processedNames = linkedSetOf<String>()

        try {
            // STEP 1: DATA FIRST - Fetch all unsynced voters
            val unsyncedVoters = db.updatedDataOnlyVotersList
            if (!unsyncedVoters.isNullOrEmpty()) {
                val origStatusMap = HashMap<VotersList, String>()
                for (v in unsyncedVoters) {
                    origStatusMap[v] = v.status ?: "UPDATED"
                }

                val batchSize = 50
                val chunks = unsyncedVoters.chunked(batchSize)

                for ((index, batch) in chunks.withIndex()) {
                    val statusMsg = "Uploading voter batch ${index + 1} of ${chunks.size} (${batch.size} records)..."
                    showProgressNotification("Auto-Syncing Voters", statusMsg, ongoing = true)
                    BackgroundJobTracker.updateSyncProgress(true, statusMsg)

                    val batchRes = SyncV2Manager.syncBatchAsync(
                        context = appContext,
                        voters = batch,
                        actionType = "BATCH",
                        userId = userId,
                        deviceId = deviceId
                    )

                    if (!batchRes.status && batchRes.results.isEmpty()) {
                        totalDataFailed += batch.size
                        BackgroundJobTracker.updateSyncProgress(false, "Internet connection lost; auto-sync will retry shortly.")
                        BackgroundJobTracker.recordEvent(
                            context = appContext,
                            category = "SYNC",
                            title = "Auto-Sync Paused (Offline / Network Error)",
                            detail = "${batch.size} voter record(s) waiting for internet. Will retry automatically.",
                            status = "WARNING"
                        )
                        showProgressNotification("Voter Sync Paused", "Network unavailable. Will retry automatically.", ongoing = false)
                        return@withContext Result.retry()
                    }

                    val resMap = batchRes.results.associateBy { it.uploadId }
                    for (voter in batch) {
                        val item = resMap[voter.uploadId]
                        val ok = batchRes.status && item != null &&
                            (item.isSuccess || item.status == "ALREADY_PROCESSED" || item.status == "SUCCESS" || item.status == "QUEUED")
                        val fullName = listOf(voter.fName ?: "", voter.lName ?: "")
                            .filter { it.isNotBlank() }.joinToString(" ").trim()
                        val displayName = if (fullName.isNotEmpty()) fullName else "Elector #${voter.electorId}"
                        processedNames.add(displayName)
                        val origStatus = origStatusMap[voter] ?: "UPDATED"

                        if (ok) {
                            totalDataSuccess++
                        } else {
                            totalDataFailed++
                        }

                        val hasPhotos = !voter.electorProfileImage.isNullOrEmpty() || !voter.electorFormImage.isNullOrEmpty()
                        DailySyncReportHelper.recordVoterSync(
                            context = appContext,
                            electorId = if (item != null && item.electorId > 0) item.electorId else voter.electorId,
                            voterName = displayName,
                            actionStatus = origStatus,
                            wardName = voter.wardName ?: "",
                            locationName = voter.locationName ?: "",
                            dataSynced = ok,
                            photoSummary = if (hasPhotos) "Pending" else "None",
                            errorMessage = if (ok) "" else (item?.errorMessage ?: batchRes.message ?: "Failed")
                        )
                    }
                }
            }

            // STEP 2: IMAGES SECOND - Resumable independent image uploads
            val votersWithImages = db.updatedImageOnlyVotersList
            if (!votersWithImages.isNullOrEmpty()) {
                var imgCount = 0
                for (voter in votersWithImages) {
                    imgCount++
                    val fullName = listOf(voter.fName ?: "", voter.lName ?: "")
                        .filter { it.isNotBlank() }.joinToString(" ").trim()
                    val displayName = if (fullName.isNotEmpty()) fullName else "Elector #${voter.electorId}"
                    processedNames.add(displayName)

                    val imgStatusMsg = "Uploading photos for $displayName ($imgCount/${votersWithImages.size})..."
                    showProgressNotification("Auto-Syncing Photos", imgStatusMsg, ongoing = true)
                    BackgroundJobTracker.updateSyncProgress(true, imgStatusMsg)

                    var allImagesUploaded = true
                    var uploadedForVoter = 0
                    var failedForVoter = 0

                    // Profile Image
                    if (!voter.electorProfileImage.isNullOrEmpty()) {
                        val profRes = SyncV2Manager.uploadVoterImageAsync(
                            context = appContext,
                            electorId = voter.electorId,
                            uploadId = voter.uploadId ?: "",
                            imageType = "profile",
                            imagePath = voter.electorProfileImage
                        )
                        if (profRes.status == true) {
                            totalImageSuccess++
                            uploadedForVoter++
                        } else {
                            allImagesUploaded = false
                            totalImageFailed++
                            failedForVoter++
                        }
                    }

                    // Form Image
                    if (!voter.electorFormImage.isNullOrEmpty()) {
                        val formRes = SyncV2Manager.uploadVoterImageAsync(
                            context = appContext,
                            electorId = voter.electorId,
                            uploadId = voter.uploadId ?: "",
                            imageType = "form",
                            imagePath = voter.electorFormImage
                        )
                        if (formRes.status == true) {
                            totalImageSuccess++
                            uploadedForVoter++
                        } else {
                            allImagesUploaded = false
                            totalImageFailed++
                            failedForVoter++
                        }
                    }

                    // Mark image as uploaded ONLY if every attached image actually succeeded
                    if (allImagesUploaded) {
                        voter.isImageUploaded = 1
                        db.update(voter)
                        db.markImageAsUploaded(voter.electorId, voter.uploadId ?: "")
                    }

                    val photoLabel = when {
                        failedForVoter == 0 && uploadedForVoter > 0 -> "Uploaded ($uploadedForVoter)"
                        uploadedForVoter > 0 && failedForVoter > 0 -> "Partial ($uploadedForVoter OK, $failedForVoter Failed)"
                        failedForVoter > 0 -> "Failed ($failedForVoter)"
                        else -> "None"
                    }
                    DailySyncReportHelper.recordVoterSync(
                        context = appContext,
                        electorId = voter.electorId,
                        voterName = displayName,
                        actionStatus = voter.status ?: "UPDATED",
                        wardName = voter.wardName ?: "",
                        locationName = voter.locationName ?: "",
                        dataSynced = voter.isDataUploaded == 1 || voter.isSyncToServer == 1,
                        photoSummary = photoLabel
                    )
                }
            }

            val didWork = (totalDataSuccess + totalDataFailed + totalImageSuccess + totalImageFailed) > 0
            val dailyPdfPath = if (didWork) DailySyncReportHelper.generateConsolidatedDailyPdf(appContext) else ""
            val namesPreview = if (processedNames.size <= 3) {
                processedNames.joinToString(", ")
            } else {
                processedNames.take(3).joinToString(", ") + " +${processedNames.size - 3} more"
            }

            if (totalDataFailed > 0 || totalImageFailed > 0) {
                val summary = "Voters: $namesPreview\nSynced $totalDataSuccess record(s) & $totalImageSuccess photo(s). Waiting to retry $totalDataFailed record(s), $totalImageFailed photo(s)."
                BackgroundJobTracker.updateSyncProgress(false, summary)
                if (didWork) {
                    BackgroundJobTracker.recordEvent(
                        context = appContext,
                        category = "SYNC",
                        title = "Auto-Sync Needs Retry",
                        detail = summary,
                        status = "WARNING",
                        reportPath = dailyPdfPath
                    )
                }
                showProgressNotification("Voter Sync Incomplete", "$totalImageFailed photo(s) / $totalDataFailed record(s) pending retry.", ongoing = false)
                return@withContext Result.retry()
            }

            if (didWork) {
                val summary = "Voters: $namesPreview\nUploaded $totalDataSuccess record(s) and $totalImageSuccess photo(s). Added to Today's Report."
                BackgroundJobTracker.updateSyncProgress(false, summary)
                BackgroundJobTracker.recordEvent(
                    context = appContext,
                    category = "SYNC",
                    title = "Background Sync Completed",
                    detail = summary,
                    status = "SUCCESS",
                    reportPath = dailyPdfPath
                )
                showProgressNotification("Sync Completed", "$totalDataSuccess voter(s) & $totalImageSuccess photo(s) uploaded ($namesPreview).", ongoing = false)
            } else {
                BackgroundJobTracker.updateSyncProgress(false, "All records up to date (0 pending)")
                val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(NOTIFICATION_ID)
            }
            return@withContext Result.success()

        } catch (e: Exception) {
            BackgroundJobTracker.updateSyncProgress(false, "Sync paused: ${e.message ?: "Unexpected error"} (retry scheduled)")
            BackgroundJobTracker.recordEvent(
                context = appContext,
                category = "SYNC",
                title = "Background Sync Will Retry",
                detail = e.message ?: "Temporary network or server error; auto-retry queued.",
                status = "FAILED"
            )
            showProgressNotification("Voter Sync Retry Scheduled", e.message ?: "Will retry automatically.", ongoing = false)
            return@withContext Result.retry()
        }
    }

    private fun showProgressNotification(title: String, content: String, ongoing: Boolean = true) {
        val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "PNGEC Sync Service",
                NotificationManager.IMPORTANCE_LOW
            )
            notificationManager.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .build()

        notificationManager.notify(NOTIFICATION_ID, notification)
    }
}
