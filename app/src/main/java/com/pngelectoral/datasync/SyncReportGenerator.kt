package com.pngelectoral.datasync

import ApiConstants
import android.content.Context
import android.os.Environment
import android.provider.Settings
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
import com.itextpdf.layout.property.VerticalAlignment
import com.pngelectoral.R
import com.pngelectoral.data.db.DatabaseClient
import com.pngelectoral.ui.model.DPOUserData
import com.pngelectoral.ui.model.VotersList
import com.pngelectoral.utility.CommonMethods
import com.pngelectoral.utility.sharedPreference.SecuredSharedPreferenceWrapper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Feedback 6: Headless PDF Report Generator for background SyncV2Worker.
 * 1. Pre-sync: Field Tally Summary Sheet Report (complete list of updated voters before sync).
 * 2. Post-sync: Sync Voters Data Report (synced & rejected/failed voters list saved to mobile).
 */
object SyncReportGenerator {

    private const val FIELD_TALLY_DIR = "PNG_Field_Tally_Summary_Sheet_Report"
    private const val SYNC_SUMMARY_DIR = "PNG_Sync_Summary_Report"

    data class ReportOutput(
        val fileName: String,
        val fullPath: String,
        val recordCount: Int
    )

    data class WardContext(
        val role: String,
        val isMka: Boolean,
        val provinceId: Int,
        val provinceName: String,
        val districtId: Int,
        val districtName: String,
        val llgId: Int,
        val llgName: String,
        val wardId: Int,
        val wardName: String,
        val wardNumber: Int,
        val wardDisplay: String,
        val locationId: Int,
        val locationName: String
    )

    fun resolveWardContext(
        context: Context,
        filterType: String = ApiConstants.PNGEC_GEO_STRUCTURE
    ): WardContext {
        val pref = SecuredSharedPreferenceWrapper(context.applicationContext, "png_electoral")
        val userData = pref.getObject(ApiConstants.DPO_LOGGED_IN_USER_DATA, DPOUserData::class.java)
        val role = pref.getString(ApiConstants.ROLE, "")
        val isMka = filterType == ApiConstants.MKA_GEO_STRUCTURE || role == ApiConstants.ROLE_MKA

        val provinceId = pref.getInt(
            ApiConstants.DPO_GEO_PROVINCE_ID,
            userData?.province?.toIntOrNull() ?: 0
        )
        val provinceName = pref.getString(ApiConstants.DPO_GEO_PROVINCE, userData?.provinceName ?: "")

        val districtId: Int
        val districtName: String
        val llgId: Int
        val llgName: String
        val wardId: Int
        val wardName: String
        val locationId: Int
        val locationName: String

        if (isMka) {
            districtId = userData?.mkaDistrict?.toIntOrNull() ?: (userData?.district?.toIntOrNull() ?: 0)
            districtName = userData?.mkaDistrictName?.ifEmpty { userData.districtName } ?: ""
            llgId = pref.getInt(
                ApiConstants.DPO_WORKING_ROLL_MKA_LLG_ID,
                userData?.mkallg?.toIntOrNull() ?: 0
            )
            llgName = pref.getString(
                ApiConstants.DPO_WORKING_ROLL_MKA_LLG,
                userData?.mkallgName ?: ""
            )
            wardId = pref.getInt(
                ApiConstants.DPO_WORKING_ROLL_MKA_WARD_ID,
                userData?.mkaWard?.toIntOrNull() ?: 0
            )
            wardName = pref.getString(
                ApiConstants.DPO_WORKING_ROLL_MKA_WARD,
                userData?.mkaWardName ?: ""
            )
            locationId = pref.getInt(ApiConstants.DPO_WORKING_ROLL_MKA_LOCATION_ID, 0)
            locationName = pref.getString(ApiConstants.DPO_WORKING_ROLL_MKA_LOCATION, "")
        } else {
            districtId = pref.getInt(
                ApiConstants.DPO_GEO_DISTRICT_ID,
                userData?.district?.toIntOrNull() ?: 0
            )
            districtName = pref.getString(
                ApiConstants.DPO_GEO_DISTRICT,
                userData?.districtName ?: ""
            )
            llgId = pref.getInt(
                ApiConstants.DPO_WORKING_ROLL_LLG_ID,
                userData?.llg?.toIntOrNull() ?: 0
            )
            llgName = pref.getString(
                ApiConstants.DPO_WORKING_ROLL_LLG,
                userData?.llgName ?: ""
            )
            wardId = pref.getInt(
                ApiConstants.DPO_WORKING_ROLL_WARD_ID,
                userData?.ward?.toIntOrNull() ?: 0
            )
            wardName = pref.getString(
                ApiConstants.DPO_WORKING_ROLL_WARD,
                userData?.wardName ?: ""
            )
            locationId = pref.getInt(ApiConstants.DPO_WORKING_ROLL_LOCATION_ID, 0)
            locationName = pref.getString(ApiConstants.DPO_WORKING_ROLL_LOCATION, "")
        }

        val wardNumber = try {
            if (wardId > 0) {
                DatabaseClient.getInstance(context.applicationContext)
                    .appDatabase.wardListDao().getDPOWard(wardId)?.wardNumber ?: 0
            } else 0
        } catch (_: Exception) {
            0
        }

        val cleanWardName = wardName.ifEmpty { "All Wards" }
        val wardDisplay = if (wardNumber > 0) "$cleanWardName ($wardNumber)" else cleanWardName

        return WardContext(
            role = role,
            isMka = isMka,
            provinceId = provinceId,
            provinceName = provinceName,
            districtId = districtId,
            districtName = districtName,
            llgId = llgId,
            llgName = llgName,
            wardId = wardId,
            wardName = cleanWardName,
            wardNumber = wardNumber,
            wardDisplay = wardDisplay,
            locationId = locationId,
            locationName = locationName
        )
    }

