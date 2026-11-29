package de.robv.android.xposed;

import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Compile-time stub of the Xposed API. Not packaged into the module APK.
 *
 * The parameter type must be XC_LoadPackage.LoadPackageParam: that is the
 * signature used by LSPosed's legacy API. Using the old nested
 * IXposedHookLoadPackage.LoadPackageParam compiles fine but produces
 * AbstractMethodError at runtime.
 */
public interface IXposedHookLoadPackage {

    void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable;
}
