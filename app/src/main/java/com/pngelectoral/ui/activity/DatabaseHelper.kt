import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class DatabaseHelper(context: Context?) : SQLiteOpenHelper(context, DATABASE_NAME, null, 1) {
    override fun onCreate(sqLiteDatabase: SQLiteDatabase) {
        sqLiteDatabase.execSQL("CREATE TABLE fingerprints (user_id INTEGER PRIMARY KEY AUTOINCREMENT,username TEXT,profile_photo BLOB,fingerprint_binary BLOB)")
    }

    override fun onUpgrade(sqLiteDatabase: SQLiteDatabase, i: Int, i1: Int) {
        sqLiteDatabase.execSQL("DROP TABLE IF EXISTS fingerprints")
        onCreate(sqLiteDatabase)
    }

    fun addNewFingerprint(
        username: String?,
        profilePhoto: ByteArray?,
        fingerprintISO: ByteArray?
    ): Boolean {
        val database = this.writableDatabase
        val contentValues = ContentValues()
        contentValues.put("username", username)
        contentValues.put("fingerprint_binary", fingerprintISO)
        contentValues.put("profile_photo", profilePhoto)
        val result = database.insert("fingerprints", null, contentValues)
        return if (result == -1L) {
            false
        } else {
            true
        }
    }

    val allFingerprintsWithUsernames: Cursor
        get() {
            val database = this.readableDatabase
            return database.rawQuery("SELECT * FROM fingerprints", null)
        }

    companion object {
        const val DATABASE_NAME = "Users_DB"
    }
}