    /**
     * Returns the exact Ward-scoped pending data voters (matching Working Roll & Field Tally Summary).
     */
    fun getWardPendingDataVoters(
        context: Context,
        filterType: String = ApiConstants.PNGEC_GEO_STRUCTURE
    ): List<VotersList> {
        val appCtx = context.applicationContext
        val db = DatabaseClient.getInstance(appCtx).appDatabase.votersListDao()
        val wc = resolveWardContext(appCtx, filterType)
        val statusList = listOf(appCtx.getString(R.string.old))

        return try {
            if (wc.wardId > 0) {
                if (wc.locationId == 0) {
                    if (!wc.isMka) {
                        db.getFieldTallySummaryReportVotersList(
                            wc.provinceId, wc.districtId, wc.llgId, wc.wardId, statusList
                        ) ?: emptyList()
                    } else {
                        db.getFieldTallySummaryReportVotersListForMKA(
                            wc.districtId, wc.llgId, wc.wardId, statusList
                        ) ?: emptyList()
                    }
                } else {
                    if (!wc.isMka) {
                        db.getFieldTallySummaryReportVotersList(
                            wc.provinceId, wc.districtId, wc.llgId, wc.wardId, wc.locationId, statusList
                        ) ?: emptyList()
                    } else {
                        db.getFieldTallySummaryReportVotersListForMKA(
                            wc.districtId, wc.llgId, wc.wardId, wc.locationId, statusList
                        ) ?: emptyList()
                    }
                }
            } else {
                db.updatedDataOnlyVotersList ?: emptyList()
            }
        } catch (_: Exception) {
            db.updatedDataOnlyVotersList ?: emptyList()
        }
    }

