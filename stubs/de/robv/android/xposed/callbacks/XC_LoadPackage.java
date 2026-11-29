package de.robv.android.xposed.callbacks;

import android.content.pm.ApplicationInfo;

/** Compile-time stub of the Xposed API; not packaged. */
public final class XC_LoadPackage {

    private XC_LoadPackage() {
    }

    public static class LoadPackageParam {
        public String packageName;
        public ClassLoader classLoader;
        public ApplicationInfo appInfo;
        public boolean isFirstApplication;
    }
}
