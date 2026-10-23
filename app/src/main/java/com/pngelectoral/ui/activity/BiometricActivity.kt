package com.pngelectoral.ui.activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import com.pngelectoral.R

class BiometricActivity : AppCompatActivity() {
    var addUserButton: Button? = null
    var showAllVotersButton: Button? = null
    var validateVoterButton: Button? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_biomatirx_main)
        addUserButton = findViewById<View>(R.id.btn_addNewVoter) as Button
        showAllVotersButton = findViewById<View>(R.id.btn_showAllVoters) as Button
        validateVoterButton = findViewById<View>(R.id.btn_validateVoter) as Button
        addUserButton!!.setOnClickListener {
            val intent = Intent(applicationContext, AddUserActivity::class.java)
            startActivity(intent)
        }
        showAllVotersButton!!.setOnClickListener {
            val intent = Intent(applicationContext, BiomatrixAllVoters::class.java)
            startActivity(intent)
        }
        validateVoterButton!!.setOnClickListener {
            val intent = Intent(applicationContext, BiomatrixVlidateVoter::class.java)
            startActivity(intent)
        }
    }
}
