package com.pngelectoral.datasync

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared tracker for background downloads, background voter/image sync jobs,
 * unread notification badges, and sync summary reports.
 */
object BackgroundJobTracker {

    private const val PREF_NAME = "pngec_background_jobs"
    private const val KEY_HISTORY_JSON = "job_history_json"
    private const val KEY_UNREAD_COUNT = "unread_count"
    private const val KEY_LAST_REPORT_PATH = "last_sync_report_path"
    private const val MAX_HISTORY = 30

    data class JobEvent(
        val id: String,
        val category: String, // "DOWNLOAD" or "SYNC"
        val title: String,
        val detail: String,
        val status: String, // "RUNNING", "SUCCESS", "WARNING", "FAILED"
        val timestamp: String,
        val reportPath: String = ""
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

    fun updateDownloadProgress(isRunning: Boolean, percent: Int, message: String) {
        _downloadProgress.postValue(DownloadProgress(isRunning, percent.coerceIn(0, 100), message))
    }

    fun updateSyncProgress(isRunning: Boolean, statusText: String) {
        val now = SimpleDateFormat("dd-MM-yyyy hh:mm a", Locale.US).format(Date())
        _syncProgress.postValue(SyncProgress(isRunning, statusText, now))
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

        val now = SimpleDateFormat("dd-MM-yyyy hh:mm a", Locale.US).format(Date())
        val item = JSONObject().apply {
            put("id", System.currentTimeMillis().toString())
            put("category", category)
            put("title", title)
            put("detail", detail)
            put("status", status)
            put("timestamp", now)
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
