package com.pngelectoral.datasync

import ApiConstants
import android.content.Context
import android.os.Environment
import com.itextpdf.kernel.geom.PageSize
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfWriter
import com.itextpdf.layout.Document
import com.itextpdf.layout.borders.Border
import com.itextpdf.layout.element.Cell
import com.itextpdf.layout.element.Paragraph
import com.itextpdf.layout.element.Table
import com.itextpdf.layout.property.TextAlignment
import com.itextpdf.layout.property.UnitValue
import com.pngelectoral.ui.model.DPOUserData
import com.pngelectoral.utility.sharedPreference.SecuredSharedPreferenceWrapper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Maintains today's cumulative sync ledger (start-of-day to end-of-day across all
 * foreground, background, and auto-sync batches) and generates one consolidated PDF report.
 */
object DailySyncReportHelper {

    private const val PREF_NAME = "pngec_daily_sync_ledger"
    private const val KEY_DATE = "ledger_date"
    private const val KEY_ENTRIES_JSON = "ledger_entries_json"
    private const val REPORT_SUBDIR = "PNG_Sync_Summary_Report"

    data class DailyEntry(
        val time: String,
        val electorId: Long,
        val voterName: String,
        val actionStatus: String,
        val wardName: String,
        val locationName: String,
        val dataSynced: Boolean,
        val photoSummary: String,
        val errorMessage: String
    )

    private fun todayDateKey(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun todayFileStamp(): String =
        SimpleDateFormat("yyyy_MM_dd", Locale.US).format(Date())

    private fun currentTimeLabel(): String =
        SimpleDateFormat("hh:mm a", Locale.US).format(Date())

    @Synchronized
    fun recordVoterSync(
        context: Context,
        electorId: Long,
        voterName: String,
        actionStatus: String,
        wardName: String,
        locationName: String,
        dataSynced: Boolean,
        photoSummary: String,
        errorMessage: String = ""
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val today = todayDateKey()
        val storedDate = prefs.getString(KEY_DATE, "") ?: ""
        val existingArr = if (storedDate == today) {
            try { JSONArray(prefs.getString(KEY_ENTRIES_JSON, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        } else {
            JSONArray()
        }

        val normalizedName = voterName.trim().ifEmpty { "Elector #$electorId" }
        val normalizedStatus = actionStatus.trim().ifEmpty { "UPDATED" }
        val normalizedKey = if (electorId > 0) "$electorId|$normalizedStatus" else "$normalizedName|$normalizedStatus"

        val entry = JSONObject().apply {
            put("key", normalizedKey)
            put("time", currentTimeLabel())
            put("electorId", electorId)
            put("voterName", normalizedName)
            put("actionStatus", normalizedStatus)
            put("wardName", wardName.trim())
            put("locationName", locationName.trim())
            put("dataSynced", dataSynced)
            put("photoSummary", photoSummary)
            put("errorMessage", errorMessage.trim())
        }

        // Update existing row for same voter/action today so image updates enrich the same row cleanly
        var replaced = false
        val updatedArr = JSONArray()
        for (i in 0 until existingArr.length()) {
            val obj = existingArr.optJSONObject(i) ?: continue
            if (!replaced && obj.optString("key") == normalizedKey) {
                val mergedDataOk = dataSynced || obj.optBoolean("dataSynced", false)
                val mergedPhoto = if (photoSummary != "None" && photoSummary.isNotEmpty()) {
                    photoSummary
                } else {
                    obj.optString("photoSummary", "None")
                }
                entry.put("dataSynced", mergedDataOk)
                entry.put("photoSummary", mergedPhoto)
                updatedArr.put(entry)
                replaced = true
            } else {
                updatedArr.put(obj)
            }
        }
        if (!replaced) {
            updatedArr.put(entry)
        }

        prefs.edit()
            .putString(KEY_DATE, today)
            .putString(KEY_ENTRIES_JSON, updatedArr.toString())
            .apply()
    }

    @Synchronized
    fun getTodayEntries(context: Context): List<DailyEntry> {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val today = todayDateKey()
        if ((prefs.getString(KEY_DATE, "") ?: "") != today) {
            return emptyList()
        }
        val arr = try {
            JSONArray(prefs.getString(KEY_ENTRIES_JSON, "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }
        val list = mutableListOf<DailyEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                DailyEntry(
                    time = o.optString("time"),
                    electorId = o.optLong("electorId", 0L),
                    voterName = o.optString("voterName"),
                    actionStatus = o.optString("actionStatus"),
                    wardName = o.optString("wardName"),
                    locationName = o.optString("locationName"),
                    dataSynced = o.optBoolean("dataSynced", false),
                    photoSummary = o.optString("photoSummary", "None"),
                    errorMessage = o.optString("errorMessage")
                )
            )
        }
        return list
    }

    @Synchronized
    fun generateConsolidatedDailyPdf(context: Context): String {
        val entries = getTodayEntries(context)
        if (entries.isEmpty()) return ""

        val stamp = todayFileStamp()
        val uniqueSuffix = SimpleDateFormat("HHmmss", Locale.US).format(Date())
        val fileName = "Daily_Sync_Summary_${stamp}.pdf"
        val uniqueFileName = "Daily_Sync_Summary_${stamp}_${uniqueSuffix}.pdf"
        val candidateFiles = listOf(
            File(
                File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                    REPORT_SUBDIR
                ),
                fileName
            ),
            File(
                File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), REPORT_SUBDIR),
                fileName
            ),
            File(
                File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), REPORT_SUBDIR),
                uniqueFileName
            ),
            File(File(context.cacheDir, REPORT_SUBDIR), uniqueFileName)
        )

        var outputFile: File? = null
        var pdfDocument: PdfDocument? = null
        for (candidate in candidateFiles) {
            try {
                candidate.parentFile?.let { if (!it.exists()) it.mkdirs() }
                if (candidate.exists() && !candidate.delete()) {
                    continue
                }
                val writer = PdfWriter(candidate)
                pdfDocument = PdfDocument(writer)
                outputFile = candidate
                break
            } catch (_: Exception) {
                // Try next storage location (e.g. Android 11+ scoped storage fallback)
            }
        }

        if (outputFile == null || pdfDocument == null) {
            return ""
        }

        val pref = SecuredSharedPreferenceWrapper(context.applicationContext, "png_electoral")
        val dpoName = pref.getString(ApiConstants.DPO_NAME, "")
        val districtName = pref.getString(ApiConstants.DPO_GEO_DISTRICT, "")
        val userData = pref.getObject(ApiConstants.DPO_LOGGED_IN_USER_DATA, DPOUserData::class.java)
        val displayDpo = if (dpoName.isNotEmpty()) dpoName else (userData?.fullName ?: "Field Operator")

        pdfDocument.defaultPageSize = PageSize.A4
        val document = Document(pdfDocument)

        document.add(
            Paragraph("PNGEC Daily Cumulative Sync Report")
                .setFontSize(13f)
                .setBold()
                .setTextAlignment(TextAlignment.LEFT)
        )

        val dateDisplay = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US).format(Date())
        val metaTable = Table(UnitValue.createPercentArray(floatArrayOf(22f, 78f))).useAllAvailableWidth()
        metaTable.addCell(noBorderCell("Report Date:", true))
        metaTable.addCell(noBorderCell(dateDisplay, false))
        metaTable.addCell(noBorderCell("District:", true))
        metaTable.addCell(noBorderCell(districtName.ifEmpty { "-" }, false))
        metaTable.addCell(noBorderCell("Operator:", true))
        metaTable.addCell(noBorderCell(displayDpo, false))
        document.add(metaTable)

