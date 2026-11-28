package com.pngelectoral.datasync

import ApiConstants
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.pngelectoral.R
import com.pngelectoral.data.db.DatabaseClient
import com.pngelectoral.ui.model.DPOUserData
import com.pngelectoral.ui.model.VotersList
import com.pngelectoral.utility.sharedPreference.SecuredSharedPreferenceWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Feedback 6: Explicit Background Scheduled Sync Worker.
 * Runs ONLY when the DPO explicitly schedules sync via "Start Sync":
 * 0. Registers notification alert: "Sync for Ward {Name and number} has been started."
 * 1. Generates & saves Field Tally Summary Report BEFORE syncing; registers alert with filename & path.
 * 2. Syncs all pending voter data, voter profile photos, and Form 11 images; registers alerts on network disruption & completion count.
 * 3. Generates & saves Sync Voters Data Report; registers final alert and marks the schedule complete.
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
        const val KEY_SCHEDULE_ID = "KEY_SCHEDULE_ID"
        const val KEY_FILTER_TYPE = "KEY_FILTER_TYPE"

        fun enqueueScheduledSync(
            context: Context,
            scheduleId: String,
            filterType: String = ApiConstants.PNGEC_GEO_STRUCTURE
        ) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val data = workDataOf(
                KEY_SCHEDULE_ID to scheduleId,
                KEY_FILTER_TYPE to filterType
            )

            val syncRequest = OneTimeWorkRequestBuilder<SyncV2Worker>()
                .setConstraints(constraints)
                .setInputData(data)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .addTag(TAG)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "PNGEC_SCHEDULED_SYNC_$scheduleId",
                ExistingWorkPolicy.KEEP,
                syncRequest
            )
        }

        fun enqueueWardSync(context: Context, wardId: Int = 0, isImmediate: Boolean = false) {
            val activeScheduleId = BackgroundJobTracker.getActiveScheduleId(context)
            if (activeScheduleId.isBlank()) return
            enqueueScheduledSync(
                context = context,
                scheduleId = activeScheduleId,
                filterType = BackgroundJobTracker.getActiveFilterType(context)
            )
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val scheduleId = inputData.getString(KEY_SCHEDULE_ID)
            ?.takeIf { it.isNotBlank() }
            ?: BackgroundJobTracker.getActiveScheduleId(appContext)

        if (scheduleId.isBlank()) {
            return@withContext Result.success()
        }

        val filterType = inputData.getString(KEY_FILTER_TYPE)
            ?.takeIf { it.isNotBlank() }
            ?: BackgroundJobTracker.getActiveFilterType(appContext)

        val wardContext = SyncReportGenerator.resolveWardContext(appContext, filterType)
        val wardLabel = wardContext.wardDisplay

        showProgressNotification("Scheduled Sync Running", "Preparing Ward $wardLabel...", ongoing = true)
        BackgroundJobTracker.updateSyncProgress(true, "Running sync for Ward $wardLabel...")
        BackgroundJobTracker.updateSchedule(
            context = appContext,
            scheduleId = scheduleId,
            status = "RUNNING"
        )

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
        val syncedForReport = mutableListOf<VotersList>()
        val failedForReport = mutableListOf<VotersList>()

        try {
            // STEP 0 & 1 (Once per schedule): Register start notification + generate pre-sync Field Tally Summary Report
            val isFirstRunForSchedule = BackgroundJobTracker.claimStartNotificationForSchedule(appContext, scheduleId)
            if (isFirstRunForSchedule) {
                BackgroundJobTracker.updateSchedule(
                    context = appContext,
                    scheduleId = scheduleId,
                    status = "RUNNING",
                    dateStarted = BackgroundJobTracker.nowFormatted()
                )
                BackgroundJobTracker.recordEvent(
                    context = appContext,
                    category = "SYNC",
                    title = "Sync Started",
                    detail = "Sync for Ward $wardLabel has been started.",
                    status = "RUNNING"
                )

                showProgressNotification("Generating Field Tally Report", "Saving pre-sync voter list for Ward $wardLabel...", ongoing = true)
                val fieldTallyReport = SyncReportGenerator.generateFieldTallySummaryPdf(appContext, filterType)
                BackgroundJobTracker.updateSchedule(
                    context = appContext,
                    scheduleId = scheduleId,
                    status = "RUNNING",
                    fieldTallyReportPath = fieldTallyReport.fullPath
                )
                BackgroundJobTracker.recordEvent(
                    context = appContext,
                    category = "SYNC",
                    title = "Field Tally Summary Report Generated",
                    detail = "File: ${fieldTallyReport.fileName}\nSaved at: ${fieldTallyReport.fullPath}\nRecords included: ${fieldTallyReport.recordCount}",
                    status = "SUCCESS",
                    reportPath = fieldTallyReport.fullPath
                )
            }

            // STEP 2A: DATA SYNC - Exact Ward-scoped pending voter records (matches Schedule & Field Tally)
            val unsyncedVoters = SyncReportGenerator.getWardPendingDataVoters(appContext, filterType)
            if (unsyncedVoters.isNotEmpty()) {
                val origStatusMap = HashMap<Int, String>()
                unsyncedVoters.forEach { v ->
                    origStatusMap[v.tempElectorId] = v.status ?: "UPDATED"
                }

                val batchSize = 50
                val chunks = unsyncedVoters.chunked(batchSize)

                for ((index, batch) in chunks.withIndex()) {
                    val statusMsg = "Syncing voter batch ${index + 1} of ${chunks.size} (${batch.size} record(s))..."
                    showProgressNotification("Syncing Ward $wardLabel", statusMsg, ongoing = true)
                    BackgroundJobTracker.updateSyncProgress(true, statusMsg)

                    val batchRes = SyncV2Manager.syncBatchAsync(
                        context = appContext,
                        voters = batch,
                        actionType = "BATCH",
                        userId = userId,
                        deviceId = deviceId
                    )

                    if (!batchRes.status && batchRes.results.isEmpty()) {
                        BackgroundJobTracker.updateSyncProgress(false, "Internet disrupted during sync; will retry automatically.")
                        BackgroundJobTracker.updateSchedule(
                            context = appContext,
                            scheduleId = scheduleId,
                            status = "PAUSED_OFFLINE",
                            recordsAffected = "$totalDataSuccess voter(s), $totalImageSuccess file(s) so far"
                        )
                        BackgroundJobTracker.recordEvent(
                            context = appContext,
                            category = "SYNC",
                            title = "Internet Disrupted During Sync",
                            detail = "Sync for Ward $wardLabel paused due to network interruption. Will retry automatically once connection is restored.",
                            status = "WARNING"
                        )
                        showProgressNotification("Sync Paused (Offline)", "Internet disrupted. Will resume automatically when online.", ongoing = false)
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
                        val origStatus = origStatusMap[voter.tempElectorId] ?: (voter.status ?: "UPDATED")

                        val reportRow = cloneForReport(voter, origStatus, if (ok) "SUCCESS" else (item?.errorMessage ?: batchRes.message ?: "Failed"))
                        if (ok) {
                            totalDataSuccess++
                            syncedForReport.add(reportRow)
                        } else {
                            totalDataFailed++
                            failedForReport.add(reportRow)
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

            // STEP 2B: IMAGES SYNC - Ward-scoped voter profile photos & Form 11 images
            val votersWithImages = SyncReportGenerator.getWardPendingImageVoters(appContext, filterType)
            if (votersWithImages.isNotEmpty()) {
                var imgIndex = 0
                for (voter in votersWithImages) {
                    imgIndex++
                    val fullName = listOf(voter.fName ?: "", voter.lName ?: "")
                        .filter { it.isNotBlank() }.joinToString(" ").trim()
                    val displayName = if (fullName.isNotEmpty()) fullName else "Elector #${voter.electorId}"
                    processedNames.add(displayName)

                    val imgStatusMsg = "Uploading photos for $displayName ($imgIndex/${votersWithImages.size})..."
                    showProgressNotification("Syncing Photos - Ward $wardLabel", imgStatusMsg, ongoing = true)
                    BackgroundJobTracker.updateSyncProgress(true, imgStatusMsg)

                    var allImagesUploaded = true
                    var uploadedForVoter = 0
                    var failedForVoter = 0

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
                            if (profRes.message?.contains("Upload failed", ignoreCase = true) == true) {
                                BackgroundJobTracker.updateSchedule(
                                    context = appContext,
                                    scheduleId = scheduleId,
                                    status = "PAUSED_OFFLINE",
                                    recordsAffected = "$totalDataSuccess voter(s), $totalImageSuccess file(s) so far"
                                )
                                BackgroundJobTracker.recordEvent(
                                    context = appContext,
                                    category = "SYNC",
                                    title = "Internet Disrupted During Photo Sync",
                                    detail = "Photo upload interrupted for $displayName in Ward $wardLabel. Will retry automatically.",
                                    status = "WARNING"
                                )
                                showProgressNotification("Sync Paused (Offline)", "Photo upload interrupted. Will retry automatically.", ongoing = false)
                                return@withContext Result.retry()
                            }
                        }
                    }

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
                            if (formRes.message?.contains("Upload failed", ignoreCase = true) == true) {
                                BackgroundJobTracker.updateSchedule(
                                    context = appContext,
                                    scheduleId = scheduleId,
                                    status = "PAUSED_OFFLINE",
                                    recordsAffected = "$totalDataSuccess voter(s), $totalImageSuccess file(s) so far"
                                )
                                BackgroundJobTracker.recordEvent(
                                    context = appContext,
                                    category = "SYNC",
                                    title = "Internet Disrupted During Form 11 Sync",
                                    detail = "Form 11 upload interrupted for $displayName in Ward $wardLabel. Will retry automatically.",
                                    status = "WARNING"
                                )
                                showProgressNotification("Sync Paused (Offline)", "Form 11 upload interrupted. Will retry automatically.", ongoing = false)
                                return@withContext Result.retry()
                            }
                        }
                    }

                    if (allImagesUploaded) {
                        voter.isImageUploaded = 1
                        db.update(voter)
                        db.markImageAsUploaded(voter.electorId, voter.uploadId ?: "")
                    }

                    if (syncedForReport.none { it.tempElectorId == voter.tempElectorId && it.electorId == voter.electorId }) {
                        val reportRow = cloneForReport(
                            voter,
                            voter.status ?: "UPDATED",
                            if (allImagesUploaded) "SUCCESS" else "Photo Upload Failed"
                        )
                        if (allImagesUploaded) syncedForReport.add(reportRow) else failedForReport.add(reportRow)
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

            // Completion count notification
            val affectedSummary = "$totalDataSuccess voter(s), $totalImageSuccess file(s)"
            BackgroundJobTracker.recordEvent(
                context = appContext,
                category = "SYNC",
                title = "Sync Upload Completed",
                detail = "Ward $wardLabel: Synced $totalDataSuccess voter(s) and $totalImageSuccess file(s)." +
                    if (totalDataFailed + totalImageFailed > 0) " ($totalDataFailed record(s), $totalImageFailed file(s) failed)" else "",
                status = if (totalDataFailed + totalImageFailed > 0) "WARNING" else "SUCCESS"
            )

            // STEP 3: Generate & Save Sync Voters Data Report + Final Alert
            showProgressNotification("Generating Sync Report", "Saving Sync Voters Data Report for Ward $wardLabel...", ongoing = true)
            DailySyncReportHelper.generateConsolidatedDailyPdf(appContext)
            val syncDataReport = SyncReportGenerator.generateSyncVotersDataPdf(
                context = appContext,
                syncedVoters = syncedForReport,
                failedVoters = failedForReport,
                filterType = filterType
            )

            val completedAt = SimpleDateFormat("dd-MM-yyyy hh:mm a", Locale.US).format(Date())
            val finalStatus = if (totalDataFailed + totalImageFailed > 0) "COMPLETED_WITH_ERRORS" else "COMPLETED"
            BackgroundJobTracker.updateSchedule(
                context = appContext,
                scheduleId = scheduleId,
                status = finalStatus,
                dateCompleted = completedAt,
                recordsAffected = affectedSummary,
                syncReportPath = syncDataReport.fullPath,
                clearActive = true
            )

            BackgroundJobTracker.updateSyncProgress(false, "Sync completed for Ward $wardLabel ($affectedSummary)")
            BackgroundJobTracker.recordEvent(
                context = appContext,
                category = "SYNC",
                title = "Sync Voters Data Report & Sync Complete",
                detail = "Report: ${syncDataReport.fileName}\nSaved at: ${syncDataReport.fullPath}\nTotal synced: $affectedSummary",
                status = "SUCCESS",
                reportPath = syncDataReport.fullPath
            )
            showProgressNotification(
                "Sync Completed - Ward $wardLabel",
                "Synced $affectedSummary. Sync Voters Data Report saved.",
                ongoing = false
            )
            return@withContext Result.success()

        } catch (e: Exception) {
            BackgroundJobTracker.updateSyncProgress(false, "Sync paused: ${e.message ?: "Unexpected error"} (retry scheduled)")
            BackgroundJobTracker.updateSchedule(
                context = appContext,
                scheduleId = scheduleId,
                status = "PAUSED_OFFLINE"
            )
            BackgroundJobTracker.recordEvent(
                context = appContext,
                category = "SYNC",
                title = "Internet / Sync Error (Will Retry)",
                detail = "Ward $wardLabel: ${e.message ?: "Temporary network or server error; auto-retry queued."}",
                status = "FAILED"
            )
            showProgressNotification("Sync Retry Scheduled", e.message ?: "Will retry automatically.", ongoing = false)
            return@withContext Result.retry()
        }
    }

    private fun cloneForReport(src: VotersList, origStatus: String, transmissionMsg: String): VotersList {
        return VotersList().apply {
            tempElectorId = src.tempElectorId
            electorId = src.electorId
            fName = src.fName
            lName = src.lName
            gender = src.gender
            locationName = src.locationName
            enrolmentFormNumber = src.enrolmentFormNumber
            electorProfileImage = src.electorProfileImage
            status = origStatus
            errorMessage = transmissionMsg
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
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .build()

        notificationManager.notify(NOTIFICATION_ID, notification)
    }
}
