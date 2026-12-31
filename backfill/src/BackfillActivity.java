package com.operit.mhconnector;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/** Only ask to open the form. Never accept dates, records or consent from the launch intent. */
public final class BackfillActivity extends Activity {
    static final String PACKAGE = "com.operit.mhconnector.backfill";
    static final String EXTRA_SHOW = PACKAGE + ".extra.SHOW_BACKFILL";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage("com.mi.health");
            if (intent == null || intent.getComponent() == null) throw new IllegalStateException();
            intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            intent.putExtra(EXTRA_SHOW, true);
            startActivity(intent, ActivityOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
        } catch (RuntimeException e) {
            Toast.makeText(this, "无法打开小米运动健康，请检查安装状态。", Toast.LENGTH_LONG).show();
        }
        finish();
    }
}
