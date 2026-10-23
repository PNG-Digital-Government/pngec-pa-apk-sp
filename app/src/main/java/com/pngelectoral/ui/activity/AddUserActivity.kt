package com.pngelectoral.ui.activity
import ApiConstants
import DatabaseHelper
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import com.karumi.dexter.Dexter
import com.karumi.dexter.MultiplePermissionsReport
import com.karumi.dexter.PermissionToken
import com.karumi.dexter.listener.DexterError
import com.karumi.dexter.listener.PermissionRequest
import com.karumi.dexter.listener.multi.MultiplePermissionsListener
import com.mantra.mfs100.FingerData
import com.mantra.mfs100.MFS100
import com.mantra.mfs100.MFS100Event
import com.pngelectoral.BuildConfig
import com.pngelectoral.R
import com.pngelectoral.utility.CommonMethods
import java.io.ByteArrayOutputStream
import java.io.File


class AddUserActivity : AppCompatActivity(), MFS100Event {
    var mfs100 = MFS100(this)
    var databaseHelper: DatabaseHelper? = null
    var usernameEditText: EditText? = null
    var profilePhotoImageView: ImageView? = null
    var profileFingerprintImageView: ImageView? = null
    var scanResultTextView: TextView? = null
    var scanFingerprintButton: Button? = null
    var takePhotoButton: Button? = null
    var saveUserButton: Button? = null
    var scanResult = ""
    var scanQuality = 0
    lateinit var fingerprintBinary: ByteArray
    lateinit var profilePhotoBinary: ByteArray
    var photoTaken = false
    private lateinit var storagePermissionResultLauncher: ActivityResultLauncher<Intent?>
    var cursor: Cursor? = null


