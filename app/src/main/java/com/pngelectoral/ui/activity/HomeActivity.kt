package com.pngelectoral.ui.activity

import ApiConstants
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.ViewModelProvider
import com.google.gson.JsonObject
import com.pngelectoral.BuildConfig
import com.pngelectoral.R
import com.pngelectoral.base.BaseActivity
import com.pngelectoral.data.db.AppDatabase
import com.pngelectoral.data.db.DatabaseClient
import com.pngelectoral.databinding.ActivityHomeBinding
import com.pngelectoral.databinding.DialogSyncSettingsPasswordBinding
import com.pngelectoral.databinding.ItemHomeBinding
import com.pngelectoral.datasync.BackgroundJobTracker
import com.pngelectoral.datasync.DailySyncReportHelper
import com.pngelectoral.datasync.DownloadNewVotersSyncService
import com.pngelectoral.datasync.SyncReportGenerator
import com.pngelectoral.datasync.SyncV2Worker
import com.pngelectoral.ui.adapter.GenericAdapter
import com.pngelectoral.ui.model.DPOUserData
import com.pngelectoral.ui.model.LocationList
import com.pngelectoral.ui.model.VotersList
import com.pngelectoral.ui.viewModel.HomeViewModel
import com.pngelectoral.utility.CommonMethods
import com.pngelectoral.utility.NetworkStatusMonitor
import kotlinx.coroutines.*
import okhttp3.internal.wait
import org.jetbrains.anko.alert
import org.jetbrains.anko.cancelButton
import org.jetbrains.anko.okButton
import java.io.File
import java.util.*
import kotlin.coroutines.CoroutineContext


class HomeActivity : BaseActivity(), CoroutineScope {

    private var binding: ActivityHomeBinding? = null
    private var homeViewModel: HomeViewModel? = null
    lateinit var loggedInDPOUserData: DPOUserData
    lateinit var dataBaseInstance: AppDatabase
    private var homePageMenu = mutableListOf<String>()
    private var homeMenuAdapter: GenericAdapter<String, ItemHomeBinding>? = null
    var provinceName = ""
    private var baseFooterText = ""
    private var lastOnlineState: Boolean? = null

    override val coroutineContext: CoroutineContext
        get() = Dispatchers.Main + job

    private lateinit var job: Job

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = DataBindingUtil.setContentView(
            this,
            R.layout.activity_home
        )
        homeViewModel =
            ViewModelProvider(this).get(HomeViewModel::class.java)
        binding?.homeViewModel = homeViewModel

        job = Job()

        loggedInDPOUserData = securedSharedPreferenceWrapper.getObject(
            ApiConstants.DPO_LOGGED_IN_USER_DATA,
            DPOUserData::class.java
        )
        dataBaseInstance =
            DatabaseClient.getInstance(this).appDatabase
        provinceName = securedSharedPreferenceWrapper.getString(ApiConstants.DPO_GEO_PROVINCE, "")

