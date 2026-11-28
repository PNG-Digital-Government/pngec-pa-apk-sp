package com.pngelectoral.datasync

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Shared tracker for background downloads, scheduled voter/image sync jobs,
 * unread notification badges, sync schedule ledger, and sync summary reports.
 */
object BackgroundJobTracker {

    private const val PREF_NAME = "pngec_background_jobs"
    private const val KEY_HISTORY_JSON = "job_history_json"
    private const val KEY_UNREAD_COUNT = "unread_count"
    private const val KEY_LAST_REPORT_PATH = "last_sync_report_path"
    private const val KEY_SCHEDULES_JSON = "sync_schedules_json"
    private const val KEY_ACTIVE_SCHEDULE_ID = "active_schedule_id"
    private const val KEY_ACTIVE_FILTER_TYPE = "active_filter_type"
    private const val KEY_NOTIFIED_START_FOR_ID = "notified_start_for_id"
    private const val MAX_HISTORY = 40
    private const val MAX_SCHEDULES = 30

    data class JobEvent(
        val id: String,
        val category: String, // "DOWNLOAD" or "SYNC"
        val title: String,
        val detail: String,
        val status: String, // "RUNNING", "SUCCESS", "WARNING", "FAILED"
        val timestamp: String,
        val reportPath: String = ""
    )

    data class SyncScheduleEntry(
        val scheduleId: String,
        val wardLabel: String,
        val status: String, // "SCHEDULED", "RUNNING", "PAUSED_OFFLINE", "COMPLETED", "FAILED"
        val dateStarted: String,
        val dateCompleted: String = "-",
        val recordsAffected: String = "0 voter(s), 0 file(s)",
        val fieldTallyReportPath: String = "",
        val syncReportPath: String = ""
    )

    data class DownloadProgress(
        val isRunning: Boolean = false,
        val progressPercent: Int = 0,
        val message: String = ""
    )

    data class SyncProgress(
        val isRunning: Boolean = false,
        val statusText: String = "Idle",
        val lastUpdated: String = ""
    )

    private val _downloadProgress = MutableLiveData(DownloadProgress())
    val downloadProgress: LiveData<DownloadProgress> = _downloadProgress

    private val _syncProgress = MutableLiveData(SyncProgress())
    val syncProgress: LiveData<SyncProgress> = _syncProgress

    private val _unreadCount = MutableLiveData(0)
    val unreadCount: LiveData<Int> = _unreadCount

    private val _schedulesUpdated = MutableLiveData(0L)
    val schedulesUpdated: LiveData<Long> = _schedulesUpdated

    fun nowFormatted(): String =
        SimpleDateFormat("dd-MM-yyyy hh:mm a", Locale.US).format(Date())

    fun updateDownloadProgress(isRunning: Boolean, percent: Int, message: String) {
        _downloadProgress.postValue(DownloadProgress(isRunning, percent.coerceIn(0, 100), message))
    }

    fun updateSyncProgress(isRunning: Boolean, statusText: String) {
        _syncProgress.postValue(SyncProgress(isRunning, statusText, nowFormatted()))
    }

    @Synchronized
    fun createSchedule(
        context: Context,
        wardLabel: String,
        filterType: String
    ): String {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SCHEDULES_JSON, "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }

        val scheduleId = UUID.randomUUID().toString().replace("-", "").take(12)
        val entry = JSONObject().apply {
            put("scheduleId", scheduleId)
            put("wardLabel", wardLabel)
            put("status", "SCHEDULED")
            put("dateStarted", nowFormatted())
            put("dateCompleted", "-")
            put("recordsAffected", "Pending...")
            put("fieldTallyReportPath", "")
            put("syncReportPath", "")
        }

        val updated = JSONArray()
        updated.put(entry)
        for (i in 0 until minOf(arr.length(), MAX_SCHEDULES - 1)) {
            updated.put(arr.getJSONObject(i))
        }

        prefs.edit()
            .putString(KEY_SCHEDULES_JSON, updated.toString())
            .putString(KEY_ACTIVE_SCHEDULE_ID, scheduleId)
            .putString(KEY_ACTIVE_FILTER_TYPE, filterType)
            .putString(KEY_NOTIFIED_START_FOR_ID, "")
            .apply()

        _schedulesUpdated.postValue(System.currentTimeMillis())
        return scheduleId
    }

    @Synchronized
    fun updateSchedule(
        context: Context,
        scheduleId: String,
        status: String,
        dateStarted: String? = null,
        dateCompleted: String? = null,
        recordsAffected: String? = null,
        fieldTallyReportPath: String? = null,
        syncReportPath: String? = null,
        clearActive: Boolean = false
    ) {
        if (scheduleId.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SCHEDULES_JSON, "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }

        val updated = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("scheduleId") == scheduleId) {
                obj.put("status", status)
                if (dateStarted != null) obj.put("dateStarted", dateStarted)
                if (dateCompleted != null) obj.put("dateCompleted", dateCompleted)
                if (recordsAffected != null) obj.put("recordsAffected", recordsAffected)
                if (!fieldTallyReportPath.isNullOrEmpty()) obj.put("fieldTallyReportPath", fieldTallyReportPath)
                if (!syncReportPath.isNullOrEmpty()) obj.put("syncReportPath", syncReportPath)
            }
            updated.put(obj)
        }