        val total = entries.size
        val dataSuccess = entries.count { it.dataSynced }
        val failedCount = entries.count { !it.dataSynced || it.photoSummary.contains("Failed", ignoreCase = true) }
        val photoUploaded = entries.count { it.photoSummary.contains("Uploaded", ignoreCase = true) }
        val updatedCount = entries.count { it.actionStatus.equals("UPDATED", ignoreCase = true) }
        val newCount = entries.count { it.actionStatus.equals("NEW", ignoreCase = true) }
        val transferCount = entries.count { it.actionStatus.contains("TRANSFERRED", ignoreCase = true) }

        document.add(
            Paragraph("Summary: $total total voter(s) processed today | Data OK: $dataSuccess | Photos Uploaded: $photoUploaded | New: $newCount | Updated: $updatedCount | Transferred In: $transferCount | Needs Retry: $failedCount")
                .setFontSize(8.5f)
                .setBold()
                .setMarginTop(8f)
                .setMarginBottom(6f)
        )

        val table = Table(
            UnitValue.createPercentArray(floatArrayOf(5f, 11f, 12f, 20f, 12f, 18f, 9f, 13f))
        ).useAllAvailableWidth()

        val headers = listOf("#", "Time", "Elector ID", "Voter Name", "Type", "Ward / Location", "Data", "Photos")
        for (h in headers) {
            table.addHeaderCell(
                Cell().add(Paragraph(h).setFontSize(7.5f).setBold())
                    .setPadding(3f)
                    .setTextAlignment(TextAlignment.CENTER)
            )
        }

        entries.forEachIndexed { idx, item ->
            val area = listOf(item.wardName, item.locationName).filter { it.isNotEmpty() }.joinToString(" / ")
            val dataText = if (item.dataSynced) "OK" else "Failed"
            val photoText = if (item.errorMessage.isNotEmpty() && !item.dataSynced) {
                "${item.photoSummary} (${item.errorMessage})"
            } else {
                item.photoSummary
            }
            val rowVals = listOf(
                (idx + 1).toString(),
                item.time,
                if (item.electorId > 0) item.electorId.toString() else "-",
                item.voterName,
                item.actionStatus,
                area.ifEmpty { "-" },
                dataText,
                photoText
            )
            for (v in rowVals) {
                table.addCell(
                    Cell().add(Paragraph(v).setFontSize(7f))
                        .setPadding(2.5f)
                )
            }
        }

        document.add(table)
        document.close()

        BackgroundJobTracker.updateLastReportPath(context, outputFile.absolutePath)
        return outputFile.absolutePath
    }

    private fun noBorderCell(text: String, bold: Boolean): Cell {
        val p = Paragraph(text).setFontSize(8.5f)
        if (bold) p.setBold()
        return Cell().add(p).setBorder(Border.NO_BORDER).setPadding(2f)
    }
}
