package com.operit.mhconnector;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class BackfillHook implements IXposedHookLoadPackage {
    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam p) {
        if (!"com.mi.health".equals(p.packageName) || !p.packageName.equals(p.processName)) return;
        // Keep the older preview module's launcher and long-press shortcut read-only.
        HistoryEntry.install(BackfillActivity.PACKAGE, BackfillActivity.EXTRA_SHOW, false);
        XposedBridge.log("MHConnector manual backfill initialized");
    }
}
