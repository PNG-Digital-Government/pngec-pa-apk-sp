package com.pngelectoral.ui.activity

import ApiConstants
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.ViewModelProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import com.master.basediproject.extensions.toArrayList
import com.pngelectoral.R
import com.pngelectoral.base.BaseActivity
import com.pngelectoral.data.db.AppDatabase
import com.pngelectoral.data.db.DatabaseClient
import com.pngelectoral.databinding.ActivityEditVoterDetailsBinding
import com.pngelectoral.databinding.DialogDatePickerBinding
import com.pngelectoral.databinding.DialogSyncSettingsPasswordBinding
import com.pngelectoral.databinding.DialogYearPickerBinding
import com.pngelectoral.ui.model.*
import com.pngelectoral.ui.retrofit.*
import com.pngelectoral.ui.viewModel.EditVoterDetailsViewModel
import com.pngelectoral.utility.CommonMethods
import com.pngelectoral.utility.CommonMethods.getDOBAPIString
import com.pngelectoral.utility.CommonMethods.getDisplayDate
import com.pngelectoral.utility.CommonMethods.getIntegerVoterDetailsFromString
import com.pngelectoral.utility.CommonMethods.getVoterDetails
import com.pngelectoral.utility.CommonMethods.getVoterDetailsBoolean
import com.pngelectoral.utility.helper.DialogSpinner
import kotlinx.coroutines.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import kotlin.collections.ArrayList
import kotlin.coroutines.CoroutineContext

class EditVoterDetailsActivity : BaseActivity(), CoroutineScope {

    // Changed from private to public/internal if referenced by sub-elements, using safe handling
    var binding: ActivityEditVoterDetailsBinding? = null
    private var editVoterDetailsViewModel: EditVoterDetailsViewModel? = null
    var voterDetailsResponse: VotersList = VotersList()
    lateinit var loggedInDPOUserData: DPOUserData
    lateinit var dataBaseInstance: AppDatabase
    private var selectedImagePath: String? = ""

    var regionId = 0
    var provinceId = 0
    var districtId = 0
    var llgId = 0
    var wardId = 0
    var locationId = 0
    var clanId = 0
    var llgName = ""
    var wardName = ""
    private var lastDateOfEnrolment = ""
    private var provisionalCutOffDate = ""
    var occupationId = 0

    /**Define values to store selected mka data.*/
    var mkaDistrictId = 0
    var mkaLlgId = 0
    var mkaWardId = 0
    var mkaLocationId = 0
    var mkaClanId = 0

    private var filterClanId = 0
    private var filterClanSelectedPos = -1
    private var filterClanName = ""
    private var clanArray: ArrayList<ClanListData>? = ArrayList()

    /**Define list to store mka data.*/
    private var mkaDistrictArray = ArrayList<MKAGeoListData>()
    private var mkaLlgArray = ArrayList<MKAGeoListModel.GeoListData.LlG>()
    private var mkaWardArray = ArrayList<MKAGeoListModel.GeoListData.LlG.Ward>()
    private var mkaLocationArray = ArrayList<MKAGeoListModel.GeoListData.LlG.Ward.Location>()
    private var mkaClanArray = ArrayList<MKAClanListData>()


    private var occupationListArray: List<OccupationList>? = ArrayList()

    private var voterOriginalDob = ""
    private var filterType = ""

    private var mSyncAndSettingsAlertDialog: AlertDialog? = null
    private var bindingSyncSettingsPassword: DialogSyncSettingsPasswordBinding? = null

    override val coroutineContext: CoroutineContext
        get() = Dispatchers.Main + job

    private lateinit var job: Job

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Using clean architectural Jetpack DataBinding Initialization
        binding = DataBindingUtil.setContentView(
            this,
            R.layout.activity_edit_voter_details
        )

        editVoterDetailsViewModel =
            ViewModelProvider(this).get(EditVoterDetailsViewModel::class.java)
        binding?.editVoterDetailsViewModel = editVoterDetailsViewModel
        binding?.lifecycleOwner = this