    /**
     * Returns Ward-scoped voters that have pending profile or Form 11 images to upload.
     */
    fun getWardPendingImageVoters(
        context: Context,
        filterType: String = ApiConstants.PNGEC_GEO_STRUCTURE
    ): List<VotersList> {
        val appCtx = context.applicationContext
        val db = DatabaseClient.getInstance(appCtx).appDatabase.votersListDao()
        val wc = resolveWardContext(appCtx, filterType)
        val allPendingImages = db.updatedImageOnlyVotersList ?: emptyList()
        if (wc.wardId <= 0) return allPendingImages

        return allPendingImages.filter { v ->
            val matchesDistrict = wc.districtId <= 0 || if (wc.isMka) {
                v.mkaDistrictId == wc.districtId || v.districtId == wc.districtId
            } else {
                v.districtId == wc.districtId
            }
            val matchesLlg = wc.llgId <= 0 || if (wc.isMka) {
                v.mkaLlgId == wc.llgId || v.llgId == wc.llgId
            } else {
                v.llgId == wc.llgId
            }
            val matchesWard = if (wc.isMka) {
                v.mkaWardId == wc.wardId || v.wardId == wc.wardId
            } else {
                v.wardId == wc.wardId
            }
            val matchesLoc = wc.locationId <= 0 || if (wc.isMka) {
                v.mkaLocationId == wc.locationId || v.locationId == wc.locationId
            } else {
                v.locationId == wc.locationId
            }
            matchesDistrict && matchesLlg && matchesWard && matchesLoc
        }
    }

