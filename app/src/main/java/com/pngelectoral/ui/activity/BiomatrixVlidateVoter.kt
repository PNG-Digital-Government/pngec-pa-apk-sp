package com.pngelectoral.ui.activity

import DatabaseHelper
import android.app.AlertDialog
import android.database.Cursor
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.mantra.mfs100.FingerData
import com.mantra.mfs100.MFS100
import com.mantra.mfs100.MFS100Event
import com.pngelectoral.R


class BiomatrixVlidateVoter : AppCompatActivity(), MFS100Event {
    var usernameTextView: TextView? = null
    var scanFingerprintButton: Button? = null
    var profilePhoto: ImageView? = null
    var fingerprintBinary: ByteArray? = null
    var mfs100 = MFS100(this)
    var databaseHelper: DatabaseHelper? = null
    var cursor: Cursor? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_biomatrix_vlidate_voter)
        databaseHelper = DatabaseHelper(this)
        mfs100.SetApplicationContext(this)
        initialiseSensor()
        usernameTextView = findViewById<View>(R.id.txt_usernameRecognised) as TextView
        scanFingerprintButton = findViewById<View>(R.id.btn_scanFingerprintForValidateVoter) as Button
        profilePhoto = findViewById<View>(R.id.img_profilePhoto) as ImageView

        scanFingerprintButton!!.setOnClickListener {
            val mainHandler = Handler(Looper.getMainLooper())
            mainHandler.post {
                try {
                    val fingerData = FingerData()
                    Log.d("mfs100", "Starting Auto Capture...")
                    usernameTextView!!.text = "Ready to Scan. Rest your finger on the scanner"
                    val result = mfs100.AutoCapture(fingerData, 0, true)
                    if (result != 0) {
                        Log.d("mfs100", mfs100.GetErrorMsg(result))
                        usernameTextView!!.text = "" + mfs100.GetErrorMsg(result)
                    } else {
                        Log.d(
                            "mfs100", """Fingerprint Scanned
                                 Quality: ${fingerData.Quality()}
                                NFIQ: ${fingerData.Nfiq()}"""
                        )
                        if (fingerData.Quality() > 75) {
                            fingerprintBinary = fingerData.ISOTemplate()
                            if (fingerprintBinary != null) {
                                var fingerprintMatched = false
                                cursor = databaseHelper!!.allFingerprintsWithUsernames
                                while (cursor!!.moveToNext() && !fingerprintMatched) {
                                    val score =
                                        mfs100.MatchISO(fingerprintBinary, cursor!!.getBlob(3))
                                    if (score > 75) {
                                        usernameTextView!!.text = """
                                                User Detected: ${cursor!!.getString(1)}
                                                User ID: ${cursor!!.getInt(0)}
                                                """.trimIndent()
                                        val bytes = cursor!!.getBlob(2)
                                        val bitmap =
                                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                        profilePhoto!!.setImageBitmap(bitmap)
                                        fingerprintMatched = true
                                        mfs100.StopAutoCapture()
                                    }
                                }
                                if (fingerprintMatched == false) {
                                    usernameTextView!!.text = "No Match Found"
                                    mfs100.StopAutoCapture()
                                }
                            }
                            run {
                                if (fingerprintBinary == null) usernameTextView!!.text =
                                    "fingerprintBinary is null!"
                                mfs100.StopAutoCapture()
                            }
                        } else {
                            usernameTextView!!.text = "Couldn't Get a proper print. Try Again."
                            mfs100.StopAutoCapture()
                        }
                    }
                } catch (exception: Exception) {
                    Log.d(
                        "mfs100",
                        "Exception occured while scanning fingerprint. If crashed, exception occured while display Toast."
                    )
                    usernameTextView!!.text =
                        "Couldn't Start the scanner at this time. Please try again."
                }
            }
        }
    }

    override fun OnDeviceAttached(i: Int, i1: Int, b: Boolean) {
        Toast.makeText(applicationContext, "Scanner Attached.", Toast.LENGTH_SHORT).show()
        showSensorDetails()
    }

    override fun OnDeviceDetached() {
        Toast.makeText(applicationContext, "Scanner Detached.", Toast.LENGTH_SHORT).show()
    }

    override fun OnHostCheckFailed(s: String) {}
    override fun onBackPressed() {
        mfs100.StopAutoCapture()
        super.onBackPressed()
    }

    private fun initialiseSensor() {
        var sensorInformation = ""
        if (mfs100.IsConnected()) {
            Toast.makeText(this, "Fingerprint scanner is connected.", Toast.LENGTH_SHORT).show()
            if (mfs100.LoadFirmware() == 0) {
                Toast.makeText(
                    this,
                    "Fingerprint scanner firmware loaded successfully.",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(this, "Fingerprint scanner firmware NOT loaded.", Toast.LENGTH_SHORT)
                    .show()
            }
            val result = mfs100.Init()
            if (result != 0) {
                Toast.makeText(
                    this,
                    "Error occured while initialsing the sensor.",
                    Toast.LENGTH_SHORT
                ).show()
                Log.d("mfs100", mfs100.GetErrorMsg(result))
            } else {
                val deviceInfo = mfs100.GetDeviceInfo()
                sensorInformation = if (deviceInfo != null) {
                    val information =
                        "SERIAL No.: " + deviceInfo.SerialNo() + "Make: " + deviceInfo.Make() + "Model: " + deviceInfo.Model()
                    Log.d("mfs100", "Device Information\n$information")
                    sensorInformation + information
                } else {
                    Log.d("mfs100", "Error occured while retriving device information")
                    "Error occured while retriving device information"
                }
            }
            val certificate = mfs100.GetCertification()
            sensorInformation = if (certificate != null) {
                Log.d("mfs100", "Certificate: $certificate")
                "$sensorInformation\nCertificate: $certificate"
            } else {
                Log.d("mfs100", "No Certificate Found. MFS100 not initialised.")
                "$sensorInformation\nNo Certificate Found. MFS100 not initialised"
            }
//            val alert = AlertDialog.Builder(this)
//            alert.setTitle("Connected Sensor Information")
//            alert.setMessage(sensorInformation)
//            alert.setPositiveButton("Okay", null)
//            alert.show()
            Toast.makeText(this, sensorInformation, Toast.LENGTH_SHORT).show()
        } else {
//            Toast.makeText(this, "Fingerprint scanner is NOT connected.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSensorDetails() {
        var sensorInformation = ""
        mfs100.Init()
        val deviceInfo = mfs100.GetDeviceInfo()
        sensorInformation = if (deviceInfo != null) {
            val information =
                "SERIAL No.: " + deviceInfo.SerialNo() + "Make: " + deviceInfo.Make() + "Model: " + deviceInfo.Model()
            Log.d("mfs100", "Device Information\n$information")
            sensorInformation + information
        } else {
            Log.d("mfs100", "Error occured while retriving device information")
            "Error occured while retriving device information"
        }
        val certificate = mfs100.GetCertification()
        sensorInformation = if (certificate != null) {
            Log.d("mfs100", "Certificate: $certificate")
            "$sensorInformation\nCertificate: $certificate"
        } else {
            Log.d("mfs100", "No Certificate Found. MFS100 not initialised.")
            "$sensorInformation\nNo Certificate Found. MFS100 not initialised"
        }
//        val alert = AlertDialog.Builder(this)
//        alert.setTitle("Sensor Information | MFS100")
//        alert.setMessage(sensorInformation)
//        alert.setPositiveButton("Okay", null)
//        alert.show()
        Toast.makeText(this, sensorInformation, Toast.LENGTH_SHORT).show()
    }
}
