package com.pngelectoral.base;

import android.os.Bundle;
import android.util.Log;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.pngelectoral.utility.sharedPreference.SecuredSharedPreferenceWrapper;

public abstract class BaseActivity extends AppCompatActivity implements CommonActivityComponentHandler {

    public SecuredSharedPreferenceWrapper securedSharedPreferenceWrapper;
    public BaseFragment<?> currentRunningFragment = null;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        securedSharedPreferenceWrapper = new SecuredSharedPreferenceWrapper(this, "png_electoral");
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (getWindow() != null && getWindow().getDecorView() != null) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
    }

    @Override
    protected void onResume() {
        Log.d("onResume", "onResume");
        super.onResume();
    }

    @Override
    protected void onPause() {
        Log.d("onPause", "onPause");
        super.onPause();
    }

    @Override
    protected void onStop() {
        Log.d("onStop", "onStop");
        super.onStop();
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        Log.d("onRestart", "onRestart");
    }

    @Override
    public void setCurrentFragment(BaseFragment<?> mCurrentFragment) {
        this.currentRunningFragment = mCurrentFragment;
    }

    @Override
    public void onBackPressed() {
        if (currentRunningFragment != null && currentRunningFragment.onBackPressed() != null && currentRunningFragment.onBackPressed()) {

        } else {
            super.onBackPressed();
        }
    }

    public void push(BaseFragmentTab<?> fragment, int containerId, boolean needToAddBackStack, Boolean needAnimation) {
        androidx.fragment.app.FragmentTransaction ft = getSupportFragmentManager().beginTransaction();
        if (needToAddBackStack) {
            ft.replace(containerId, fragment).addToBackStack(fragment.getClass().getSimpleName())
                    .commitAllowingStateLoss();
        } else {
            ft.replace(containerId, fragment).commitAllowingStateLoss();
        }
    }

    public void pop() {
        if (getSupportFragmentManager().getBackStackEntryCount() > 0) {
            getSupportFragmentManager().popBackStackImmediate();
        } else {
            finish();
        }
    }

    public void popUpTo(String upToName) {
        getSupportFragmentManager().popBackStackImmediate(
                upToName,
                androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE
        );
    }

    public void popAll() {
        getSupportFragmentManager().popBackStackImmediate(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE);
    }
}