    /**
     * Checks that every voter in the selected Ward has both a valid Gender and Date of Birth before sync.
     */
    fun getWardVotersMissingGenderOrDob(
        context: Context,
        filterType: String = ApiConstants.PNGEC_GEO_STRUCTURE
    ): List<VotersList> {
        val appCtx = context.applicationContext
        val db = DatabaseClient.getInstance(appCtx).appDatabase.votersListDao()
        val wc = resolveWardContext(appCtx, filterType)
        if (wc.wardId <= 0) return emptyList()

        return try {
            if (wc.isMka) {
                db.getMkaWardVotersMissingGenderOrDob(wc.districtId, wc.llgId, wc.wardId) ?: emptyList()
            } else if (wc.locationId > 0) {
                db.getLocationVotersMissingGenderOrDob(
                    wc.provinceId, wc.districtId, wc.llgId, wc.wardId, wc.locationId
                ) ?: emptyList()
            } else {
                db.getWardVotersMissingGenderOrDob(
                    wc.provinceId, wc.districtId, wc.llgId, wc.wardId
                ) ?: emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun generateFieldTallySummaryPdf(
        context: Context,
        filterType: String = ApiConstants.PNGEC_GEO_STRUCTURE
    ): ReportOutput {
        val appCtx = context.applicationContext
        val db = DatabaseClient.getInstance(appCtx).appDatabase.votersListDao()
        val wc = resolveWardContext(appCtx, filterType)
        val updatedList: List<VotersList> = getWardPendingDataVoters(appCtx, filterType)

        val photoList: List<VotersList> = try {
            if (wc.wardId > 0) {
                if (wc.locationId == 0) {
                    if (!wc.isMka) {
                        db.getFieldTallySummaryReportVotersListPhoto(
                            wc.provinceId, wc.districtId, wc.llgId, wc.wardId
                        ) ?: emptyList()
                    } else {
                        db.getFieldTallySummaryReportVotersListForMKAPhoto(
                            wc.districtId, wc.llgId, wc.wardId
                        ) ?: emptyList()
                    }
                } else {
                    if (!wc.isMka) {
                        db.getFieldTallySummaryReportVotersListPhoto(
                            wc.provinceId, wc.districtId, wc.llgId, wc.wardId, wc.locationId
                        ) ?: emptyList()
                    } else {
                        db.getFieldTallySummaryReportVotersListForMKAPhoto(
                            wc.districtId, wc.llgId, wc.wardId, wc.locationId
                        ) ?: emptyList()
                    }
                }
            } else {
                updatedList
            }
        } catch (_: Exception) {
            updatedList
        }

        var updatedCount = 0
        var newCount = 0
        var provisionalCount = 0
        var deceasedCount = 0
        var ghostCount = 0
        var duplicateCount = 0
        var transferredOutCount = 0
        var transferInCount = 0
        var transferInWithInProvinceCount = 0
        var transferInDifferentProvinceCount = 0
        var underAgeCount = 0

        for (v in updatedList) {
            when (v.status) {
                appCtx.getString(R.string.updated) -> updatedCount++
                appCtx.getString(R.string.new_status) -> {
                    if (CommonMethods.isProvisionalVoter(v, wc.role)) provisionalCount++ else newCount++
                }
                appCtx.getString(R.string.deceased) -> deceasedCount++
                appCtx.getString(R.string.ghost_report) -> ghostCount++
                appCtx.getString(R.string.duplicate) -> duplicateCount++
                appCtx.getString(R.string.transferred_out) -> transferredOutCount++
                appCtx.getString(R.string.transferred_in) -> {
                    if (CommonMethods.isProvisionalVoter(v, wc.role)) {
                        provisionalCount++
                    } else {
                        if (v.provinceId == v.transferOutProvinceId) {
                            transferInWithInProvinceCount++
                        } else {
                            transferInDifferentProvinceCount++
                        }
                        transferInCount++
                    }
                }
                appCtx.getString(R.string.under_age) -> underAgeCount++
            }
        }

        val editTotalCount = updatedCount + ghostCount + duplicateCount + transferredOutCount + deceasedCount + underAgeCount
        val newEnrolmentTotalCount = newCount + transferInCount + provisionalCount
        val grandTotalCount = editTotalCount + newEnrolmentTotalCount

        var withPreviousPhotoCount = 0
        var newPhoto = 0
        var totalWithNoPhotoCount = 0
        var totalPhotoCount = 0
        for (v in photoList) {
            if (!v.electorProfileImageUrl.isNullOrEmpty() && v.status == appCtx.getString(R.string.old)) {
                withPreviousPhotoCount++
            }
            if ((!v.electorProfileImageUrl.isNullOrEmpty() || !v.electorProfileImage.isNullOrEmpty()) &&
                (v.status == appCtx.getString(R.string.updated) || v.status == appCtx.getString(R.string.new_status))
            ) {
                newPhoto++
            }
            if ((v.electorProfileImageUrl.isNullOrEmpty() || v.electorProfileImage.isNullOrEmpty()) &&
                (v.status == appCtx.getString(R.string.updated) || v.status == appCtx.getString(R.string.new_status) || v.status == appCtx.getString(R.string.old))
            ) {
                totalWithNoPhotoCount++
            }
            totalPhotoCount++
        }
        val totalWithPhotoCount = withPreviousPhotoCount + newPhoto

        val regex = Regex("[^A-Za-z0-9]")
        val safeWard = regex.replace(wc.wardName, "").ifEmpty { "Ward" }
        val safeLocation = regex.replace(wc.locationName, "")
        val stamp = System.currentTimeMillis().toString()
        val prefix = if (wc.isMka) "MKA_" else "PNG_"
        val fileName = if (safeLocation.isEmpty()) {
            "${prefix}${safeWard}_${stamp}_Field Tally Summary Sheet Report.pdf"
        } else {
            "${prefix}${safeWard}_${safeLocation}_${stamp}_Field Tally Summary Sheet Report.pdf"
        }

        val outputFile = createReportFile(appCtx, FIELD_TALLY_DIR, fileName)
        val deviceId = Settings.Secure.getString(appCtx.contentResolver, Settings.Secure.ANDROID_ID) ?: "MOBILE_DEVICE"
        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

        val pdfDocument = PdfDocument(PdfWriter(outputFile))
        pdfDocument.defaultPageSize = PageSize.A4
        val document = Document(pdfDocument)

        document.add(
            Paragraph(appCtx.getString(R.string.quality_check_tally_sheet))
                .setMarginTop(10f)
                .setFontSize(10f)
                .setBold()
                .setTextAlignment(TextAlignment.LEFT)
        )

        if (!wc.isMka) addMetaRow(document, "Province:", wc.provinceName)
        addMetaRow(document, "District:", wc.districtName)
        addMetaRow(document, "LLG:", wc.llgName)
        addMetaRow(document, "Ward:", wc.wardDisplay)
        if (wc.locationName.isNotEmpty()) addMetaRow(document, "Location:", wc.locationName)
        addMetaRow(document, "Device:", deviceId)
        addMetaRow(document, "Date:", nowStr)

        // EDIT Table
        val editTable = Table(UnitValue.createPercentArray(floatArrayOf(70f, 30f))).useAllAvailableWidth().setMarginTop(10f)
        editTable.addCell(countHeaderCell("EDIT", TextAlignment.LEFT))
        editTable.addCell(countHeaderCell("COUNT", TextAlignment.CENTER))
        editTable.addCell(countCell("UPDATED", TextAlignment.LEFT))
        editTable.addCell(countCell(updatedCount.toString(), TextAlignment.CENTER))
        editTable.addCell(countCell("GHOST", TextAlignment.LEFT))
        editTable.addCell(countCell(ghostCount.toString(), TextAlignment.CENTER))
        editTable.addCell(countCell("DUPLICATES", TextAlignment.LEFT))
        editTable.addCell(countCell(duplicateCount.toString(), TextAlignment.CENTER))
        editTable.addCell(countCell("TRANSFER OUT", TextAlignment.LEFT))
        editTable.addCell(countCell(transferredOutCount.toString(), TextAlignment.CENTER))
        editTable.addCell(countCell("DECEASED", TextAlignment.LEFT))
        editTable.addCell(countCell(deceasedCount.toString(), TextAlignment.CENTER))
        editTable.addCell(countCell("UNDER-AGED", TextAlignment.LEFT))
        editTable.addCell(countCell(underAgeCount.toString(), TextAlignment.CENTER))
        editTable.addCell(countHeaderCell("TOTAL", TextAlignment.LEFT))
        editTable.addCell(countHeaderCell(editTotalCount.toString(), TextAlignment.CENTER))
        document.add(editTable)

        // NEW ENROLMENTS Table
        val newTable = Table(UnitValue.createPercentArray(floatArrayOf(70f, 30f))).useAllAvailableWidth().setMarginTop(10f)
        newTable.addCell(countHeaderCell("NEW ENROLMENTS", TextAlignment.LEFT))
        newTable.addCell(countHeaderCell("COUNT", TextAlignment.CENTER))
        newTable.addCell(countCell("NEW", TextAlignment.LEFT))
        newTable.addCell(countCell(newCount.toString(), TextAlignment.CENTER))
        newTable.addCell(countCell("TRANSFER IN", TextAlignment.LEFT))
        newTable.addCell(countCell("", TextAlignment.CENTER))
        newTable.addCell(countSubCell("With In Province", TextAlignment.LEFT))
        newTable.addCell(countCell(transferInWithInProvinceCount.toString(), TextAlignment.CENTER))
        newTable.addCell(countSubCell("From Different Province", TextAlignment.LEFT))
        newTable.addCell(countCell(transferInDifferentProvinceCount.toString(), TextAlignment.CENTER))
        newTable.addCell(countCell("PROVISIONAL", TextAlignment.LEFT))
        newTable.addCell(countCell(provisionalCount.toString(), TextAlignment.CENTER))
        newTable.addCell(countHeaderCell("TOTAL", TextAlignment.LEFT))
        newTable.addCell(countHeaderCell(newEnrolmentTotalCount.toString(), TextAlignment.CENTER))
        document.add(newTable)

        // GRAND TOTAL
        val grandTable = Table(UnitValue.createPercentArray(floatArrayOf(70f, 30f))).useAllAvailableWidth().setMarginTop(10f)
        grandTable.addCell(countHeaderCell("GRAND TOTAL", TextAlignment.LEFT))
        grandTable.addCell(countHeaderCell(grandTotalCount.toString(), TextAlignment.CENTER))
        document.add(grandTable)

        // PHOTO Table
        val photoTable = Table(UnitValue.createPercentArray(floatArrayOf(70f, 30f))).useAllAvailableWidth().setMarginTop(10f)
        photoTable.addCell(countHeaderCell("PHOTO", TextAlignment.LEFT))
        photoTable.addCell(countHeaderCell("COUNT", TextAlignment.CENTER))
        photoTable.addCell(countCell("WITH PREVIOUS PHOTO", TextAlignment.LEFT))
        photoTable.addCell(countCell(withPreviousPhotoCount.toString(), TextAlignment.CENTER))
        photoTable.addCell(countCell("NEW PHOTO", TextAlignment.LEFT))
        photoTable.addCell(countCell(newPhoto.toString(), TextAlignment.CENTER))
        photoTable.addCell(countCell("TOTAL WITH PHOTO", TextAlignment.LEFT))
        photoTable.addCell(countCell(totalWithPhotoCount.toString(), TextAlignment.CENTER))
        photoTable.addCell(countCell("TOTAL WITH NO PHOTO", TextAlignment.LEFT))
        photoTable.addCell(countCell(totalWithNoPhotoCount.toString(), TextAlignment.CENTER))
        photoTable.addCell(countHeaderCell("TOTAL RECORDS", TextAlignment.LEFT))
        photoTable.addCell(countHeaderCell(totalPhotoCount.toString(), TextAlignment.CENTER))
        document.add(photoTable)

        // Also include the itemized pre-sync voter list for direct comparison with post-sync report
        if (updatedList.isNotEmpty()) {
            document.add(
                Paragraph("Pre-Sync Pending / Updated Voters List (${updatedList.size})")
                    .setMarginTop(12f)
                    .setFontSize(9.5f)
                    .setBold()
            )
            val listTable = Table(
                UnitValue.createPercentArray(floatArrayOf(7f, 16f, 20f, 20f, 17f, 20f))
            ).useAllAvailableWidth().setMarginTop(4f)
            listOf("No", "Elector ID", "LName", "FName", "Status", "Location").forEach { h ->
                listTable.addHeaderCell(countHeaderCell(h, TextAlignment.CENTER))
            }
            updatedList.forEachIndexed { idx, voter ->
                listTable.addCell(countCell((idx + 1).toString(), TextAlignment.CENTER))
                listTable.addCell(countCell(if (voter.electorId > 0) voter.electorId.toString() else "-", TextAlignment.CENTER))
                listTable.addCell(countCell(CommonMethods.getVoterDetails(voter.lName), TextAlignment.LEFT))
                listTable.addCell(countCell(CommonMethods.getVoterDetails(voter.fName), TextAlignment.LEFT))
                listTable.addCell(countCell(CommonMethods.getVoterDetails(voter.status), TextAlignment.CENTER))
                listTable.addCell(countCell(CommonMethods.getVoterDetails(voter.locationName), TextAlignment.LEFT))
            }
            document.add(listTable)
        }

        document.close()
        return ReportOutput(fileName, outputFile.absolutePath, grandTotalCount)
    }

    fun generateSyncVotersDataPdf(
        context: Context,
        syncedVoters: List<VotersList>,
        failedVoters: List<VotersList>,
        filterType: String = ApiConstants.PNGEC_GEO_STRUCTURE
    ): ReportOutput {
        val appCtx = context.applicationContext
        val wc = resolveWardContext(appCtx, filterType)

        val regex = Regex("[^A-Za-z0-9]")
        val safeWard = regex.replace(wc.wardName, "").ifEmpty { "Ward" }
        val safeLocation = regex.replace(wc.locationName, "")
        val stamp = System.currentTimeMillis().toString()
        val fileName = if (safeLocation.isEmpty()) {
            "${safeWard}_${stamp}_Sync_Voters_Data_Report.pdf"
        } else {
            "${safeWard}_${safeLocation}_${stamp}_Sync_Voters_Data_Report.pdf"
        }

        val outputFile = createReportFile(appCtx, SYNC_SUMMARY_DIR, fileName)
        val deviceId = Settings.Secure.getString(appCtx.contentResolver, Settings.Secure.ANDROID_ID) ?: "MOBILE_DEVICE"
        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

        val pdfDocument = PdfDocument(PdfWriter(outputFile))
        pdfDocument.defaultPageSize = PageSize.A4
        val document = Document(pdfDocument)

        document.add(
            Paragraph("Sync Voters Data Report")
                .setMarginTop(10f)
                .setFontSize(10.5f)
                .setBold()
                .setTextAlignment(TextAlignment.LEFT)
        )

        if (!wc.isMka) addMetaRow(document, "Province:", wc.provinceName)
        addMetaRow(document, if (wc.isMka) "MKA District:" else "District:", wc.districtName)
        addMetaRow(document, if (wc.isMka) "MKA LLG:" else "LLG:", wc.llgName)
        addMetaRow(document, if (wc.isMka) "MKA Ward:" else "Ward:", wc.wardDisplay)
        if (wc.locationName.isNotEmpty()) addMetaRow(document, if (wc.isMka) "MKA Location:" else "Location:", wc.locationName)
        addMetaRow(document, "Device:", deviceId)
        addMetaRow(document, "Date:", nowStr)

        if (syncedVoters.isNotEmpty()) {
            document.add(
                Paragraph("Synced Voters List")
                    .setMarginTop(10f)
                    .setFontSize(10f)
                    .setBold()
            )
            val statusGroups = syncedVoters.groupBy { it.status.orEmpty().ifEmpty { "UPDATED" } }
            for ((statusLabel, groupList) in statusGroups) {
                document.add(
                    Paragraph(statusLabel)
                        .setMarginTop(5f)
                        .setFontSize(9.5f)
                        .setBold()
                )
                writeSyncedTable(document, groupList)
            }
        }

        if (failedVoters.isNotEmpty()) {
            document.add(
                Paragraph("Failed / Pending Retry Voters List")
                    .setMarginTop(10f)
                    .setFontSize(10f)
                    .setBold()
            )
            writeFailedTable(document, failedVoters)
        }

        val grandTotal = syncedVoters.size + failedVoters.size
        val grandTable = Table(UnitValue.createPercentArray(floatArrayOf(70f, 30f)))
            .useAllAvailableWidth()
            .setMarginTop(10f)
        grandTable.addCell(countHeaderCell("GRAND TOTAL", TextAlignment.LEFT))
        grandTable.addCell(countHeaderCell(grandTotal.toString(), TextAlignment.CENTER))
        document.add(grandTable)

        document.close()
        BackgroundJobTracker.updateLastReportPath(appCtx, outputFile.absolutePath)
        return ReportOutput(fileName, outputFile.absolutePath, grandTotal)
    }

    private fun writeSyncedTable(document: Document, voters: List<VotersList>) {
        val table = Table(
            UnitValue.createPercentArray(floatArrayOf(5f, 12f, 12f, 12f, 29f, 15f, 15f))
        ).useAllAvailableWidth().setMarginTop(4f)
        listOf("No", "LName", "FName", "Status", "Transmission", "Form11", "Photo").forEach { h ->
            table.addCell(countHeaderCell(h, TextAlignment.CENTER))
        }
        voters.forEachIndexed { idx, voter ->
            table.addCell(countCell((idx + 1).toString(), TextAlignment.CENTER))
            table.addCell(countCell(CommonMethods.getVoterDetails(voter.lName), TextAlignment.CENTER))
            table.addCell(countCell(CommonMethods.getVoterDetails(voter.fName), TextAlignment.CENTER))
            table.addCell(countCell(CommonMethods.getVoterDetails(voter.status), TextAlignment.CENTER))
            val transmission = if (voter.electorId > 0) "SUCCESS" else CommonMethods.getVoterDetails(voter.errorMessage).ifEmpty { "SUCCESS" }
            table.addCell(countCell(transmission, TextAlignment.CENTER))
            table.addCell(countCell(CommonMethods.getForm11Number(CommonMethods.getVoterDetails(voter.enrolmentFormNumber)), TextAlignment.CENTER))
            val hasPhoto = if (CommonMethods.getVoterDetails(voter.electorProfileImage).isBlank()) "NO" else "YES"
            table.addCell(countCell(hasPhoto, TextAlignment.CENTER))
        }
        document.add(table)

        val totalTable = Table(UnitValue.createPercentArray(floatArrayOf(70f, 30f))).useAllAvailableWidth()
        totalTable.addCell(countHeaderCell("TOTAL", TextAlignment.LEFT))
        totalTable.addCell(countHeaderCell(voters.size.toString(), TextAlignment.CENTER))
        document.add(totalTable)
    }

    private fun writeFailedTable(document: Document, voters: List<VotersList>) {
        val table = Table(
            UnitValue.createPercentArray(floatArrayOf(6f, 14f, 14f, 10f, 18f, 24f, 14f))
        ).useAllAvailableWidth().setMarginTop(4f)
        listOf("No", "LName", "FName", "Gender", "Location", "Reason", "Status").forEach { h ->
            table.addCell(countHeaderCell(h, TextAlignment.CENTER))
        }
        voters.forEachIndexed { idx, voter ->
            table.addCell(countCell((idx + 1).toString(), TextAlignment.CENTER))
            table.addCell(countCell(CommonMethods.getVoterDetails(voter.lName), TextAlignment.CENTER))
            table.addCell(countCell(CommonMethods.getVoterDetails(voter.fName), TextAlignment.CENTER))
            table.addCell(countCell(CommonMethods.getVoterDetails(voter.gender), TextAlignment.CENTER))
            table.addCell(countCell(CommonMethods.getVoterDetails(voter.locationName), TextAlignment.CENTER))
            table.addCell(countCell(CommonMethods.getVoterDetails(voter.errorMessage).ifEmpty { "Pending Retry" }, TextAlignment.CENTER))
            table.addCell(countCell(CommonMethods.getVoterDetails(voter.status), TextAlignment.CENTER))
        }
        document.add(table)
    }

    private fun createReportFile(context: Context, subDir: String, fileName: String): File {
        return try {
            val publicDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                subDir
            )
            if (!publicDir.exists()) publicDir.mkdirs()
            val target = File(publicDir, fileName)
            target.createNewFile()
            target
        } catch (_: Exception) {
            val fallbackDir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), subDir)
            if (!fallbackDir.exists()) fallbackDir.mkdirs()
            val fallback = File(fallbackDir, fileName)
            fallback.createNewFile()
            fallback
        }
    }

