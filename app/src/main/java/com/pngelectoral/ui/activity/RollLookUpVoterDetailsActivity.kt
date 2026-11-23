package com.pngelectoral.ui.activity

import ApiConstants
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.InputType
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.ViewModelProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.pngelectoral.R
import com.pngelectoral.base.BaseActivity
import com.pngelectoral.data.db.AppDatabase
import com.pngelectoral.data.db.DatabaseClient
import com.pngelectoral.databinding.ActivityRollLookUpVoterDetailsBinding
import com.pngelectoral.ui.model.*
import com.pngelectoral.ui.viewModel.VoterDetailsViewModel
import com.pngelectoral.utility.CommonMethods
import com.pngelectoral.utility.CommonMethods.getDisplayDate
import com.pngelectoral.utility.CommonMethods.getDisplayDateAndTime
import com.pngelectoral.utility.CommonMethods.getVoterDetails
import kotlinx.coroutines.*
import kotlin.coroutines.CoroutineContext

class RollLookUpVoterDetailsActivity : BaseActivity(), CoroutineScope {

    private var binding: ActivityRollLookUpVoterDetailsBinding? = null
    private var voterDetailsViewModel: VoterDetailsViewModel? = null
    var voterDetailsResponse: VotersList = VotersList()
    var loggedInDPOUserData: DPOUserData? = null
    lateinit var dataBaseInstance: AppDatabase
    var wardName = ""
    var duplicateId: Long = 0

    override val coroutineContext: CoroutineContext
        get() = Dispatchers.Main + job

    private lateinit var job: Job

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = DataBindingUtil.setContentView(
            this,
            R.layout.activity_roll_look_up_voter_details
        )
        voterDetailsViewModel =
            ViewModelProvider(this).get(VoterDetailsViewModel::class.java)
        binding?.voterDetailsViewModel = voterDetailsViewModel

        job = Job()

