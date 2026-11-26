package com.pngelectoral.ui.activity

import ApiConstants
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.pngelectoral.BuildConfig
import com.pngelectoral.R
import com.pngelectoral.base.BaseActivity
import com.pngelectoral.data.db.DatabaseClient
import com.pngelectoral.datasync.BackgroundJobTracker
import com.pngelectoral.datasync.SyncReportGenerator
import com.pngelectoral.datasync.SyncV2Worker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.CoroutineContext

/**
 * Feedback 6: Dedicated Sync Schedule screen.
 * Replaces the old "Data Only / Data and Images" dialog with a single "Start Sync" checkbox
 * (syncing all data, voter photos, and Form 11 images) plus a live schedule history table
 * showing status, date started, date completed, and number of records affected.
 */
class SyncScheduleActivity : BaseActivity(), CoroutineScope {

    private lateinit var job: Job
    override val coroutineContext: CoroutineContext
        get() = Dispatchers.Main + job

    private var filterType: String = ApiConstants.PNGEC_GEO_STRUCTURE
    private var wardDisplay: String = "-"

    private lateinit var tvWardSummary: TextView
    private lateinit var tvPendingSummary: TextView
    private lateinit var cbStartSync: CheckBox
    private lateinit var btnOk: Button
    private lateinit var btnCancel: Button
    private lateinit var btnBack: ImageButton
    private lateinit var llScheduleList: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sync_schedule)
        job = Job()

        filterType = intent.getStringExtra(ApiConstants.FILTER_TYPE) ?: ApiConstants.PNGEC_GEO_STRUCTURE

        tvWardSummary = findViewById(R.id.tvWardSummary)
        tvPendingSummary = findViewById(R.id.tvPendingSummary)
        cbStartSync = findViewById(R.id.cbStartSync)
        btnOk = findViewById(R.id.btnOk)
        btnCancel = findViewById(R.id.btnCancel)
        btnBack = findViewById(R.id.btnBack)
        llScheduleList = findViewById(R.id.llScheduleList)

        btnBack.setOnClickListener { finish() }
        btnCancel.setOnClickListener { finish() }

        btnOk.setOnClickListener {
            if (!cbStartSync.isChecked) {
                AlertDialog.Builder(this)
                    .setTitle("Start Sync Required")
                    .setMessage("Please check the 'Start Sync' checkbox first, then click OK to schedule synchronization.")
                    .setPositiveButton("OK", null)
                    .show()
                return@setOnClickListener
            }

            if (BackgroundJobTracker.hasActiveScheduledSync(this)) {
                AlertDialog.Builder(this)
                    .setTitle("Sync Already Scheduled")
                    .setMessage("A background sync is already scheduled or running for Ward $wardDisplay. Please check the app notification bell for live updates.")
                    .setPositiveButton("OK", null)
                    .show()
                return@setOnClickListener
            }

            val scheduleId = BackgroundJobTracker.createSchedule(
                context = this,
                wardLabel = wardDisplay,
                filterType = filterType
            )
            SyncV2Worker.enqueueScheduledSync(
                context = this,
                scheduleId = scheduleId,
                filterType = filterType
            )
            cbStartSync.isChecked = false

            AlertDialog.Builder(this)
                .setTitle("Sync Scheduled")
                .setMessage(
                    "Background sync has been scheduled for Ward $wardDisplay.\n\n" +
                        "Notification alerts will be provided in the app notification bell for:\n" +
                        "• Sync start & Field Tally Summary Report\n" +
                        "• Any internet disruption & completion counts\n" +
                        "• Final Sync Voters Data Report"
                )
                .setPositiveButton("OK") { _, _ ->
                    refreshSummaryAndSchedules()
                }
                .show()
        }

        BackgroundJobTracker.schedulesUpdated.observe(this) {
            refreshSummaryAndSchedules()
        }
        BackgroundJobTracker.syncProgress.observe(this) {
            refreshSummaryAndSchedules()
        }

        refreshSummaryAndSchedules()
    }

    override fun onResume() {
        super.onResume()
        refreshSummaryAndSchedules()
    }

    override fun onDestroy() {
        job.cancel()
        super.onDestroy()
    }

    private fun refreshSummaryAndSchedules() {
        launch(Dispatchers.Main) {
            val info = withContext(Dispatchers.IO) {
                val wc = SyncReportGenerator.resolveWardContext(this@SyncScheduleActivity, filterType)
                val dao = DatabaseClient.getInstance(this@SyncScheduleActivity).appDatabase.votersListDao()
                val pendingData = dao.updatedDataOnlyVotersList?.size ?: 0
                val pendingImages = dao.updatedImageOnlyVotersList?.size ?: 0
                val schedules = BackgroundJobTracker.getSchedules(this@SyncScheduleActivity)
                Triple(wc, Pair(pendingData, pendingImages), schedules)
            }

            val wc = info.first
            val pendingData = info.second.first
            val pendingImages = info.second.second
            val schedules = info.third

            wardDisplay = wc.wardDisplay
            tvWardSummary.text = "Ward: ${wc.wardDisplay}"
            tvPendingSummary.text = "Pending to sync: $pendingData voter record(s), $pendingImages voter/photo item(s)"

            renderSchedules(schedules)
        }
    }

    private fun renderSchedules(schedules: List<BackgroundJobTracker.SyncScheduleEntry>) {
        llScheduleList.removeAllViews()
        val dp = resources.displayMetrics.density
        fun toPx(v: Int): Int = (v * dp).toInt()

        if (schedules.isEmpty()) {
            llScheduleList.addView(TextView(this).apply {
                text = "No sync schedules recorded yet. Check 'Start Sync' above and click OK to schedule."
                setTextColor(Color.parseColor("#64748B"))
                textSize = 13f
                setPadding(toPx(4), toPx(8), toPx(4), toPx(8))
            })
            return
        }

        for (entry in schedules) {
            val statusColor = when (entry.status) {
                "COMPLETED" -> "#1B5E20"
                "COMPLETED_WITH_ERRORS" -> "#E65100"
                "PAUSED_OFFLINE" -> "#E65100"
                "FAILED" -> "#B71C1C"
                else -> "#0D47A1"
            }
            val cardBg = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 8f * dp
                setStroke(1, Color.parseColor("#CBD5E1"))
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg
                setPadding(toPx(12), toPx(10), toPx(12), toPx(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = toPx(10) }
            }

            card.addView(TextView(this).apply {
                text = "Ward: ${entry.wardLabel}  •  ${entry.status}"
                setTextColor(Color.parseColor(statusColor))
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = "Date Started: ${entry.dateStarted}"
                setTextColor(Color.parseColor("#334155"))
                textSize = 12.5f
                setPadding(0, toPx(4), 0, 0)
            })
            card.addView(TextView(this).apply {
                text = "Date Completed: ${entry.dateCompleted}"
                setTextColor(Color.parseColor("#334155"))
                textSize = 12.5f
                setPadding(0, toPx(2), 0, 0)
            })
            card.addView(TextView(this).apply {
                text = "Records Affected: ${entry.recordsAffected}"
                setTextColor(Color.parseColor("#0F172A"))
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, toPx(2), 0, 0)
            })

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, toPx(8), 0, 0)
            }
            if (entry.fieldTallyReportPath.isNotEmpty() && File(entry.fieldTallyReportPath).exists()) {
                btnRow.addView(Button(this).apply {
                    text = "Field Tally PDF"
                    textSize = 11f
                    isAllCaps = false
                    setOnClickListener { openReport(entry.fieldTallyReportPath) }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = toPx(6)
                    }
                })
            }
            if (entry.syncReportPath.isNotEmpty() && File(entry.syncReportPath).exists()) {
                btnRow.addView(Button(this).apply {
                    text = "Sync Data PDF"
                    textSize = 11f
                    isAllCaps = false
                    setOnClickListener { openReport(entry.syncReportPath) }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
            }
            if (btnRow.childCount > 0) {
                card.addView(btnRow)
            }

            llScheduleList.addView(card)
        }
    }

    private fun openReport(path: String) {
        try {
            val file = File(path)
            if (!file.exists()) {
                Toast.makeText(this, "Report file not found.", Toast.LENGTH_SHORT).show()
                return
            }
            val uri = FileProvider.getUriForFile(this, "${BuildConfig.APPLICATION_ID}.fileProvider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/pdf")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Open Report PDF"))
        } catch (e: Exception) {
            Toast.makeText(this, "Report saved at: $path", Toast.LENGTH_LONG).show()
        }
    }
}
