package com.pngelectoral.base;

import android.app.Application;
import com.google.firebase.analytics.FirebaseAnalytics;

public class MainApplication extends Application {

    private FirebaseAnalytics firebaseAnalytics;
    private static MainApplication sApplication;

    @Override
    public void onCreate() {
        super.onCreate();
        sApplication = this;
        firebaseAnalytics = FirebaseAnalytics.getInstance(this);
    }

    public FirebaseAnalytics getFirebaseAnalytics() {
        return firebaseAnalytics;
    }

    public static MainApplication getApplication() {
        return sApplication;
    }
}
