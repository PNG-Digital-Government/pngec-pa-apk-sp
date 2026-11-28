package com.pngelectoral.ui.activity

import ApiConstants
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.bumptech.glide.Glide
import com.pngelectoral.BuildConfig
import com.pngelectoral.R
import com.pngelectoral.base.BaseActivity
import com.pngelectoral.data.db.DatabaseClient
import com.pngelectoral.datasync.BackgroundJobTracker
import com.pngelectoral.datasync.SyncReportGenerator
import com.pngelectoral.datasync.SyncV2Worker
import com.pngelectoral.ui.model.VotersList
import com.pngelectoral.utility.CommonMethods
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
    private var pendingDataCount: Int = 0
    private var pendingImagesCount: Int = 0
    private var missingGenderOrDobCount: Int = 0
    private var pendingLoaded: Boolean = false

    private lateinit var tvWardSummary: TextView
    private lateinit var tvPendingSummary: TextView
    private lateinit var tvPendingListHeader: TextView
    private lateinit var llPendingVotersList: LinearLayout
    private lateinit var cbStartSync: CheckBox
    private lateinit var btnOk: Button
    private lateinit var btnCancel: Button
    private lateinit var btnBack: ImageView
    private lateinit var llScheduleList: LinearLayout

    private data class PendingVoterItem(
        val voter: VotersList,
        val needsDataSync: Boolean,
        val needsImageSync: Boolean
    )

    private data class ScheduleScreenSnapshot(
        val wardContext: SyncReportGenerator.WardContext,
        val pendingDataCount: Int,
        val pendingImagesCount: Int,
        val missingGenderOrDobCount: Int,
        val statusBreakdown: String,
        val pendingItems: List<PendingVoterItem>,
        val schedules: List<BackgroundJobTracker.SyncScheduleEntry>
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sync_schedule)
        job = Job()

        filterType = intent.getStringExtra(ApiConstants.FILTER_TYPE) ?: ApiConstants.PNGEC_GEO_STRUCTURE

        tvWardSummary = findViewById(R.id.tvWardSummary)
        tvPendingSummary = findViewById(R.id.tvPendingSummary)
        tvPendingListHeader = findViewById(R.id.tvPendingListHeader)
        llPendingVotersList = findViewById(R.id.llPendingVotersList)
        cbStartSync = findViewById(R.id.cbStartSync)
        btnOk = findViewById(R.id.btnOk)
        btnCancel = findViewById(R.id.btnCancel)
        btnBack = findViewById(R.id.btnBack)
        llScheduleList = findViewById(R.id.llScheduleList)

        btnBack.setOnClickListener { finish() }
        btnCancel.setOnClickListener { finish() }

        btnOk.setOnClickListener {
            if (pendingLoaded && missingGenderOrDobCount > 0) {
                cbStartSync.isChecked = false
                AlertDialog.Builder(this)
                    .setTitle("Gender / Date of Birth Missing")
                    .setMessage(
                        "Cannot start sync: $missingGenderOrDobCount voter(s) in Ward $wardDisplay are missing Gender or Date of Birth.\n\n" +
                            "Both Gender and Date of Birth are required for voting. Please update those records in Working Roll before syncing."
                    )
                    .setPositiveButton("OK", null)
                    .show()
                return@setOnClickListener
            }

            if (pendingLoaded && pendingDataCount == 0 && pendingImagesCount == 0) {
                cbStartSync.isChecked = false
                AlertDialog.Builder(this)
                    .setTitle("No Pending Data To Sync")
                    .setMessage("All voter records and images are already synced to the server (0 pending).")
                    .setPositiveButton("OK", null)
                    .show()
                return@setOnClickListener
            }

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
                val pendingDataList = SyncReportGenerator.getWardPendingDataVoters(this@SyncScheduleActivity, filterType)
                val pendingImageList = SyncReportGenerator.getWardPendingImageVoters(this@SyncScheduleActivity, filterType)
                val missingGdList = SyncReportGenerator.getWardVotersMissingGenderOrDob(this@SyncScheduleActivity, filterType)
                val schedules = BackgroundJobTracker.getSchedules(this@SyncScheduleActivity)

                val merged = LinkedHashMap<String, PendingVoterItem>()
                for (v in pendingDataList) {
                    val key = if ((v.electorId ?: 0L) > 0L) "E_${v.electorId}" else "T_${v.tempElectorId}_${v.fName}_${v.lName}"
                    merged[key] = PendingVoterItem(v, needsDataSync = true, needsImageSync = false)
                }
                for (v in pendingImageList) {
                    val key = if ((v.electorId ?: 0L) > 0L) "E_${v.electorId}" else "T_${v.tempElectorId}_${v.fName}_${v.lName}"
                    val existing = merged[key]
                    if (existing != null) {
                        merged[key] = existing.copy(needsImageSync = true)
                    } else {
                        merged[key] = PendingVoterItem(v, needsDataSync = false, needsImageSync = true)
                    }
                }

                val statusCounts = pendingDataList
                    .groupBy { (it.status ?: "UPDATED").trim().ifEmpty { "UPDATED" } }
                    .entries
                    .joinToString(", ") { "${it.key}: ${it.value.size}" }

                ScheduleScreenSnapshot(
                    wardContext = wc,
                    pendingDataCount = pendingDataList.size,
                    pendingImagesCount = pendingImageList.size,
                    missingGenderOrDobCount = missingGdList.size,
                    statusBreakdown = statusCounts,
                    pendingItems = merged.values.toList(),
                    schedules = schedules
                )
            }

            val wc = info.wardContext
            pendingDataCount = info.pendingDataCount
            pendingImagesCount = info.pendingImagesCount
            missingGenderOrDobCount = info.missingGenderOrDobCount
            pendingLoaded = true

            wardDisplay = wc.wardDisplay
            tvWardSummary.text = "Ward: ${wc.wardDisplay}"
            val breakdownSuffix = if (info.statusBreakdown.isNotEmpty()) " (${info.statusBreakdown})" else ""
            val validationWarning = if (missingGenderOrDobCount > 0) {
                "\n⚠ $missingGenderOrDobCount voter(s) missing Gender or Date of Birth — update before sync."
            } else {
                ""
            }
            tvPendingSummary.text =
                "Pending to sync: $pendingDataCount voter record(s)$breakdownSuffix, $pendingImagesCount voter/photo item(s)$validationWarning"
            tvPendingListHeader.text = "Pending Voters To Sync (${info.pendingItems.size})"

            val hasPending = pendingDataCount > 0 || pendingImagesCount > 0
            cbStartSync.isEnabled = hasPending
            if (!hasPending) {
                cbStartSync.isChecked = false
            }

            renderPendingVoters(info.pendingItems)
            renderSchedules(info.schedules)
        }
    }

    private fun renderPendingVoters(items: List<PendingVoterItem>) {
        llPendingVotersList.removeAllViews()
        val dp = resources.displayMetrics.density
        fun toPx(v: Int): Int = (v * dp).toInt()

        if (items.isEmpty()) {
            llPendingVotersList.addView(TextView(this).apply {
                text = "All voter records and images are synced to the server (0 pending)."
                setTextColor(Color.parseColor("#1B5E20"))
                textSize = 13f
                setPadding(toPx(4), toPx(8), toPx(4), toPx(8))
            })
            return
        }

        val maxDisplay = 50
        val inflater = LayoutInflater.from(this)
        for (item in items.take(maxDisplay)) {
            val voter = item.voter
            val cardView = inflater.inflate(R.layout.item_pending_sync_voter, llPendingVotersList, false)

            val ivVoterImage = cardView.findViewById<ImageView>(R.id.ivVoterImage)
            val tvVoterName = cardView.findViewById<TextView>(R.id.tvVoterName)
            val tvVoterId = cardView.findViewById<TextView>(R.id.tvVoterId)
            val tvUpdatedDate = cardView.findViewById<TextView>(R.id.tvUpdatedDate)
            val tvSyncPendingType = cardView.findViewById<TextView>(R.id.tvSyncPendingType)
            val tvVoterLocation = cardView.findViewById<TextView>(R.id.tvVoterLocation)
            val tvVoterStatus = cardView.findViewById<TextView>(R.id.tvVoterStatus)

            val isUnsyncedNewTempId = voter.status.equals("NEW", ignoreCase = true) &&
                (voter.electorId <= 0L || voter.electorId > 1000000000000L)
            val fullName = listOf(
                CommonMethods.getVoterDetails(voter.fName),
                CommonMethods.getVoterDetails(voter.lName)
            ).filter { it.isNotBlank() && it != "-" }.joinToString(" ").ifBlank {
                if (isUnsyncedNewTempId) "New Voter" else "Elector #${voter.electorId}"
            }
            val genderCode = when (CommonMethods.getVoterDetails(voter.gender).trim().uppercase()) {
                "MALE", "M" -> " (M)"
                "FEMALE", "F" -> " (F)"
                else -> ""
            }
            tvVoterName.text = "$fullName$genderCode"

            val idNumber = if (isUnsyncedNewTempId || voter.electorId <= 0L) {
                "0"
            } else {
                voter.electorId.toString()
            }
            tvVoterId.text = "ID - $idNumber"

            val postedRaw = voter.posted?.trim().orEmpty()
            tvUpdatedDate.text = if (postedRaw.isNotEmpty()) {
                postedRaw.substringBefore("T").ifEmpty { postedRaw }
            } else {
                "-"
            }

            val pendingType = when {
                item.needsDataSync && item.needsImageSync -> "Data + Photos Pending"
                item.needsDataSync -> "Data Pending"
                else -> "Photos Pending"
            }
            tvSyncPendingType.text = pendingType

            tvVoterLocation.text = CommonMethods.getVoterDetails(voter.locationName).ifBlank { "-" }
            tvVoterStatus.text = CommonMethods.getVoterDetails(voter.status).ifBlank { "UPDATED" }

            val profilePath = voter.electorProfileImage?.trim().orEmpty()
            if (profilePath.isNotEmpty()) {
                val localFile = File(profilePath)
                if (localFile.exists()) {
                    Glide.with(this)
                        .load(Uri.fromFile(localFile))
                        .placeholder(R.drawable.e_user)
                        .error(R.drawable.e_user)
                        .into(ivVoterImage)
                } else if (profilePath.startsWith("http", ignoreCase = true)) {
                    Glide.with(this)
                        .load(profilePath)
                        .placeholder(R.drawable.e_user)
                        .error(R.drawable.e_user)
                        .into(ivVoterImage)
                } else {
                    ivVoterImage.setImageResource(R.drawable.e_user)
                }
            } else {
                ivVoterImage.setImageResource(R.drawable.e_user)
            }

            llPendingVotersList.addView(cardView)
        }

        if (items.size > maxDisplay) {
            llPendingVotersList.addView(TextView(this).apply {
                text = "+ ${items.size - maxDisplay} more pending voter(s) will also be included in this sync."
                setTextColor(Color.parseColor("#475569"))
                textSize = 12f
                setPadding(toPx(4), toPx(4), toPx(4), toPx(8))
            })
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