    private fun addMetaRow(document: Document, label: String, value: String) {
        val table = Table(UnitValue.createPercentArray(floatArrayOf(18f, 82f))).useAllAvailableWidth()
        table.addCell(
            Cell().add(Paragraph(label).setBold().setFontSize(8f))
                .setPadding(3f).setTextAlignment(TextAlignment.LEFT).setBorder(Border.NO_BORDER)
        )
        table.addCell(
            Cell().add(Paragraph(value.ifEmpty { "-" }).setFontSize(8f))
                .setPadding(3f).setTextAlignment(TextAlignment.LEFT).setBorder(Border.NO_BORDER)
        )
        document.add(table)
    }

    private fun countHeaderCell(text: String, alignment: TextAlignment): Cell {
        return Cell().add(Paragraph(text).setFontSize(7f).setBold())
            .setPadding(2.5f)
            .setTextAlignment(alignment)
            .setVerticalAlignment(VerticalAlignment.MIDDLE)
    }

    private fun countCell(text: String, alignment: TextAlignment): Cell {
        return Cell().add(Paragraph(text).setFontSize(7f))
            .setPadding(2.5f)
            .setTextAlignment(alignment)
            .setVerticalAlignment(VerticalAlignment.MIDDLE)
    }

    private fun countSubCell(text: String, alignment: TextAlignment): Cell {
        return Cell().add(Paragraph(text).setMarginLeft(20f).setFontSize(7f))
            .setPadding(2.5f)
            .setTextAlignment(alignment)
            .setVerticalAlignment(VerticalAlignment.MIDDLE)
    }
}