    @RequiresApi(Build.VERSION_CODES.M)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_biomatrix)
        mfs100.SetApplicationContext(this)
        databaseHelper = DatabaseHelper(applicationContext)
        profilePhotoImageView = findViewById<View>(R.id.img_photo_of_NewUser) as ImageView
        profileFingerprintImageView = findViewById<View>(R.id.img_fingerprintOfNewUser) as ImageView
        scanFingerprintButton = findViewById<View>(R.id.btn_scanFingerprintForNewUser) as Button
        usernameEditText = findViewById<View>(R.id.edtxt_username) as EditText
        saveUserButton = findViewById<View>(R.id.btn_saveUser) as Button
        scanResultTextView = findViewById<View>(R.id.txt_scanResult) as TextView
        takePhotoButton = findViewById<View>(R.id.btn_takePhoto) as Button
        initialiseSensor()

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            storagePermissionResultLauncher = registerForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) {
                if (Environment.isExternalStorageManager()) {
                    captureImage()
                }
            }
        }

        scanFingerprintButton!!.setOnClickListener {
            scanResult = ""
            val mainHandler = Handler(Looper.getMainLooper())
            mainHandler.post {
                try {
                    val fingerData = FingerData()
                    val result = mfs100.AutoCapture(fingerData, 0, true)
                    var fingerprintMatched = false

                    if (result != 0) {
                        //Log.d("mfs100",mfs100.GetErrorMsg(result));
                        scanResult =
                            scanResult + "Result Non ZERO ERROR: " + mfs100.GetErrorMsg(result)
                    } else {

                        scanResult = """${scanResult}Fingerprint Scanned
                         Quality: ${fingerData.Quality()}
                        NFIQ: ${fingerData.Nfiq()}"""
                        scanQuality = fingerData.Quality()
                        fingerprintBinary = fingerData.ISOTemplate()

                        if (fingerprintBinary != null) {
                            cursor = databaseHelper!!.allFingerprintsWithUsernames
                            while (cursor!!.moveToNext() && !fingerprintMatched) {
                                val score =
                                    mfs100.MatchISO(fingerprintBinary, cursor!!.getBlob(3))
                                if (score > 75) {
                                    fingerprintMatched = true
                                    mfs100.StopAutoCapture()
                                }
                                else
                                {
                                    fingerprintMatched = false
                                }
                            }
                        }

                        if(fingerprintMatched != true) {
                            val bitmap = BitmapFactory.decodeByteArray(
                                fingerData.FingerImage(),
                                0,
                                fingerData.FingerImage().size
                            )
                            profileFingerprintImageView!!.setImageBitmap(bitmap)
                        }
                        else {
                            val alert = AlertDialog.Builder(this)
                            alert.setTitle("Biomatrix Fingerprint")
                            alert.setMessage("Fingerprint Already Exists.")
                            alert.setPositiveButton("Okay", null)
                            alert.show()
                        }
                    }
                } catch (exception: Exception) {
                    scanResult = "EXCEPTION OCCURED: " + exception.localizedMessage
                }
                if (scanQuality < 80) {
                    scanResultTextView!!.text =
                        "Scan Quality is: $scanQuality. It is advisable to re-scan."
                } else {
                    scanResultTextView!!.text = "Fingerprint scanned with quality: $scanQuality"
                }
            }
        }
        saveUserButton!!.setOnClickListener {
            val username = usernameEditText!!.text.toString()
            if (username.matches("".toRegex())) {
                Toast.makeText(applicationContext, "Username is empty", Toast.LENGTH_SHORT).show()
            } else if (!photoTaken) {
                Toast.makeText(applicationContext, "Profile photo not taken.", Toast.LENGTH_SHORT)
                    .show()
            } else {
                val result = databaseHelper!!.addNewFingerprint(
                    username,
                    profilePhotoBinary,
                    fingerprintBinary
                )
                if (result) {
                    Toast.makeText(
                        applicationContext,
                        "New user saved with it's fingerprint successfully.",
                        Toast.LENGTH_SHORT
                    ).show()
                    finish()
                } else {
                    Toast.makeText(
                        applicationContext,
                        "Could not save new user into the database",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        takePhotoButton!!.setOnClickListener {
//            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
//                requestPermissions(arrayOf(Manifest.permission.CAMERA), MY_CAMERA_PERMISSION_CODE)
//            } else {
//                val cameraIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
//                startActivityForResult(cameraIntent, CAMERA_REQUEST)
//            }
            requestCameraPermission()
        }
    }

    private fun requestCameraPermission() {

        val permissionsList: MutableList<String> = ArrayList()
        permissionsList.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        permissionsList.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        permissionsList.add(Manifest.permission.CAMERA)

        Dexter.withActivity(this)
            .withPermissions(permissionsList)
            .withListener(object : MultiplePermissionsListener {
                override fun onPermissionsChecked(report: MultiplePermissionsReport) {
                    if (report.areAllPermissionsGranted()) {
                        checkManageAllPermission()
                    }
                    if (report.isAnyPermissionPermanentlyDenied) {
                        CommonMethods.showSettingsDialog(this@AddUserActivity)
                    }
                }

                override fun onPermissionRationaleShouldBeShown(
                    permissions: List<PermissionRequest>,
                    token: PermissionToken
                ) {
                    token.continuePermissionRequest()
                }
            }).withErrorListener { error: DexterError? -> }
            .onSameThread()
            .check()

    }


    private fun checkManageAllPermission() {

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            if (Environment.isExternalStorageManager()) {
                captureImage()
            } else {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + BuildConfig.APPLICATION_ID)
                )
                storagePermissionResultLauncher.launch(intent)
            }

        } else {
            captureImage()
        }
    }

    private var selectedImagePath: String? = ""

    private fun captureImage() {
        val voterImageCaptureIntent = Intent(this, VoterUpdateFaceDetectionActivity::class.java)
        startActivityForResult(voterImageCaptureIntent, ApiConstants.REQ_CAMERA)
    }


    override fun OnDeviceAttached(i: Int, i1: Int, b: Boolean) {
        Toast.makeText(applicationContext, "Scanner Attached.", Toast.LENGTH_SHORT).show()
        showSensorDetails()
    }

    override fun OnDeviceDetached() {
        Toast.makeText(applicationContext, "Scanner Detached.", Toast.LENGTH_SHORT).show()
    }

    override fun OnHostCheckFailed(s: String) {}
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
            //Toast.makeText(this, "Fingerprint scanner is NOT connected.", Toast.LENGTH_SHORT).show()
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

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MY_CAMERA_PERMISSION_CODE) {
            //if (grantResults[0] == PackageManager.PERMISSION_GRANTED) //Check for camera permissions
            if (true) {
                Toast.makeText(this, "camera permission granted", Toast.LENGTH_LONG).show()
                val cameraIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                startActivityForResult(cameraIntent, CAMERA_REQUEST)
            } else {
                Toast.makeText(this, "camera permission denied", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
//        if (requestCode == CAMERA_REQUEST && resultCode == RESULT_OK) {
//            val photo = data!!.extras!!["data"] as Bitmap?
//            profilePhotoImageView!!.setImageBitmap(photo)
//            val stream = ByteArrayOutputStream()
//            photo!!.compress(Bitmap.CompressFormat.JPEG, 100, stream)
//            profilePhotoBinary = stream.toByteArray()
//            photoTaken = true
//            //photo.recycle();
//        }

        if (resultCode == Activity.RESULT_OK && data != null) {
            selectedImagePath = data.getStringExtra("Image_path")
            if (selectedImagePath != null) {
                val image =  File(selectedImagePath!!)
                val bitmap = BitmapFactory.decodeFile(selectedImagePath!!)
                profilePhotoImageView!!.setImageBitmap(bitmap)
                val stream = ByteArrayOutputStream()
                bitmap!!.compress(Bitmap.CompressFormat.JPEG, 100, stream)
                profilePhotoBinary = stream.toByteArray()
                photoTaken = true
            }
        }
    }

    companion object {
        private const val CAMERA_REQUEST = 1888
        private const val MY_CAMERA_PERMISSION_CODE = 100
    }
}