        setHeaderAndFooterData()
        setupHeaderStatusAndNotifications()
        setHomePageAdapter()
        addObservers()
        NetworkStatusMonitor.start(this)
        BackgroundJobTracker.refreshUnreadCount(this)
    }

    override fun onResume() {
        super.onResume()
        BackgroundJobTracker.refreshUnreadCount(this)
        updateNetworkUI(NetworkStatusMonitor.checkCurrentlyOnline(this))
    }

    override fun onDestroy() {
        job.cancel() // cancel the Job
        super.onDestroy()
    }

    private fun setHeaderAndFooterData() {

        val year = Calendar.getInstance().get(Calendar.YEAR)
        val districtName = securedSharedPreferenceWrapper.getString(
            ApiConstants.DPO_GEO_DISTRICT,
            ""
        )
        val dpoName = securedSharedPreferenceWrapper.getString(
            ApiConstants.DPO_NAME,
            ""
        )
        val version = packageManager.getPackageInfo(packageName, 0).versionName

        val headerTitle = "$year - $districtName District Roll Update"
        binding?.tvTitle?.text = headerTitle

        val llgName = securedSharedPreferenceWrapper.getString(
            ApiConstants.DPO_WORKING_ROLL_LLG,
            securedSharedPreferenceWrapper.getString(
                ApiConstants.DPO_GEO_LLG,
                ""
            )
        )
        val wardName = securedSharedPreferenceWrapper.getString(
            ApiConstants.DPO_WORKING_ROLL_WARD,
            securedSharedPreferenceWrapper.getString(
                ApiConstants.DPO_GEO_WARD,
                ""
            )
        )

        var environment = ""

        if (BuildConfig.FLAVOR == "training") {
            environment = "training"
        } else if (BuildConfig.FLAVOR == "production") {
            environment = "production"
        } else if (BuildConfig.FLAVOR == "dev") {
            environment = "training"
        }


        val tvBottomDataTitle: String = if (wardName.isEmpty())
            "Version: $version | District: $districtName | DPO: $dpoName | ENV: $environment"
        else {
            val wardNameDisplay = "$districtName/$llgName/$wardName"
            "Version: $version | Ward: $wardNameDisplay | DPO: $dpoName | ENV: $environment"
        }
        baseFooterText = tvBottomDataTitle
        updateNetworkUI(NetworkStatusMonitor.checkCurrentlyOnline(this))

//        launch(Dispatchers.Main) {
//            val result: List<VotersList>? = withContext(Dispatchers.IO) {
//                getAllVotersList()
//            }
//            binding?.tvBottomData?.text = result!!.size.toString()
//        }

    }

    private fun getAllVotersList(): List<VotersList>? {
        return dataBaseInstance.votersListDao().getAllVotersList(
            loggedInDPOUserData.region.toInt(),
            loggedInDPOUserData.province.toInt(),
            loggedInDPOUserData.district.toInt()
        )
    }

    private fun setHomePageAdapter() {
        when (securedSharedPreferenceWrapper.getString(ApiConstants.ROLE, "")){
            ApiConstants.ROLE_DPO -> {
                homePageMenu.add(getString(R.string.working_roll))
                homePageMenu.add(getString(R.string.roll_look_up))
                homePageMenu.add(getString(R.string.new_enrolment))
                homePageMenu.add(getString(R.string.transfer_in_enrolment))
                homePageMenu.add(getString(R.string.provisional_enrolment))
                homePageMenu.add(getString(R.string.sync))
                homePageMenu.add(getString(R.string.settings))
                homePageMenu.add(getString(R.string.sign_out))
            }
            ApiConstants.ROLE_MKA -> {
                homePageMenu.add(getString(R.string.working_roll_pngec))
                homePageMenu.add(getString(R.string.working_roll_mka))
                homePageMenu.add(getString(R.string.roll_look_up))
                homePageMenu.add(getString(R.string.new_enrolment))
                homePageMenu.add(getString(R.string.transfer_in_enrolment))
                homePageMenu.add(getString(R.string.provisional_enrolment))
//                homePageMenu.add(getString(R.string.sync_pngec))
                homePageMenu.add(getString(R.string.sync_mka))
                homePageMenu.add(getString(R.string.settings))
                homePageMenu.add(getString(R.string.sign_out))
            }
            else -> {
                homePageMenu.add(getString(R.string.working_roll))
                homePageMenu.add(getString(R.string.roll_look_up))
                homePageMenu.add(getString(R.string.new_enrolment))
                homePageMenu.add(getString(R.string.transfer_in_enrolment))
                homePageMenu.add(getString(R.string.provisional_enrolment))
                homePageMenu.add(getString(R.string.sync))
                homePageMenu.add(getString(R.string.settings))
                homePageMenu.add(getString(R.string.sign_out))
            }
        }

        homeMenuAdapter = object :
            GenericAdapter<String, ItemHomeBinding>(homePageMenu) {
            override fun getLayoutId(): Int {
                return R.layout.item_home
            }

            override fun onBindData(
                model: String?,
                position: Int,
                dataBinding: ItemHomeBinding?
            ) {
                dataBinding?.tvMenuTitle?.text = model
                dataBinding?.cvParent?.setOnClickListener {
                    navigateToClickedModule(model)
                }

            }
        }
        binding?.rvHomeMenu?.adapter = homeMenuAdapter
    }

    private fun isNullOrInvalidDobHome(dobRaw: String?): Boolean {
        val raw = dobRaw?.trim().orEmpty()
        if (raw.isEmpty() || raw == "-" || raw.startsWith("0001") || raw.endsWith("0001")) return true
        val datePart = raw.substringBefore("T").trim()
        val formats = listOf("yyyy-MM-dd", "dd-MM-yyyy", "dd/MM/yyyy", "MM/dd/yyyy")
        for (fmt in formats) {
            try {
                val sdf = java.text.SimpleDateFormat(fmt, java.util.Locale.US).apply { isLenient = false }
                val parsed = sdf.parse(datePart) ?: continue
                val cal = java.util.Calendar.getInstance().apply { time = parsed }
                if (cal.get(java.util.Calendar.YEAR) < 1900 || parsed.after(java.util.Date())) return true
                return false
            } catch (_: Exception) {
            }
        }
        return true
    }

    private fun navigateToClickedModule(menuItem: String?) {

        when (menuItem) {
            getString(R.string.working_roll) -> {
                var objHomeActivity = this
                launch(Dispatchers.Main) {
                    val result: List<VotersList>? = withContext(Dispatchers.IO) {
                        validateRollAndSync()
                    }

                    val effectiveFilterType = if (securedSharedPreferenceWrapper.getString(
                            ApiConstants.ROLE, ""
                        ) == ApiConstants.ROLE_MKA || (loggedInDPOUserData.mkaDistrict?.toIntOrNull() ?: 0) > 0
                    ) ApiConstants.MKA_GEO_STRUCTURE else ApiConstants.PNGEC_GEO_STRUCTURE
                    val hasMissingGenderOrDob = withContext(Dispatchers.IO) {
                        if (SyncReportGenerator.getWardVotersMissingGenderOrDob(this@HomeActivity, effectiveFilterType).isNotEmpty()) {
                            true
                        } else {
                            val wc = SyncReportGenerator.resolveWardContext(this@HomeActivity, effectiveFilterType)
                            val allVoters = dataBaseInstance.votersListDao().all ?: emptyList()
                            allVoters.any { v ->
                                val inWard = wc.wardId <= 0 || v.wardId == wc.wardId || v.mkaWardId == wc.wardId
                                val missingClan = (v.clanId == null || v.clanId == 0) && CommonMethods.getVoterDetails(v.clanName).isBlank()
                                val missingGender = CommonMethods.getVoterDetails(v.gender).trim().lowercase() !in listOf("m", "f", "male", "female")
                                inWard && (missingClan || missingGender || isNullOrInvalidDobHome(v.dob))
                            }
                        }
                    }
                    if (!result.isNullOrEmpty() || hasMissingGenderOrDob) {
                        alert(getString(R.string.gender_clan_null_message)) {
                            okButton {
                                if (provinceName == "NATIONAL CAPITAL DISTRICT") {
                                    if (securedSharedPreferenceWrapper.getString(
                                            ApiConstants.DPO_WORKING_ROLL_LOCATION,
                                            ""
                                        ).isNotEmpty()
                                    ) {
                                        startActivity(
                                            Intent(
                                                objHomeActivity,
                                                WardRollVoterListActivity::class.java
                                            )
                                        )
                                    } else {
                                        showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_location_using_working_roll_filter_in_settings_menu))
                                    }
                                } else {
                                    if (securedSharedPreferenceWrapper.getString(
                                            ApiConstants.DPO_WORKING_ROLL_WARD,
                                            ""
                                        ).isNotEmpty()
                                    ) {
                                        startActivity(
                                            Intent(
                                                objHomeActivity,
                                                WardRollVoterListActivity::class.java
                                            )
                                        )
                                    } else {
                                        showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                                    }
                                }
                            }
                        }.show()
                    }
                    else {

                        if (provinceName == "NATIONAL CAPITAL DISTRICT") {
                            if (securedSharedPreferenceWrapper.getString(
                                    ApiConstants.DPO_WORKING_ROLL_LOCATION,
                                    ""
                                ).isNotEmpty()
                            ) {
                                startActivity(
                                    Intent(
                                        objHomeActivity,
                                        WardRollVoterListActivity::class.java
                                    )
                                )
                            } else {
                                showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_location_using_working_roll_filter_in_settings_menu))
                            }
                        } else {
                            if (securedSharedPreferenceWrapper.getString(
                                    ApiConstants.DPO_WORKING_ROLL_WARD,
                                    ""
                                ).isNotEmpty()
                            ) {
                                startActivity(
                                    Intent(
                                        objHomeActivity,
                                        WardRollVoterListActivity::class.java
                                    )
                                )
                            } else {
                                showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                            }
                        }
                    }
                }
            }

            getString(R.string.working_roll_pngec) -> {
                val intent = Intent(this, WardRollVoterListActivity::class.java)
                /*if (provinceName == "NATIONAL CAPITAL DISTRICT") {
                    intent.putExtra(ApiConstants.FILTER_TYPE,ApiConstants.PNGEC_GEO_STRUCTURE)
                    startActivity(intent)
                    if (securedSharedPreferenceWrapper.getString(
                            ApiConstants.DPO_WORKING_ROLL_LOCATION,
                            ""
                        ).isNotEmpty()
                    ){
                        intent.putExtra(ApiConstants.FILTER_TYPE,ApiConstants.PNGEC_GEO_STRUCTURE)
                        startActivity(intent)
                    }
                    else
                        showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_location_using_working_roll_filter_in_settings_menu))
                } else {
                    if (securedSharedPreferenceWrapper.getString(
                            ApiConstants.DPO_WORKING_ROLL_WARD,
                            ""
                        ).isNotEmpty()
                    ){
                        intent.putExtra(ApiConstants.FILTER_TYPE,ApiConstants.PNGEC_GEO_STRUCTURE)
                        startActivity(intent)
                    }
                    else
                        showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                }*/
                if (securedSharedPreferenceWrapper.getString(
                        ApiConstants.DPO_WORKING_ROLL_WARD,
                        ""
                    ).isNotEmpty()
                ){
                    intent.putExtra(ApiConstants.FILTER_TYPE,ApiConstants.PNGEC_GEO_STRUCTURE)
                    intent.putExtra("CanEdit","NO")
                    launch(Dispatchers.Main) {
                        val hasIssues = withContext(Dispatchers.IO) {
                            val res = validateRollAndSync()
                            if (!res.isNullOrEmpty() || SyncReportGenerator.getWardVotersMissingGenderOrDob(this@HomeActivity, ApiConstants.PNGEC_GEO_STRUCTURE).isNotEmpty()) true
                            else {
                                val wc = SyncReportGenerator.resolveWardContext(this@HomeActivity, ApiConstants.PNGEC_GEO_STRUCTURE)
                                (dataBaseInstance.votersListDao().all ?: emptyList()).any { v ->
                                    val inWard = wc.wardId <= 0 || v.wardId == wc.wardId || v.mkaWardId == wc.wardId
                                    val missingClan = (v.clanId == null || v.clanId == 0) && CommonMethods.getVoterDetails(v.clanName).isBlank()
                                    val missingGender = CommonMethods.getVoterDetails(v.gender).trim().lowercase() !in listOf("m", "f", "male", "female")
                                    inWard && (missingClan || missingGender || isNullOrInvalidDobHome(v.dob))
                                }
                            }
                        }
                        if (hasIssues) {
                            alert(getString(R.string.gender_clan_null_message)) { okButton { startActivity(intent) } }.show()
                        } else {
                            startActivity(intent)
                        }
                    }
                }
                else
                    showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
            }

            getString(R.string.working_roll_mka) -> {
                val currentProvince = provinceName?.uppercase() ?: ""
                val currentRole = securedSharedPreferenceWrapper.getString(ApiConstants.ROLE, "")
                if (currentRole != ApiConstants.ROLE_MKA && !currentProvince.contains("NATIONAL CAPITAL") && !currentProvince.contains("NCD")) {
                    alert {
                        title = getString(R.string.app_name)
                        message = "Working Roll MKA is only applicable for Motu-Koitabu Assembly (National Capital District). Please use Working Roll PNGEC."
                        okButton { it.dismiss() }
                    }.show()
                } else if (securedSharedPreferenceWrapper.getString(
                        ApiConstants.DPO_WORKING_ROLL_WARD,
                        ""
                    ).isNotEmpty() || securedSharedPreferenceWrapper.getString(
                        ApiConstants.DPO_WORKING_ROLL_MKA_WARD,
                        ""
                    ).isNotEmpty()
                ){
                    val intent = Intent(this, WardRollVoterListActivity::class.java)
                    intent.putExtra(ApiConstants.FILTER_TYPE,ApiConstants.MKA_GEO_STRUCTURE)
                    launch(Dispatchers.Main) {
                        val hasIssues = withContext(Dispatchers.IO) {
                            val res = validateRollAndSync()
                            if (!res.isNullOrEmpty() || SyncReportGenerator.getWardVotersMissingGenderOrDob(this@HomeActivity, ApiConstants.MKA_GEO_STRUCTURE).isNotEmpty()) true
                            else {
                                val wc = SyncReportGenerator.resolveWardContext(this@HomeActivity, ApiConstants.MKA_GEO_STRUCTURE)
                                (dataBaseInstance.votersListDao().all ?: emptyList()).any { v ->
                                    val inWard = wc.wardId <= 0 || v.wardId == wc.wardId || v.mkaWardId == wc.wardId
                                    val missingClan = (v.clanId == null || v.clanId == 0) && CommonMethods.getVoterDetails(v.clanName).isBlank()
                                    val missingGender = CommonMethods.getVoterDetails(v.gender).trim().lowercase() !in listOf("m", "f", "male", "female")
                                    inWard && (missingClan || missingGender || isNullOrInvalidDobHome(v.dob))
                                }
                            }
                        }
                        if (hasIssues) {
                            alert(getString(R.string.gender_clan_null_message)) { okButton { startActivity(intent) } }.show()
                        } else {
                            startActivity(intent)
                        }
                    }
                }
                else
                    showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
            }

            getString(R.string.roll_look_up) -> {
                startActivity(Intent(this, RollLookUpActivity::class.java))
            }

            getString(R.string.new_enrolment) -> {
                launch(Dispatchers.Main) {
                    val effectiveFilterType = if (securedSharedPreferenceWrapper.getString(
                            ApiConstants.ROLE, ""
                        ) == ApiConstants.ROLE_MKA || (loggedInDPOUserData.mkaDistrict?.toIntOrNull() ?: 0) > 0
                    ) ApiConstants.MKA_GEO_STRUCTURE else ApiConstants.PNGEC_GEO_STRUCTURE
                    val hasIssues = withContext(Dispatchers.IO) {
                        val result = validateRollAndSync()
                        if (!result.isNullOrEmpty() || SyncReportGenerator.getWardVotersMissingGenderOrDob(this@HomeActivity, effectiveFilterType).isNotEmpty()) {
                            true
                        } else {
                            val wc = SyncReportGenerator.resolveWardContext(this@HomeActivity, effectiveFilterType)
                            val allVoters = dataBaseInstance.votersListDao().all ?: emptyList()
                            allVoters.any { v ->
                                val inWard = wc.wardId <= 0 || v.wardId == wc.wardId || v.mkaWardId == wc.wardId
                                val missingClan = (v.clanId == null || v.clanId == 0) && CommonMethods.getVoterDetails(v.clanName).isBlank()
                                val missingGender = CommonMethods.getVoterDetails(v.gender).trim().lowercase() !in listOf("m", "f", "male", "female")
                                inWard && (missingClan || missingGender || isNullOrInvalidDobHome(v.dob))
                            }
                        }
                    }
                    val proceedNewEnrolment = {
                        if (securedSharedPreferenceWrapper.getString(ApiConstants.ROLE, "") == ApiConstants.ROLE_DPO) {
                            if (provinceName == "NATIONAL CAPITAL DISTRICT") {
                                if (securedSharedPreferenceWrapper.getString(ApiConstants.DPO_WORKING_ROLL_LOCATION, "").isNotEmpty())
                                    startActivity(Intent(this@HomeActivity, NewRegWardSelectionActivity::class.java))
                                else
                                    showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_location_using_working_roll_filter_in_settings_menu))
                            } else {
                                if (securedSharedPreferenceWrapper.getString(ApiConstants.DPO_WORKING_ROLL_WARD, "").isNotEmpty())
                                    startActivity(Intent(this@HomeActivity, NewRegWardSelectionActivity::class.java))
                                else
                                    showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                            }
                        } else {
                            if (securedSharedPreferenceWrapper.getString(ApiConstants.DPO_WORKING_ROLL_WARD, "").isNotEmpty())
                                startActivity(Intent(this@HomeActivity, NewRegWardSelectionActivity::class.java))
                            else
                                showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                        }
                    }
                    if (hasIssues) {
                        alert(getString(R.string.gender_clan_null_message)) {
                            okButton { proceedNewEnrolment() }
                        }.show()
                    } else {
                        proceedNewEnrolment()
                    }
                }
            }

            getString(R.string.transfer_in_enrolment) -> {
                if(securedSharedPreferenceWrapper.getString(ApiConstants.ROLE,"") == ApiConstants.ROLE_DPO){
                    if (provinceName == "NATIONAL CAPITAL DISTRICT") {
                        if (securedSharedPreferenceWrapper.getString(
                                ApiConstants.DPO_WORKING_ROLL_LOCATION,
                                ""
                            )
                                .isNotEmpty()
                        )
                            startActivity(Intent(this, TransferInActivity::class.java))
                        else
                            showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_location_using_working_roll_filter_in_settings_menu))
                    } else {
                        if (securedSharedPreferenceWrapper.getString(
                                ApiConstants.DPO_WORKING_ROLL_WARD,
                                ""
                            )
                                .isNotEmpty()
                        )
                            startActivity(Intent(this, TransferInActivity::class.java))
                        else
                            showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                    }
                }else{
                    if (securedSharedPreferenceWrapper.getString(
                            ApiConstants.DPO_WORKING_ROLL_WARD,
                            ""
                        )
                            .isNotEmpty()
                    )
                        startActivity(Intent(this, TransferInActivity::class.java))
                    else
                        showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                }
            }

            getString(R.string.provisional_enrolment) -> {
                if(securedSharedPreferenceWrapper.getString(ApiConstants.ROLE,"") == ApiConstants.ROLE_DPO){
                    if (provinceName == "NATIONAL CAPITAL DISTRICT") {
                        if (securedSharedPreferenceWrapper.getString(
                                ApiConstants.DPO_WORKING_ROLL_LOCATION,
                                ""
                            )
                                .isNotEmpty()
                        )
                            startActivity(Intent(this, ProvisionalRegWardSelectionActivity::class.java))
                        else
                            showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_location_using_working_roll_filter_in_settings_menu))
                    } else {
                        if (securedSharedPreferenceWrapper.getString(
                                ApiConstants.DPO_WORKING_ROLL_WARD,
                                ""
                            )
                                .isNotEmpty()
                        )
                            startActivity(Intent(this, ProvisionalRegWardSelectionActivity::class.java))
                        else
                            showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                    }
                }else{
                    if (securedSharedPreferenceWrapper.getString(
                            ApiConstants.DPO_WORKING_ROLL_WARD,
                            ""
                        )
                            .isNotEmpty()
                    )
                        startActivity(Intent(this, ProvisionalRegWardSelectionActivity::class.java))
                    else
                        showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                }

            }

            getString(R.string.sync) -> {

                launch(Dispatchers.Main) {
                    val validation = withContext(Dispatchers.IO) {
                        val clanGenderNull = validateRollAndSync()
                        val missingGenderOrDob = SyncReportGenerator.getWardVotersMissingGenderOrDob(
                            this@HomeActivity,
                            ApiConstants.PNGEC_GEO_STRUCTURE
                        )
                        Pair(clanGenderNull, missingGenderOrDob)
                    }

                    val result = validation.first
                    val missingGenderOrDob = validation.second

                    if (missingGenderOrDob.isNotEmpty()) {
                        alert(
                            "${missingGenderOrDob.size} voter record(s) in the selected ward are missing Gender or Date of Birth.\n\n" +
                                "Both Gender and Date of Birth are required for voting. Please update those records in Working Roll before syncing."
                        ) {
                            title = "Gender / Date of Birth Required"
                            okButton { }
                        }.show()
                    } else if (!result.isNullOrEmpty()) {
                        alert(getString(R.string.gender_clan_null_message_sync)) {
                            okButton {
                            }
                        }.show()
                    } else {
                        if (provinceName == "NATIONAL CAPITAL DISTRICT") {
                            if (securedSharedPreferenceWrapper.getString(
                                    ApiConstants.DPO_WORKING_ROLL_LOCATION,
                                    ""
                                )
                                    .isNotEmpty()
                            )
                                showSyncAndSettingsPasswordOption(
                                    true,
                                    ApiConstants.PNGEC_GEO_STRUCTURE
                                )
                            else
                                showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_location_using_working_roll_filter_in_settings_menu))
                        } else {
                            if (securedSharedPreferenceWrapper.getString(
                                    ApiConstants.DPO_WORKING_ROLL_WARD,
                                    ""
                                )
                                    .isNotEmpty()
                            )
                                showSyncAndSettingsPasswordOption(
                                    true,
                                    ApiConstants.PNGEC_GEO_STRUCTURE
                                )
                            else
                                showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                        }
                    }
                }
            }

            getString(R.string.sync_pngec) -> {
                /*if (provinceName == "NATIONAL CAPITAL DISTRICT") {
                    if (securedSharedPreferenceWrapper.getString(
                            ApiConstants.DPO_WORKING_ROLL_LOCATION,
                            ""
                        )
                            .isNotEmpty()
                    )
                        showSyncAndSettingsPasswordOption(true, ApiConstants.PNGEC_GEO_STRUCTURE)
                    else
                        showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_location_using_working_roll_filter_in_settings_menu))
                } else {
                    if (securedSharedPreferenceWrapper.getString(
                            ApiConstants.DPO_WORKING_ROLL_WARD,
                            ""
                        )
                            .isNotEmpty()
                    )
                        showSyncAndSettingsPasswordOption(true, ApiConstants.PNGEC_GEO_STRUCTURE)
                    else
                        showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                }*/
                if (securedSharedPreferenceWrapper.getString(
                        ApiConstants.DPO_WORKING_ROLL_WARD,
                        ""
                    )
                        .isNotEmpty()
                )
                    showSyncAndSettingsPasswordOption(true, ApiConstants.PNGEC_GEO_STRUCTURE)
                else
                    showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
            }

            getString(R.string.sync_mka) -> {
                /*if (provinceName == "NATIONAL CAPITAL DISTRICT") {
                    if (securedSharedPreferenceWrapper.getString(
                            ApiConstants.DPO_WORKING_ROLL_MKA_LOCATION,
                            ""
                        )
                            .isNotEmpty()
                    )
                        showSyncAndSettingsPasswordOption(true, ApiConstants.MKA_GEO_STRUCTURE)
                    else
                        showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_location_using_working_roll_filter_in_settings_menu))
                } else {
                    if (securedSharedPreferenceWrapper.getString(
                            ApiConstants.DPO_WORKING_ROLL_MKA_WARD,
                            ""
                        )
                            .isNotEmpty()
                    )
                        showSyncAndSettingsPasswordOption(true, ApiConstants.MKA_GEO_STRUCTURE)
                    else
                        showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
                }*/
                if (securedSharedPreferenceWrapper.getString(
                        ApiConstants.DPO_WORKING_ROLL_MKA_WARD,
                        ""
                    )
                        .isNotEmpty()
                )
                    showSyncAndSettingsPasswordOption(true, ApiConstants.MKA_GEO_STRUCTURE)
                else
                    showSelectWorkingRollFilterAlert(getString(R.string.please_set_the_ward_using_working_roll_filter_in_settings_menu))
            }

            getString(R.string.settings) -> {
                showSyncAndSettingsPasswordOption(false, ApiConstants.PNGEC_GEO_STRUCTURE)
            }

            getString(R.string.sign_out) -> {
//                checkVotersToSync()
                alert("Are you sure you want to logout or stay connected offline?") {
                    okButton {
                        checkNetWorkAndCallLogoutAPI()
                    }
                    cancelButton {

                    }
                }.show()
            }
        }

    }

    private fun showSelectWorkingRollFilterAlert(message: String) {
        alert(message) {
            okButton {
            }
        }.show()
    }


    private var mSyncAndSettingsAlertDialog: AlertDialog? = null
    private var bindingSyncSettingsPassword: DialogSyncSettingsPasswordBinding? = null

    private fun showSyncAndSettingsPasswordOption(isSync: Boolean, filterType: String) {

        val builder = AlertDialog.Builder(this)
        bindingSyncSettingsPassword = DataBindingUtil.inflate(
            LayoutInflater.from(this),
            R.layout.dialog_sync_settings_password, null, false
        ) as DialogSyncSettingsPasswordBinding
        builder.setView(bindingSyncSettingsPassword?.root)
        mSyncAndSettingsAlertDialog = builder.create()

        if (isSync) {
            bindingSyncSettingsPassword?.tvHeaderMessage?.text =
                getString(R.string.password_to_access_sync)
        } else {
            bindingSyncSettingsPassword?.tvHeaderMessage?.text =
                getString(R.string.password_to_access_settings)
        }

        bindingSyncSettingsPassword?.btnSubmit?.setOnClickListener {
            val password = bindingSyncSettingsPassword?.etPassword?.text.toString().trim()
            if (isValidPassword(password, isSync)) {
                mSyncAndSettingsAlertDialog!!.dismiss()
                if (isSync)
                    navigateToSyncScreen(filterType)
                else
                    navigateToSettingsScreen()
            } else {
                showValidationMessage(getString(R.string.error_please_enter_valid_password))
            }
        }

        bindingSyncSettingsPassword?.btnCancel?.setOnClickListener {
            mSyncAndSettingsAlertDialog!!.dismiss()
        }

        mSyncAndSettingsAlertDialog?.show()
    }

    private fun isValidPassword(password: String, isSync: Boolean): Boolean {
        return if (password.isEmpty())
            false
        else if (isSync && password == securedSharedPreferenceWrapper.getString(
                ApiConstants.DC_PASSWORD,
                ApiConstants.DC_PASSWORD_DEFAULT
            )
        )
            true
        else !(isSync || password != securedSharedPreferenceWrapper.getString(
            ApiConstants.DC_PASSWORD,
            ApiConstants.DC_PASSWORD_DEFAULT
        ))

    }



    private fun navigateToSettingsScreen() {
        val intent = Intent(this, SettingsActivity::class.java)
        startActivity(intent)
    }

    private fun navigateToSyncScreen(filterType: String) {
        val intent = Intent(this, SyncScheduleActivity::class.java)
        intent.putExtra(ApiConstants.FILTER_TYPE, filterType)
        startActivity(intent)
    }

    private fun showValidationMessage(message: String) {
        alert(message) {
            okButton { }
        }.show()
    }
    private fun checkVotersToSync() {
        launch(Dispatchers.Main) {
            val result: List<VotersList>? = withContext(Dispatchers.IO) {
                getVotersListToSync()
            }
            proceedToLogoutFlow(result)
        }
    }

    private fun getVotersListToSync(): List<VotersList>? {
        return dataBaseInstance.votersListDao().getDPOWiseUpdatedVotersListToSync(
            securedSharedPreferenceWrapper.getString(
                ApiConstants.DPO_NAME,
                ""
            )
        )
    }

    private fun proceedToLogoutFlow(result: List<VotersList>?) {

        if (result!!.isEmpty()) {

            alert("Are you sure you want to logout or stay connected offline?") {
                okButton {
                    checkNetWorkAndCallLogoutAPI()
                }
                cancelButton {

                }
            }.show()

        } else {
            alert("The voters which are updated yet to sync with server. Please sync the data with server before you logout!") {
                okButton {
                }
            }.show()
        }

    }

    private fun checkNetWorkAndCallLogoutAPI() {
        if (CommonMethods.checkInternetConnection(this)) {
            CommonMethods.showProgress(this)

            val logoutObject = JsonObject()
            logoutObject.addProperty(
                "UserId", securedSharedPreferenceWrapper.getString(ApiConstants.UserId, "")
            )
            homeViewModel?.callLogoutAPI(
                this,
                logoutObject
            )
        } else {
            stopAnyRunningService()
        }
    }

    private fun addObservers() {

        homeViewModel?.logoutResponse?.observe(this) {
            if (it != null && it.status!!) {
                stopAnyRunningService()
            } else {
                CommonMethods.hideProgress()
                alert(it.message ?: "") {
                    okButton { }
                }.show()
            }
        }

        NetworkStatusMonitor.isOnline.observe(this) { online ->
            val previous = lastOnlineState
            lastOnlineState = online
            updateNetworkUI(online)
            if (previous != null && previous != online) {
                val msg = if (online) {
                    "Connection restored: Online"
                } else {
                    "Connection lost: Working Offline"
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }

        BackgroundJobTracker.unreadCount.observe(this) { count ->
            if (count > 0) {
                binding?.tvNotificationBadge?.visibility = View.VISIBLE
                binding?.tvNotificationBadge?.text = if (count > 99) "99+" else count.toString()
            } else {
                binding?.tvNotificationBadge?.visibility = View.GONE
            }
        }
    }

    private fun setupHeaderStatusAndNotifications() {
        binding?.rlNotificationBell?.setOnClickListener {
            showBackgroundJobsAndReportsDialog()
        }
        binding?.tvNetworkStatus?.setOnClickListener {
            val online = NetworkStatusMonitor.checkCurrentlyOnline(this)
            val msg = if (online) {
                "Device is ONLINE. Data and photos can sync to the server."
            } else {
                "Device is OFFLINE. Offline enrolment & national roll lookup continue working."
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateNetworkUI(online: Boolean) {
        if (online) {
            binding?.tvNetworkStatus?.text = "ONLINE"
            binding?.tvNetworkStatus?.setBackgroundColor(android.graphics.Color.parseColor("#2E7D32"))
        } else {
            binding?.tvNetworkStatus?.text = "OFFLINE"
            binding?.tvNetworkStatus?.setBackgroundColor(android.graphics.Color.parseColor("#C62828"))
        }
        if (baseFooterText.isNotEmpty()) {
            val stateLabel = if (online) "ONLINE" else "OFFLINE"
            binding?.tvBottomData?.text = "$baseFooterText | $stateLabel"
        }
    }

    private fun showBackgroundJobsAndReportsDialog() {
        BackgroundJobTracker.markAllRead(this)
        launch(Dispatchers.Main) {
            val stats = withContext(Dispatchers.IO) {
                val dao = dataBaseInstance.votersListDao()
                val pendingData = dao.updatedDataOnlyVotersList?.size ?: 0
                val pendingImages = dao.updatedImageOnlyVotersList?.size ?: 0
                val todayEntries = DailySyncReportHelper.getTodayEntries(this@HomeActivity)
                Triple(pendingData, pendingImages, todayEntries.size)
            }
            val pendingData = stats.first
            val pendingImages = stats.second
            val syncedTodayCount = stats.third
            val downloadState = BackgroundJobTracker.downloadProgress.value
            val syncState = BackgroundJobTracker.syncProgress.value
            val events = BackgroundJobTracker.getEvents(this@HomeActivity)
            val lastReportPath = BackgroundJobTracker.getLastSyncReportPath(this@HomeActivity)
            val online = NetworkStatusMonitor.checkCurrentlyOnline(this@HomeActivity)

            val dp = resources.displayMetrics.density
            fun toPx(v: Int): Int = (v * dp).toInt()

            val container = LinearLayout(this@HomeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(toPx(16), toPx(12), toPx(16), toPx(8))
            }

            val summaryBg = GradientDrawable().apply {
                setColor(Color.parseColor("#F1F5F9"))
                cornerRadius = 10f * dp
                setStroke(1, Color.parseColor("#CBD5E1"))
            }
            val summaryBox = LinearLayout(this@HomeActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = summaryBg
                setPadding(toPx(12), toPx(10), toPx(12), toPx(10))
            }
            summaryBox.addView(TextView(this@HomeActivity).apply {
                text = if (online) "Connection: ONLINE (Ready for scheduled sync)" else "Connection: OFFLINE (Saved locally)"
                setTextColor(if (online) Color.parseColor("#1B5E20") else Color.parseColor("#B71C1C"))
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            summaryBox.addView(TextView(this@HomeActivity).apply {
                text = "Waiting to Upload: $pendingData voter record(s), $pendingImages photo(s)"
                setTextColor(Color.parseColor("#1E293B"))
                textSize = 12.5f
                setPadding(0, toPx(4), 0, 0)
            })
            summaryBox.addView(TextView(this@HomeActivity).apply {
                text = "Synced Today: $syncedTodayCount voter(s) recorded in Daily Report"
                setTextColor(Color.parseColor("#334155"))
                textSize = 12f
                setPadding(0, toPx(2), 0, 0)
            })
            if (downloadState != null && downloadState.isRunning) {
                summaryBox.addView(TextView(this@HomeActivity).apply {
                    text = "Active Download: ${downloadState.progressPercent}% - ${downloadState.message}"
                    setTextColor(Color.parseColor("#0D47A1"))
                    textSize = 12f
                    setPadding(0, toPx(4), 0, 0)
                })
            }
            if (syncState != null && syncState.isRunning) {
                summaryBox.addView(TextView(this@HomeActivity).apply {
                    text = "Active Sync: ${syncState.statusText}"
                    setTextColor(Color.parseColor("#0D47A1"))
                    textSize = 12f
                    setPadding(0, toPx(4), 0, 0)
                })
            }
            container.addView(summaryBox)

            val historyListContainer = LinearLayout(this@HomeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, toPx(10), 0, toPx(6))
            }

            fun renderEvents(currentEvents: List<BackgroundJobTracker.JobEvent>) {
                historyListContainer.removeAllViews()
                historyListContainer.addView(TextView(this@HomeActivity).apply {
                    text = "Recent Updates"
                    setTextColor(Color.parseColor("#0F172A"))
                    textSize = 13f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(0, 0, 0, toPx(6))
                })

                if (currentEvents.isEmpty()) {
                    historyListContainer.addView(TextView(this@HomeActivity).apply {
                        text = "No new notifications."
                        setTextColor(Color.parseColor("#64748B"))
                        textSize = 12.5f
                        setPadding(0, toPx(4), 0, toPx(4))
                    })
                    return
                }

                for (ev in currentEvents.take(8)) {
                    val accentColor = when (ev.status) {
                        "SUCCESS" -> "#1B5E20"
                        "WARNING" -> "#E65100"
                        "FAILED" -> "#B71C1C"
                        else -> "#0D47A1"
                    }
                    val cardBg = GradientDrawable().apply {
                        setColor(Color.WHITE)
                        cornerRadius = 8f * dp
                        setStroke(1, Color.parseColor("#E2E8F0"))
                    }
                    val card = LinearLayout(this@HomeActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        background = cardBg
                        setPadding(toPx(10), toPx(8), toPx(10), toPx(8))
                        val lp = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                        lp.bottomMargin = toPx(6)
                        layoutParams = lp
                    }

                    val titlePrefix = when (ev.status) {
                        "SUCCESS" -> "Done"
                        "WARNING" -> "Pending"
                        "FAILED" -> "Failed"
                        else -> "Running"
                    }
                    card.addView(TextView(this@HomeActivity).apply {
                        text = "$titlePrefix • ${ev.title}"
                        setTextColor(Color.parseColor(accentColor))
                        textSize = 12.5f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                    })
                    card.addView(TextView(this@HomeActivity).apply {
                        text = ev.timestamp
                        setTextColor(Color.parseColor("#64748B"))
                        textSize = 10.5f
                        setPadding(0, toPx(1), 0, toPx(3))
                    })
                    card.addView(TextView(this@HomeActivity).apply {
                        text = ev.detail
                        setTextColor(Color.parseColor("#334155"))
                        textSize = 12f
                    })
                    if (ev.reportPath.isNotEmpty() && File(ev.reportPath).exists()) {
                        card.addView(TextView(this@HomeActivity).apply {
                            text = "Tap to open PDF report"
                            setTextColor(Color.parseColor("#0D47A1"))
                            textSize = 11f
                            setTypeface(typeface, android.graphics.Typeface.BOLD)
                            setPadding(0, toPx(4), 0, 0)
                        })
                        card.setOnClickListener {
                            openSyncReportFile(ev.reportPath)
                        }
                    }
                    historyListContainer.addView(card)
                }
            }

            renderEvents(events)
            container.addView(historyListContainer)

            val scrollView = ScrollView(this@HomeActivity).apply {
                addView(container)
            }

            val rootWrapper = LinearLayout(this@HomeActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    scrollView,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        0,
                        1f
                    )
                )
            }

            val actionsRow = LinearLayout(this@HomeActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(toPx(16), toPx(4), toPx(16), toPx(6))
            }

            val dialog = AlertDialog.Builder(this@HomeActivity)
                .setTitle("Sync Status & Daily Report")
                .setView(rootWrapper)
                .setNegativeButton("Close") { d, _ -> d.dismiss() }
                .create()

            if (syncedTodayCount > 0 || (lastReportPath.isNotEmpty() && File(lastReportPath).exists())) {
                val reportBtn = Button(this@HomeActivity).apply {
                    text = if (syncedTodayCount > 0) "Today's Report ($syncedTodayCount)" else "Open Last Report"
                    textSize = 11.5f
                    isAllCaps = false
                    setOnClickListener {
                        if (syncedTodayCount > 0) {
                            CommonMethods.showProgress(this@HomeActivity)
                            launch(Dispatchers.Main) {
                                try {
                                    val pdfPath = withContext(Dispatchers.IO) {
                                        DailySyncReportHelper.generateConsolidatedDailyPdf(this@HomeActivity)
                                    }
                                    CommonMethods.hideProgress()
                                    dialog.dismiss()
                                    if (pdfPath.isNotEmpty() && File(pdfPath).exists()) {
                                        openSyncReportFile(pdfPath)
                                    } else if (lastReportPath.isNotEmpty() && File(lastReportPath).exists()) {
                                        openSyncReportFile(lastReportPath)
                                    } else {
                                        AlertDialog.Builder(this@HomeActivity)
                                            .setTitle("Today's Report")
                                            .setMessage("No sync report file could be generated or found yet today.")
                                            .setPositiveButton("OK", null)
                                            .show()
                                    }
                                } catch (e: Exception) {
                                    CommonMethods.hideProgress()
                                    dialog.dismiss()
                                    if (lastReportPath.isNotEmpty() && File(lastReportPath).exists()) {
                                        openSyncReportFile(lastReportPath)
                                    } else {
                                        AlertDialog.Builder(this@HomeActivity)
                                            .setTitle("Today's Report Error")
                                            .setMessage("Unable to generate report: ${e.localizedMessage ?: "Unknown error"}")
                                            .setPositiveButton("OK", null)
                                            .show()
                                    }
                                }
                            }
                        } else {
                            dialog.dismiss()
                            openSyncReportFile(lastReportPath)
                        }
                    }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = toPx(4)
                    }
                }
                actionsRow.addView(reportBtn)
            }

            if (pendingData > 0 || pendingImages > 0) {
                val syncNowBtn = Button(this@HomeActivity).apply {
                    text = "Go to Sync"
                    textSize = 11.5f
                    isAllCaps = false
                    setOnClickListener {
                        dialog.dismiss()
                        showSyncAndSettingsPasswordOption(true, ApiConstants.PNGEC_GEO_STRUCTURE)
                    }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = toPx(4)
                    }
                }
                actionsRow.addView(syncNowBtn)
            }

            if (events.isNotEmpty()) {
                val clearBtn = Button(this@HomeActivity).apply {
                    text = "Clear Log"
                    textSize = 11.5f
                    isAllCaps = false
                    setOnClickListener {
                        BackgroundJobTracker.clearEvents(this@HomeActivity)
                        renderEvents(emptyList())
                        visibility = View.GONE
                        Toast.makeText(this@HomeActivity, "Notification list cleared.", Toast.LENGTH_SHORT).show()
                    }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                actionsRow.addView(clearBtn)
            }

            if (actionsRow.childCount > 0) {
                rootWrapper.addView(actionsRow)
            }

            dialog.show()
        }
    }

    private fun openSyncReportFile(path: String) {
        try {
            val file = File(path)
            if (!file.exists()) {
                Toast.makeText(this, "Sync report file not found.", Toast.LENGTH_SHORT).show()
                return
            }
            val uri = FileProvider.getUriForFile(
                this,
                "${BuildConfig.APPLICATION_ID}.fileProvider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/pdf")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Open Sync Summary Report"))
        } catch (e: Exception) {
            AlertDialog.Builder(this)
                .setTitle("Unable to Open PDF")
                .setMessage("Could not open PDF (${e.localizedMessage ?: "No PDF viewer"}).\n\nSaved at:\n$path")
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun stopAnyRunningService() {
        if (isMyServiceRunning(DownloadNewVotersSyncService::class.java)) {
            securedSharedPreferenceWrapper.putInt(ApiConstants.LOCATION_PAGE_NO, 1)
            val intent = Intent(ApiConstants.STOP_SERVICE)
            sendBroadcast(intent)
        }
        Handler(mainLooper).postDelayed({
            navigateToLogin()
        }, 1000)
    }

    private fun isMyServiceRunning(serviceClass: Class<*>): Boolean {
        val manager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        for (service in manager.getRunningServices(Int.MAX_VALUE)) {
            if (serviceClass.name == service.service.className) {
                return true
            }
        }
        return false
    }

    private fun navigateToLogin() {
        securedSharedPreferenceWrapper.putInt(
            ApiConstants.PRELIMINARY_ROLL_LLG_ID,
            0
        )
        securedSharedPreferenceWrapper.putInt(
            ApiConstants.PRELIMINARY_ROLL_WARD_ID,
            0
        )
        securedSharedPreferenceWrapper.putInt(
            ApiConstants.PRELIMINARY_ROLL_LOCATION_ID,
            0
        )

        securedSharedPreferenceWrapper.putString(
            ApiConstants.PRELIMINARY_ROLL_LLG_NAME,
            ""
        )
        securedSharedPreferenceWrapper.putString(
            ApiConstants.PRELIMINARY_ROLL_WARD_NAME,
            ""
        )
        securedSharedPreferenceWrapper.putString(
            ApiConstants.PRELIMINARY_ROLL_LOCATION_NAME,
            ""
        )
        CommonMethods.hideProgress()
        startActivity(Intent(this, LoginActivity::class.java))
        finishAffinity()
    }

    private fun validateRollAndSync(): List<VotersList>? {
        loggedInDPOUserData = securedSharedPreferenceWrapper.getObject(
            ApiConstants.DPO_LOGGED_IN_USER_DATA,
            DPOUserData::class.java
        )

        if (securedSharedPreferenceWrapper.getString(
                ApiConstants.ROLE,
                ""
            ) == ApiConstants.ROLE_MKA
        ) {
            return dataBaseInstance.votersListDao()
                .getMkaWardRollWardFilteredVotersListIsClanGenderNull(
                    loggedInDPOUserData.region.toInt(),
                    loggedInDPOUserData.province.toInt(),
                    loggedInDPOUserData.district.toInt(),
                    securedSharedPreferenceWrapper.getInt(
                        ApiConstants.DPO_WORKING_ROLL_LLG_ID,
                        0
                    ),
                    securedSharedPreferenceWrapper.getInt(
                        ApiConstants.DPO_WORKING_ROLL_MKA_WARD_ID,
                        0
                    )
                )
        } else {
            var provinceName =
                securedSharedPreferenceWrapper.getString(ApiConstants.DPO_GEO_PROVINCE, "")

            if (provinceName == "NATIONAL CAPITAL DISTRICT") {
                return dataBaseInstance.votersListDao()
                    .getLocationRollLocationFilteredVotersListIsClanGenderNull(
                        loggedInDPOUserData.region.toInt(),
                        loggedInDPOUserData.province.toInt(),
                        loggedInDPOUserData.district.toInt(),
                        securedSharedPreferenceWrapper.getInt(
                            ApiConstants.DPO_WORKING_ROLL_LLG_ID,
                            0
                        ),
                        securedSharedPreferenceWrapper.getInt(
                            ApiConstants.DPO_WORKING_ROLL_WARD_ID,
                            0
                        ),
                        securedSharedPreferenceWrapper.getInt(
                            ApiConstants.DPO_WORKING_ROLL_LOCATION_ID,
                            0
                        )
                    )
            } else {
                return dataBaseInstance.votersListDao()
                    .getWardRollWardFilteredVotersListIsClanGenderNull(
                        loggedInDPOUserData.region.toInt(),
                        loggedInDPOUserData.province.toInt(),
                        loggedInDPOUserData.district.toInt(),
                        securedSharedPreferenceWrapper.getInt(
                            ApiConstants.DPO_WORKING_ROLL_LLG_ID,
                            0
                        ),
                        securedSharedPreferenceWrapper.getInt(
                            ApiConstants.DPO_WORKING_ROLL_WARD_ID,
                            0
                        )
                    )
            }
        }
    }
}