        val editor = prefs.edit().putString(KEY_SCHEDULES_JSON, updated.toString())
        if (clearActive && prefs.getString(KEY_ACTIVE_SCHEDULE_ID, "") == scheduleId) {
            editor.putString(KEY_ACTIVE_SCHEDULE_ID, "")
        }
        editor.apply()
        _schedulesUpdated.postValue(System.currentTimeMillis())
    }

    fun getSchedules(context: Context): List<SyncScheduleEntry> {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SCHEDULES_JSON, "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        val list = mutableListOf<SyncScheduleEntry>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(
                SyncScheduleEntry(
                    scheduleId = obj.optString("scheduleId"),
                    wardLabel = obj.optString("wardLabel"),
                    status = obj.optString("status"),
                    dateStarted = obj.optString("dateStarted"),
                    dateCompleted = obj.optString("dateCompleted", "-"),
                    recordsAffected = obj.optString("recordsAffected", "0 voter(s), 0 file(s)"),
                    fieldTallyReportPath = obj.optString("fieldTallyReportPath", ""),
                    syncReportPath = obj.optString("syncReportPath", "")
                )
            )
        }
        return list
    }

    fun hasActiveScheduledSync(context: Context): Boolean {
        return getActiveScheduleId(context).isNotBlank()
    }

    fun getActiveScheduleId(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_ACTIVE_SCHEDULE_ID, "") ?: ""
    }

    fun getActiveFilterType(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_ACTIVE_FILTER_TYPE, ApiConstants.PNGEC_GEO_STRUCTURE)
            ?: ApiConstants.PNGEC_GEO_STRUCTURE
    }

    @Synchronized
    fun claimStartNotificationForSchedule(context: Context, scheduleId: String): Boolean {
        if (scheduleId.isBlank()) return false
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val already = prefs.getString(KEY_NOTIFIED_START_FOR_ID, "") ?: ""
        if (already == scheduleId) return false
        prefs.edit().putString(KEY_NOTIFIED_START_FOR_ID, scheduleId).apply()
        return true
    }

    @Synchronized
    fun recordEvent(
        context: Context,
        category: String,
        title: String,
        detail: String,
        status: String,
        reportPath: String = ""
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_HISTORY_JSON, "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }

        val item = JSONObject().apply {
            put("id", System.currentTimeMillis().toString())
            put("category", category)
            put("title", title)
            put("detail", detail)
            put("status", status)
            put("timestamp", nowFormatted())
            put("reportPath", reportPath)
        }

        val updated = JSONArray()
        updated.put(item)
        for (i in 0 until minOf(arr.length(), MAX_HISTORY - 1)) {
            updated.put(arr.getJSONObject(i))
        }

        val newUnread = prefs.getInt(KEY_UNREAD_COUNT, 0) + 1
        val editor = prefs.edit()
            .putString(KEY_HISTORY_JSON, updated.toString())
            .putInt(KEY_UNREAD_COUNT, newUnread)
        if (reportPath.isNotEmpty()) {
            editor.putString(KEY_LAST_REPORT_PATH, reportPath)
        }
        editor.apply()
        _unreadCount.postValue(newUnread)
    }

    fun getEvents(context: Context): List<JobEvent> {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_HISTORY_JSON, "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        val list = mutableListOf<JobEvent>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(
                JobEvent(
                    id = obj.optString("id"),
                    category = obj.optString("category"),
                    title = obj.optString("title"),
                    detail = obj.optString("detail"),
                    status = obj.optString("status"),
                    timestamp = obj.optString("timestamp"),
                    reportPath = obj.optString("reportPath")
                )
            )
        }
        return list
    }

    fun getLastSyncReportPath(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_LAST_REPORT_PATH, "") ?: ""
    }

    fun refreshUnreadCount(context: Context): Int {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val count = prefs.getInt(KEY_UNREAD_COUNT, 0)
        _unreadCount.postValue(count)
        return count
    }

    fun markAllRead(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_UNREAD_COUNT, 0).apply()
        _unreadCount.postValue(0)
    }

    fun updateLastReportPath(context: Context, path: String) {
        if (path.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_LAST_REPORT_PATH, path).apply()
    }

    @Synchronized
    fun clearEvents(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_HISTORY_JSON, "[]")
            .putInt(KEY_UNREAD_COUNT, 0)
            .apply()
        _unreadCount.postValue(0)
    }
}
