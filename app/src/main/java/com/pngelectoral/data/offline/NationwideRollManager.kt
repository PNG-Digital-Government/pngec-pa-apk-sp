package com.pngelectoral.data.offline

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Environment
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Phase 2 Nationwide 6M Offline SQLite Roll Mobile Viewer (Point 7)
 * Directly queries pre-indexed read-only SQLite database on SD card / app storage.
 * Provides instant lookups across 6,000,000 voter records with SHA-256 integrity verification.
 */
object NationwideRollManager {

    enum class SearchType {
        NAME,
        ELECTOR_ID,
        SEVISPASS_ID
    }

    data class OfflineRollVoter(
        val electorId: Long,
        val voterName: String,
        val lName: String,
        val fName: String,
        val gender: String,
        val dob: String,
        val provinceId: Int,
        val districtId: Int,
        val llgId: Int,
        val wardId: Int,
        val locationId: Int,
        val status: String,
        val sevisPassId: String,
        val sevisPassStatus: String
    )

    private const val DB_FILENAME = "pngec_nationwide_roll.db"

    /**
     * Finds the nationwide SQLite roll on internal storage, app external files, or SD card.
     */
    fun findNationwideRollFile(context: Context): File? {
        val candidates = mutableListOf<File>()

        try {
            val appDirs = context.getExternalFilesDirs(null)
            if (appDirs != null) {
                for (dir in appDirs) {
                    if (dir != null) {
                        candidates.add(File(dir, DB_FILENAME))
                        candidates.add(File(dir, "roll/$DB_FILENAME"))
                    }
                }
            }
        } catch (ignored: Exception) {}

        candidates.add(File(context.filesDir, DB_FILENAME))

        try {
            val downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadDir != null) {
                candidates.add(File(downloadDir, DB_FILENAME))
            }
        } catch (ignored: Exception) {}

        try {
            val extDir = Environment.getExternalStorageDirectory()
            if (extDir != null) {
                candidates.add(File(extDir, "Download/$DB_FILENAME"))
                candidates.add(File(extDir, "PNGEC/$DB_FILENAME"))
                candidates.add(File(extDir, DB_FILENAME))
            }
        } catch (ignored: Exception) {}

