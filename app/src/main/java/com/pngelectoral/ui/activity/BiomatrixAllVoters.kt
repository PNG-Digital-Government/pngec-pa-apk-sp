package com.pngelectoral.ui.activity
import DatabaseHelper
import android.database.Cursor
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.pngelectoral.R

class BiomatrixAllVoters : AppCompatActivity() {
    var textView: TextView? = null
    var cursor: Cursor? = null
    var databaseHelper: DatabaseHelper? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_biomatrix_all_voters)
        var data = ""
        textView = findViewById<View>(R.id.txt_dataDisplay) as TextView
        databaseHelper = DatabaseHelper(this)
        cursor = databaseHelper!!.allFingerprintsWithUsernames
        var counter = 0
        while (cursor!!.moveToNext()) {
            data =
                data + "ID: " + cursor!!.getInt(0) + "      |     " + "Name: " + cursor!!.getString(1) + "\n"
            //data = data + "Finger: " + cursor.getBlob(2) + "\n";
            counter++
        }
        //data = "$data\nCOUNTER: $counter"
        textView!!.text = data
    }
}