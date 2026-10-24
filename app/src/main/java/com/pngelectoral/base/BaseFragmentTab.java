package com.pngelectoral.base;

import androidx.databinding.ViewDataBinding;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

public abstract class BaseFragmentTab<T extends ViewDataBinding> extends BaseFragment<T> {

    public FragmentManager mFragmentManager = null;

    public void pushInsideTab(BaseFragmentTab<?> fragment, int containerId, boolean addBackStack, Boolean animation) {
        fragment.mFragmentManager = this.mFragmentManager;
        if (fragment.mFragmentManager == null) return;
        FragmentTransaction mFragmentTransaction = fragment.mFragmentManager.beginTransaction();

        mFragmentTransaction.replace(containerId, fragment);
        if (addBackStack) {
            mFragmentTransaction.addToBackStack(fragment.getClass().getSimpleName());
        }
        mFragmentTransaction.commit();
    }

    public void popTab() {
        if (mFragmentManager != null && mFragmentManager.getBackStackEntryCount() > 0) {
            mFragmentManager.popBackStackImmediate();
        }
    }

    @Override
    public Boolean onBackPressed() {
        if (mFragmentManager != null && mFragmentManager.getBackStackEntryCount() > 0) {
            mFragmentManager.popBackStackImmediate();
            return true;
        }
        return false;
    }

    public void popUpToRoot() {
        int backStackCount = 0;
        if (mFragmentManager != null) {
            backStackCount = mFragmentManager.getBackStackEntryCount();
        }
        if (backStackCount > 0) {
            for (int i = 0; i < backStackCount; i++) {
                mFragmentManager.popBackStackImmediate();
            }
        }
    }
}