        return candidates.firstOrNull {
            try {
                it.exists() && it.isFile && it.length() > 0
            } catch (e: Exception) {
                false
            }
        }
    }

    /**
     * Imports a nationwide SQLite database file from a content Uri (e.g. system file picker).
     */
    fun importFromUri(context: Context, sourceUri: android.net.Uri): Boolean {
        return try {
            val targetFile = getDefaultStorageFile(context)
            if (targetFile.parentFile?.exists() == false) {
                targetFile.parentFile?.mkdirs()
            }
            val tempFile = File(targetFile.parentFile, "temp_import.db")
            if (tempFile.exists()) tempFile.delete()

            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                java.io.FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(65536)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }

            if (tempFile.exists() && tempFile.length() > 0) {
                if (targetFile.exists()) targetFile.delete()
                tempFile.renameTo(targetFile)
            } else {
                false
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /**
     * Gets default primary file location where in-app downloads save the database.
     */
    fun getDefaultStorageFile(context: Context): File {
        return File(context.getExternalFilesDir(null), DB_FILENAME)
    }

    /**
     * Returns true if a valid nationwide roll database exists on storage or SD card.
     */
    fun isInstalled(context: Context): Boolean {
        val f = findNationwideRollFile(context)
        return f != null && f.exists() && f.length() > 0
    }

    /**
     * Returns size in megabytes of the installed nationwide database.
     */
    fun getInstalledSizeMb(context: Context): Long {
        return (findNationwideRollFile(context)?.length() ?: 0L) / (1024L * 1024L)
    }

    /**
     * Returns human-readable size string (e.g. "452 MB" or "152 KB" when < 1 MB).
     */
    fun getInstalledSizeFormatted(context: Context): String {
        val bytes = findNationwideRollFile(context)?.length() ?: 0L
        if (bytes >= 1024L * 1024L) {
            return "${bytes / (1024L * 1024L)} MB"
        }
        val kb = bytes / 1024L
        return if (kb > 0) "$kb KB" else "$bytes B"
    }

    /**
     * Returns total voter count in the installed SQLite roll, or -1 if invalid/unreadable.
     */
    fun getInstalledVoterCount(context: Context): Long {
        val dbFile = findNationwideRollFile(context) ?: return -1L
        var db: SQLiteDatabase? = null
        return try {
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            db.rawQuery("SELECT COUNT(*) FROM voterslist", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            }
        } catch (e: Exception) {
            e.printStackTrace()
            -1L
        } finally {
            try {
                db?.close()
            } catch (ignored: Exception) {}
        }
    }

    /**
     * Validates SHA-256 checksum of the SQLite database against its .sha256 companion file if present.
     */
    fun verifyChecksum(dbFile: File): Boolean {
        val checksumFile = File("${dbFile.absolutePath}.sha256")
        if (!checksumFile.exists() || !checksumFile.isFile) {
            // Companion .sha256 file is optional for direct in-app downloads
            return dbFile.exists() && dbFile.length() > 0
        }

        return try {
            val expectedHash = checksumFile.readText().trim().split("\\s+".toRegex())[0].lowercase()
            val actualHash = computeFileSha256(dbFile).lowercase()
            expectedHash.equals(actualHash, ignoreCase = true)
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (fis.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Executes fast indexed search across the 6-million voter SQLite database.
     */
    fun searchNationwideRoll(
        context: Context,
        query: String,
        type: SearchType = SearchType.NAME,
        limit: Int = 50,
        provinceId: Int = 0,
        districtId: Int = 0,
        llgId: Int = 0,
        wardId: Int = 0,
        gender: String = "",
        firstName: String = "",
        lastName: String = ""
    ): List<OfflineRollVoter> {
        val dbFile = findNationwideRollFile(context) ?: return emptyList()

        // Enforce SHA-256 integrity verification before opening database
        if (!verifyChecksum(dbFile)) {
            android.util.Log.e("NationwideRoll", "Cryptographic SHA-256 verification failed for offline database: ${dbFile.name}")
            return emptyList()
        }

        val results = mutableListOf<OfflineRollVoter>()

        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)

            val whereClauses = mutableListOf<String>()
            val argsList = mutableListOf<String>()

            if (wardId > 0) {
                whereClauses.add("wardId = ?")
                argsList.add(wardId.toString())
            } else if (llgId > 0) {
                whereClauses.add("llgId = ?")
                argsList.add(llgId.toString())
            } else if (districtId > 0) {
                whereClauses.add("districtId = ?")
                argsList.add(districtId.toString())
            } else if (provinceId > 0) {
                whereClauses.add("provinceId = ?")
                argsList.add(provinceId.toString())
            }

            if (gender.isNotEmpty()) {
                whereClauses.add("gender = ?")
                argsList.add(gender)
            }

            when (type) {
                SearchType.SEVISPASS_ID -> {
                    whereClauses.add("sevisPassId = ?")
                    argsList.add(query.trim())
                }
                SearchType.ELECTOR_ID -> {
                    whereClauses.add("electorId = ?")
                    argsList.add(query.trim())
                }
                SearchType.NAME -> {
                    val fTrim = firstName.trim()
                    val lTrim = lastName.trim()
                    if (fTrim.isNotEmpty() && lTrim.isNotEmpty()) {
                        addPrefixRangeFilter("lName", lTrim, whereClauses, argsList)
                        addPrefixRangeFilter("fName", fTrim, whereClauses, argsList)
                    } else if (lTrim.isNotEmpty()) {
                        addPrefixRangeFilter("lName", lTrim, whereClauses, argsList)
                    } else if (fTrim.isNotEmpty()) {
                        addPrefixRangeFilter("fName", fTrim, whereClauses, argsList)
                    } else {
                        val trimmed = query.trim()
                        if (trimmed.isNotEmpty()) {
                            val parts = trimmed.split("\\s+".toRegex()).filter { it.isNotEmpty() }
                            if (parts.size >= 2) {
                                val first = parts[0]
                                val last = parts.subList(1, parts.size).joinToString(" ")
                                val (fLo, fHi) = prefixBounds(first)
                                val (lLo, lHi) = prefixBounds(last)
                                whereClauses.add(
                                    "((fName COLLATE NOCASE >= ? AND fName COLLATE NOCASE < ? AND lName COLLATE NOCASE >= ? AND lName COLLATE NOCASE < ?) " +
                                        "OR (lName COLLATE NOCASE >= ? AND lName COLLATE NOCASE < ? AND fName COLLATE NOCASE >= ? AND fName COLLATE NOCASE < ?))"
                                )
                                argsList.addAll(listOf(fLo, fHi, lLo, lHi, fLo, fHi, lLo, lHi))
                            } else {
                                val (lo, hi) = prefixBounds(trimmed)
                                whereClauses.add(
                                    "((lName COLLATE NOCASE >= ? AND lName COLLATE NOCASE < ?) " +
                                        "OR (fName COLLATE NOCASE >= ? AND fName COLLATE NOCASE < ?))"
                                )
                                argsList.addAll(listOf(lo, hi, lo, hi))
                            }
                        }
                    }
                }
            }

            val whereSql = if (whereClauses.isNotEmpty()) "WHERE " + whereClauses.joinToString(" AND ") else ""
            val selectionSql = "SELECT electorId, voterName, lName, fName, gender, dob, provinceId, districtId, llgId, wardId, locationId, status, sevisPassId, sevisPassStatus " +
                "FROM voterslist $whereSql LIMIT $limit"
            val selectionArgs = argsList.toTypedArray()

            db.rawQuery(selectionSql, selectionArgs).use { cursor ->
                while (cursor.moveToNext()) {
                    results.add(
                        OfflineRollVoter(
                            electorId = cursor.getLong(cursor.getColumnIndexOrThrow("electorId")),
                            voterName = cursor.getString(cursor.getColumnIndexOrThrow("voterName")) ?: "",
                            lName = cursor.getString(cursor.getColumnIndexOrThrow("lName")) ?: "",
                            fName = cursor.getString(cursor.getColumnIndexOrThrow("fName")) ?: "",
                            gender = cursor.getString(cursor.getColumnIndexOrThrow("gender")) ?: "",
                            dob = cursor.getString(cursor.getColumnIndexOrThrow("dob")) ?: "",
                            provinceId = cursor.getInt(cursor.getColumnIndexOrThrow("provinceId")),
                            districtId = cursor.getInt(cursor.getColumnIndexOrThrow("districtId")),
                            llgId = cursor.getInt(cursor.getColumnIndexOrThrow("llgId")),
                            wardId = cursor.getInt(cursor.getColumnIndexOrThrow("wardId")),
                            locationId = cursor.getInt(cursor.getColumnIndexOrThrow("locationId")),
                            status = cursor.getString(cursor.getColumnIndexOrThrow("status")) ?: "",
                            sevisPassId = cursor.getString(cursor.getColumnIndexOrThrow("sevisPassId")) ?: "",
                            sevisPassStatus = cursor.getString(cursor.getColumnIndexOrThrow("sevisPassStatus")) ?: ""
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            try {
                db?.close()
            } catch (ignored: Exception) {}
        }

        return results
    }

    private fun prefixBounds(prefix: String): Pair<String, String> {
        val lower = prefix.lowercase(java.util.Locale.US)
        val lastChar = lower[lower.length - 1]
        val upper = if (lastChar == '\uFFFF') {
            "$lower\uFFFF"
        } else {
            lower.dropLast(1) + (lastChar.toInt() + 1).toChar()
        }
        return lower to upper
    }

    private fun addPrefixRangeFilter(
        column: String,
        prefix: String,
        whereClauses: MutableList<String>,
        argsList: MutableList<String>
    ) {
        val (lower, upper) = prefixBounds(prefix)
        whereClauses.add("$column COLLATE NOCASE >= ? AND $column COLLATE NOCASE < ?")
        argsList.add(lower)
        argsList.add(upper)
    }
}