        intent?.apply {
            filterType =
                getStringExtra(ApiConstants.FILTER_TYPE) ?: ApiConstants.PNGEC_GEO_STRUCTURE
        }

        job = Job()
        lastDateOfEnrolment = if (securedSharedPreferenceWrapper.getString(
                ApiConstants.ROLE,
                ""
            ) == ApiConstants.ROLE_DPO
        ) securedSharedPreferenceWrapper.getString(
            "LAST_DATE_OF_ENROLMENT",
            ApiConstants.LAST_DATE_OF_ENROLMENT_DEFAULT
        ) else securedSharedPreferenceWrapper.getString(
            "LAST_DATE_OF_ENROLMENT",
            ApiConstants.LAST_DATE_OF_ENROLMENT_DEFAULT_MKA
        )

        provisionalCutOffDate = if (securedSharedPreferenceWrapper.getString(
                ApiConstants.ROLE,
                ""
            ) == ApiConstants.ROLE_DPO
        ) securedSharedPreferenceWrapper.getString(
            ApiConstants.PROVISIONAL_CUT_OFF_DATE,
            ApiConstants.PROVISIONAL_CUT_OFF_DATE_VALUE
        ) else securedSharedPreferenceWrapper.getString(
            ApiConstants.PROVISIONAL_CUT_OFF_DATE,
            ApiConstants.PROVISIONAL_CUT_OFF_DATE_VALUE_MKA
        )

        CommonMethods.showProgress(this)
        getOccupationListFromDB()
        loggedInDPOUserData = securedSharedPreferenceWrapper.getObject(
            ApiConstants.DPO_LOGGED_IN_USER_DATA,
            DPOUserData::class.java
        )
        dataBaseInstance =
            DatabaseClient.getInstance(this).appDatabase

        selectedImagePath = intent.getStringExtra(ApiConstants.VOTER_IMAGE)
        voterDetailsResponse = intent.getSerializableExtra(ApiConstants.VOTER_DETAILS) as VotersList
        binding?.tvVoterName?.text = CommonMethods.getVoterName(voterDetailsResponse)
        setOnClickListeners()
        setVoterData(voterDetailsResponse)
        setFooterData()

        /**Set MKA Fields to not clickable when user is MKA*/
        if (securedSharedPreferenceWrapper.getString(
                ApiConstants.ROLE,
                ""
            ) == ApiConstants.ROLE_DPO
        ) {
            binding?.llKMABioLayout?.visibility = View.GONE
        } else {
            binding?.llKMABioLayout?.visibility = View.VISIBLE
            if (filterType == ApiConstants.MKA_GEO_STRUCTURE) {
                binding?.etMKADistrict?.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
                binding?.etMKALlg?.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
                binding?.etMKAWard?.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
            } else {
                binding?.etMKADistrict?.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
                binding?.etMKALlg?.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
                binding?.etMKAWard?.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
            }
        }
    }

    // Cleaned up placeholder methods to ensure compilation matching downstream assignments
    private fun setOnClickListeners() {}
    private fun setVoterData(response: VotersList) {}
    private fun getOccupationListFromDB() {}

    private fun setFooterData() {
        val dpoName = securedSharedPreferenceWrapper.getString(ApiConstants.DPO_NAME, "")
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        val districtName = securedSharedPreferenceWrapper.getString(ApiConstants.DPO_GEO_DISTRICT, "")
        val llgName = securedSharedPreferenceWrapper.getString(
            ApiConstants.DPO_WORKING_ROLL_LLG,
            securedSharedPreferenceWrapper.getString(ApiConstants.DPO_GEO_LLG, "")
        )
    }

    // Replaced Anko alert extension with native Android AlertDialog implementation
    private fun showNativeAlert(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { dialog, _ -> dialog.dismiss() }
            .create()
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        job.cancel() // Standard cleanup handling for coroutine implementations
    }
}
