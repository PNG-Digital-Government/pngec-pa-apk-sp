package com.pngelectoral.base

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.multidex.MultiDexApplication
import com.google.firebase.analytics.FirebaseAnalytics
import com.pngelectoral.datasync.SyncV2Worker

class MainApplication : MultiDexApplication() {

    private var firebaseAnalytics: FirebaseAnalytics? = null
    private var sApplication: MainApplication? = null

    override fun onCreate() {
        super.onCreate()
        sApplication = this
        // Obtain the Firebase Analytics instance.
        firebaseAnalytics = FirebaseAnalytics.getInstance(this)

        // Feedback 6: Do not auto-start unscheduled sync on launch; only resume an explicitly scheduled sync if one was interrupted
        registerRealtimeNetworkSyncListener()
    }

    private fun registerRealtimeNetworkSyncListener() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()

            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    super.onAvailable(network)
                    try {
                        if (com.pngelectoral.datasync.BackgroundJobTracker.hasActiveScheduledSync(applicationContext)) {
                            val scheduleId = com.pngelectoral.datasync.BackgroundJobTracker.getActiveScheduleId(applicationContext)
                            SyncV2Worker.enqueueScheduledSync(applicationContext, scheduleId = scheduleId)
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            })
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun getFirebaseAnalytics(): FirebaseAnalytics? {
        return firebaseAnalytics
    }

    fun getApplication(): MainApplication? {
        return sApplication
    }
}
