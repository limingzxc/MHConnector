package com.operit.mhconnector;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class PreviewHook implements IXposedHookLoadPackage {
    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam p) {
        if (!"com.mi.health".equals(p.packageName) || !p.packageName.equals(p.processName)) return;
        HistoryEntry.install("com.operit.mhconnector.history");
        XposedBridge.log("MHConnector preview initialized");
    }
}