        try {
            dataBaseInstance = DatabaseClient.getInstance(this).appDatabase

            loggedInDPOUserData = securedSharedPreferenceWrapper.getObject(
                ApiConstants.DPO_LOGGED_IN_USER_DATA,
                DPOUserData::class.java
            )
            val extraVoter = intent.getSerializableExtra(ApiConstants.VOTER_DETAILS)
            if (extraVoter is VotersList) {
                voterDetailsResponse = extraVoter
            }
            binding?.tvVoterName?.text = CommonMethods.getVoterName(voterDetailsResponse)

            setFooterData()
            setOnClickListeners()
            setVoterData(voterDetailsResponse)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onDestroy() {
        job.cancel() // cancel the Job
        super.onDestroy()
    }

    private fun setFooterData() {
        try {
            val dpoName = securedSharedPreferenceWrapper.getString(
                ApiConstants.DPO_NAME,
                ""
            )
            val version = packageManager.getPackageInfo(packageName, 0).versionName

            val districtName = securedSharedPreferenceWrapper.getString(
                ApiConstants.DPO_GEO_DISTRICT,
                ""
            )
            val llgName = securedSharedPreferenceWrapper.getString(
                ApiConstants.DPO_WORKING_ROLL_LLG,
                securedSharedPreferenceWrapper.getString(
                    ApiConstants.DPO_GEO_LLG,
                    ""
                )
            )
            val wardNameFooter = securedSharedPreferenceWrapper.getString(
                ApiConstants.DPO_WORKING_ROLL_WARD,
                securedSharedPreferenceWrapper.getString(
                    ApiConstants.DPO_GEO_WARD,
                    ""
                )
            )
            val tvBottomDataTitle: String = if (wardNameFooter.isEmpty())
                "Version: $version | District: $districtName | DPO: $dpoName"
            else {
                val wardNameDisplay = "$districtName/$llgName/$wardNameFooter"
                "Version: $version | Ward: $wardNameDisplay | DPO: $dpoName"
            }
            binding?.tvBottomData?.text = tvBottomDataTitle
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun setVoterData(voterDetailsResponse: VotersList) {
        try {
            if (!voterDetailsResponse.electorProfileImageUrl.isNullOrEmpty()) {
                binding?.ivVoterImage?.let { iv ->
                    Glide.with(this)
                        .load(voterDetailsResponse.electorProfileImageUrl)
                        .listener(object : RequestListener<Drawable> {
                            override fun onLoadFailed(
                                e: GlideException?,
                                model: Any?,
                                target: com.bumptech.glide.request.target.Target<Drawable>?,
                                isFirstResource: Boolean
                            ): Boolean {
                                binding?.ivVoterImage?.setImageResource(R.drawable.e_user)
                                return false
                            }

                            override fun onResourceReady(
                                resource: Drawable?,
                                model: Any?,
                                target: com.bumptech.glide.request.target.Target<Drawable>?,
                                dataSource: DataSource?,
                                isFirstResource: Boolean
                            ): Boolean {
                                return false
                            }
                        })
                        .into(iv)
                }
            } else {
                binding?.ivVoterImage?.setImageResource(R.drawable.e_user)
            }

            binding?.etFamilyNumber?.setText(getVoterDetails(voterDetailsResponse.familyNumber))
            binding?.etFamilyName?.setText(getVoterDetails(voterDetailsResponse.familyName))
            binding?.etFamilyOrderNo?.setText(getVoterDetails(voterDetailsResponse.familySortOrder))
            binding?.etLastName?.setText(getVoterDetails(voterDetailsResponse.lName))
            binding?.etGivenName?.setText(getVoterDetails(voterDetailsResponse.fName))

            binding?.etGivenName?.inputType =
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            binding?.etLastName?.inputType =
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

            binding?.etNationalIDCardNumber?.setText(getVoterDetails(voterDetailsResponse.natIDRecordNo))
            val dobStr = getVoterDetails(voterDetailsResponse.dob)
            binding?.etDateOfBirth?.setText(if (dobStr.isNotEmpty()) getDisplayDate(dobStr) else "")
            binding?.etPlaceOfBirth?.setText(getVoterDetails(voterDetailsResponse.placeOfBirth))

            val provBirth = getVoterDetails(voterDetailsResponse.provinceOfBirth)
            if (provBirth.isEmpty()) {
                if (voterDetailsResponse.provOfBirthFK != 0)
                    getVoterProvinceOfBirthName()
            } else {
                binding?.etProvinceOfBirth?.setText(provBirth)
            }

            val genderStr = getVoterDetails(voterDetailsResponse.gender)
            when (genderStr) {
                "F" -> binding?.etGender?.setText("Female")
                "M" -> binding?.etGender?.setText("Male")
                else -> binding?.etGender?.setText(genderStr)
            }

            val occStr = getVoterDetails(voterDetailsResponse.occupation)
            if (occStr.isEmpty()) {
                if (voterDetailsResponse.occupationFK != null && voterDetailsResponse.occupationFK != 0)
                    getOccupation(voterDetailsResponse.occupationFK)
                else {
                    binding?.etOccupation?.text = "Not Specified"
                }
            } else {
                binding?.etOccupation?.text = occStr
            }

            if (voterDetailsResponse.isPWD)
                binding?.etPersonWithDisability?.setText("Yes")
            else
                binding?.etPersonWithDisability?.setText("No")

            binding?.etReligion?.setText(getVoterDetails(voterDetailsResponse.religion))

            binding?.etFathersFirstName?.setText(getVoterDetails(voterDetailsResponse.fatherFName))
            binding?.etFathersLastName?.setText(getVoterDetails(voterDetailsResponse.fatherLName))
            binding?.etMothersFirstName?.setText(getVoterDetails(voterDetailsResponse.motherFName))
            binding?.etMothersLastName?.setText(getVoterDetails(voterDetailsResponse.motherLName))

            // Place of residence
            val resWard = getVoterDetails(voterDetailsResponse.wardName)
            if (resWard.isNotEmpty()) {
                binding?.etWardNoAndName?.setText(resWard)
                wardName = resWard
            } else if (voterDetailsResponse.wardId != 0) {
                getVoterWardName()
            }

            val resProv = getVoterDetails(voterDetailsResponse.provinceName)
            if (resProv.isNotEmpty()) {
                binding?.etProvince?.setText(resProv)
            } else if (voterDetailsResponse.provinceId != 0) {
                getVoterProvinceName()
            }

            val resDist = getVoterDetails(voterDetailsResponse.districtName)
            if (resDist.isNotEmpty()) {
                binding?.etOpenElectorate?.setText(resDist)
            } else if (voterDetailsResponse.districtId != 0) {
                getVoterDistrictName()
            }

            val resLLG = getVoterDetails(voterDetailsResponse.llgName)
            if (resLLG.isNotEmpty()) {
                binding?.etLLG?.setText(resLLG)
            } else if (voterDetailsResponse.llgId != 0) {
                getVoterLLGName()
            }

            val resLoc = getVoterDetails(voterDetailsResponse.locationName)
            if (resLoc.isNotEmpty()) {
                binding?.etLocationOrVillage?.setText(resLoc)
            } else if (voterDetailsResponse.locationId != 0) {
                getVoterLocationName()
            }

            // Rural
            binding?.etClan?.setText(getVoterDetails(voterDetailsResponse.clanName))
            binding?.etSubClan?.setText(getVoterDetails(voterDetailsResponse.subClan))
            binding?.etRestHouse?.setText(getVoterDetails(voterDetailsResponse.restHouse))

            // Urban
            binding?.etSectionNo?.setText(getVoterDetails(voterDetailsResponse.sectionNo))
            binding?.etLotNo?.setText(getVoterDetails(voterDetailsResponse.lotNo))
            binding?.etStreetName?.setText(getVoterDetails(voterDetailsResponse.streetName))
            binding?.etSuburb?.setText(getVoterDetails(voterDetailsResponse.suburbTownSettlement))

            // Status
            val statusStr = getVoterDetails(voterDetailsResponse.status)
            binding?.etStatus?.text = if (statusStr.isNotEmpty()) statusStr else "OLD"
            binding?.etComment?.setText(getVoterDetails(voterDetailsResponse.comment))

            val postedDate = getVoterDetails(voterDetailsResponse.posted)
            binding?.etDateAndTime?.setText(if (postedDate.isNotEmpty()) getDisplayDateAndTime(postedDate) else "")
            binding?.etSubmittedBy?.setText(getVoterDetails(voterDetailsResponse.dpo))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun getOccupation(occupationFK: Int) {
        launch(Dispatchers.Main) {
            try {
                val result: OccupationList? = withContext(Dispatchers.IO) {
                    dataBaseInstance.occupationListDao()?.getOccupation(occupationFK)
                }
                if (result != null && !result.occupationName.isNullOrEmpty()) {
                    binding?.etOccupation?.text = result.occupationName
                } else {
                    binding?.etOccupation?.text = "Not Specified"
                }
            } catch (e: Exception) {
                binding?.etOccupation?.text = "Not Specified"
            }
        }
    }

    // Coroutine functions to perform DB Operations

    private fun getVoterProvinceName() {
        launch(Dispatchers.Main) {
            try {
                val result: ProvinceList? = withContext(Dispatchers.IO) {
                    fetchVoterProvinceNameFromDB()
                }
                if (result != null && !result.provinceName.isNullOrEmpty()) {
                    binding?.etProvince?.setText(result.provinceName)
                } else if (voterDetailsResponse.provinceId > 0) {
                    binding?.etProvince?.setText("Province ID: ${voterDetailsResponse.provinceId}")
                }
            } catch (e: Exception) {
                if (voterDetailsResponse.provinceId > 0) {
                    binding?.etProvince?.setText("Province ID: ${voterDetailsResponse.provinceId}")
                }
            }
        }
    }

    private fun fetchVoterProvinceNameFromDB(): ProvinceList? {
        return dataBaseInstance.provinceListDao()
            ?.getDPOProvince(voterDetailsResponse.provinceId)
    }

    private fun getVoterProvinceOfBirthName() {
        launch(Dispatchers.Main) {
            try {
                val result: ProvinceList? = withContext(Dispatchers.IO) {
                    fetchVoterProvinceOfBirthNameFromDB()
                }
                if (result != null && !result.provinceName.isNullOrEmpty()) {
                    binding?.etProvinceOfBirth?.setText(result.provinceName)
                }
            } catch (ignored: Exception) {}
        }
    }

    private fun fetchVoterProvinceOfBirthNameFromDB(): ProvinceList? {
        return dataBaseInstance.provinceListDao()
            ?.getDPOProvince(voterDetailsResponse.provOfBirthFK)
    }

    private fun getVoterDistrictName() {
        launch(Dispatchers.Main) {
            try {
                val result: DistrictList? = withContext(Dispatchers.IO) {
                    fetchVoterDistrictNameFromDB()
                }
                if (result != null && !result.districtName.isNullOrEmpty()) {
                    binding?.etOpenElectorate?.setText(result.districtName)
                } else if (voterDetailsResponse.districtId > 0) {
                    binding?.etOpenElectorate?.setText("District ID: ${voterDetailsResponse.districtId}")
                }
            } catch (e: Exception) {
                if (voterDetailsResponse.districtId > 0) {
                    binding?.etOpenElectorate?.setText("District ID: ${voterDetailsResponse.districtId}")
                }
            }
        }
    }

    private fun fetchVoterDistrictNameFromDB(): DistrictList? {
        return dataBaseInstance.districtListDao()
            ?.getDPODistrict(voterDetailsResponse.districtId)
    }

    private fun getVoterLLGName() {
        launch(Dispatchers.Main) {
            try {
                val result: LLGList? = withContext(Dispatchers.IO) {
                    fetchVoterLLGFromDB()
                }
                if (result != null && !result.llgName.isNullOrEmpty()) {
                    binding?.etLLG?.setText(result.llgName)
                } else if (voterDetailsResponse.llgId > 0) {
                    binding?.etLLG?.setText("LLG ID: ${voterDetailsResponse.llgId}")
                }
            } catch (e: Exception) {
                if (voterDetailsResponse.llgId > 0) {
                    binding?.etLLG?.setText("LLG ID: ${voterDetailsResponse.llgId}")
                }
            }
        }
    }

    private fun fetchVoterLLGFromDB(): LLGList? {
        return dataBaseInstance.llgListDao()?.getDPOLLG(voterDetailsResponse.llgId)
    }

    private fun getVoterWardName() {
        launch(Dispatchers.Main) {
            try {
                val result: WardList? = withContext(Dispatchers.IO) {
                    fetchVoterWardFromDB()
                }
                if (result != null) {
                    val wNum = if (result.wardNumber != null && result.wardNumber != 0) "${result.wardNumber} & " else ""
                    val wName = result.wardName ?: ""
                    binding?.etWardNoAndName?.setText("$wNum$wName")
                    wardName = wName
                } else if (voterDetailsResponse.wardId > 0) {
                    binding?.etWardNoAndName?.setText("Ward ID: ${voterDetailsResponse.wardId}")
                }
            } catch (e: Exception) {
                if (voterDetailsResponse.wardId > 0) {
                    binding?.etWardNoAndName?.setText("Ward ID: ${voterDetailsResponse.wardId}")
                }
            }
        }
    }

    private fun fetchVoterWardFromDB(): WardList? {
        return dataBaseInstance.wardListDao()?.getDPOWard(voterDetailsResponse.wardId)
    }

    private fun getVoterLocationName() {
        launch(Dispatchers.Main) {
            try {
                val result: LocationList? = withContext(Dispatchers.IO) {
                    fetchVoterLocationFromDB()
                }
                if (result != null && !result.locationName.isNullOrEmpty()) {
                    binding?.etLocationOrVillage?.setText(result.locationName)
                } else if (voterDetailsResponse.locationId > 0) {
                    binding?.etLocationOrVillage?.setText("Location ID: ${voterDetailsResponse.locationId}")
                }
            } catch (e: Exception) {
                if (voterDetailsResponse.locationId > 0) {
                    binding?.etLocationOrVillage?.setText("Location ID: ${voterDetailsResponse.locationId}")
                }
            }
        }
    }

    private fun fetchVoterLocationFromDB(): LocationList? {
        return dataBaseInstance.locationListDao()
            ?.getDPOLocation(voterDetailsResponse.locationId)
    }

    private fun setOnClickListeners() {
        binding?.btnBack?.setOnClickListener {
            finish()
        }

        binding?.btnHome?.setOnClickListener {
            startActivity(Intent(this, HomeActivity::class.java))
            finishAffinity()
        }
    }
}
