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
        limit: Int = 50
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

            val (selectionSql, selectionArgs) = when (type) {
                SearchType.SEVISPASS_ID -> {
                    "SELECT electorId, voterName, lName, fName, gender, dob, provinceId, districtId, llgId, wardId, locationId, status, sevisPassId, sevisPassStatus " +
                            "FROM voterslist WHERE sevisPassId = ? LIMIT $limit" to arrayOf(query.trim())
                }
                SearchType.ELECTOR_ID -> {
                    "SELECT electorId, voterName, lName, fName, gender, dob, provinceId, districtId, llgId, wardId, locationId, status, sevisPassId, sevisPassStatus " +
                            "FROM voterslist WHERE electorId = ? LIMIT $limit" to arrayOf(query.trim())
                }
                SearchType.NAME -> {
                    val trimmed = query.trim()
                    val parts = trimmed.split("\\s+".toRegex()).filter { it.isNotEmpty() }
                    if (parts.size >= 2) {
                        val first = parts[0]
                        val last = parts.subList(1, parts.size).joinToString(" ")
                        "SELECT electorId, voterName, lName, fName, gender, dob, provinceId, districtId, llgId, wardId, locationId, status, sevisPassId, sevisPassStatus " +
                                "FROM voterslist WHERE voterName LIKE ? OR (fName LIKE ? AND lName LIKE ?) OR (lName LIKE ? AND fName LIKE ?) LIMIT $limit" to
                                arrayOf("%$trimmed%", "$first%", "$last%", "$first%", "$last%")
                    } else {
                        "SELECT electorId, voterName, lName, fName, gender, dob, provinceId, districtId, llgId, wardId, locationId, status, sevisPassId, sevisPassStatus " +
                                "FROM voterslist WHERE voterName LIKE ? OR lName LIKE ? OR fName LIKE ? LIMIT $limit" to
                                arrayOf("$trimmed%", "$trimmed%", "$trimmed%")
                    }
                }
            }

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
}
