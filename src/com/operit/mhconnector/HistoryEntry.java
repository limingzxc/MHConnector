package com.operit.mhconnector;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/** 小米运动健康主进程内的补录入口。Intent 仅请求显示选择界面。 */
final class HistoryEntry {
    static final String EXTRA_SHOW = "com.operit.mhconnector.extra.SHOW_HISTORY";
    private static final String MAIN = "com.xiaomi.fitness.main.MainActivity";
    private static final String SPLASH = "com.xiaomi.fitness.login.SplashActivity";
    private static final String AUTH = "com.xiaomi.fitness.mine.personal.data.management.AuthConfigListActivity";
    private static long showUntil;

    static void install() {
        install(Prefs.MODULE_PKG);
    }

    static void install(String launcher) {
        install(launcher, EXTRA_SHOW, true);
    }

    static void install(String launcher, String extra, boolean bindShortcut) {
        if (Build.VERSION.SDK_INT < 34) return;
        try {
            XC_MethodHook request = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Activity activity = (Activity) param.args[0];
                    String name = activity.getClass().getName();
                    if (!SPLASH.equals(name) && !MAIN.equals(name)) return;
                    boolean reused = param.args[1] instanceof Intent;
                    Intent intent = reused ? (Intent) param.args[1] : activity.getIntent();
                    if (intent == null || !intent.getBooleanExtra(extra, false)) return;
                    // 新建 Activity 时由模块通过 ActivityOptions 共享启动方身份。
                    // 复用时 getLaunchedFromPackage 仍指向首次创建者，不能用它识别新请求。
                    if (!reused && !launcher.equals(activity.getLaunchedFromPackage())) return;
                    intent.removeExtra(extra);
                    showUntil = SystemClock.elapsedRealtime() + 20000;
                }
            };
            XposedBridge.hookAllMethods(Instrumentation.class, "callActivityOnCreate", request);
            XposedBridge.hookAllMethods(Instrumentation.class, "callActivityOnNewIntent", request);
            XposedBridge.hookAllMethods(Instrumentation.class, "callActivityOnResume", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Activity activity = (Activity) param.args[0];
                    String name = activity.getClass().getName();
                    if (bindShortcut && AUTH.equals(name)) {
                        activity.getWindow().getDecorView().post(() -> bindTitle(activity,
                                activity.findViewById(android.R.id.content)));
                    }
                    if (showUntil > SystemClock.elapsedRealtime() && !SPLASH.equals(name)
                            && name.startsWith("com.xiaomi.") && !name.startsWith("com.xiaomi.fitness.login.")) {
                        activity.getWindow().getDecorView().post(() -> {
                            if (!activity.isFinishing() && !activity.isDestroyed()
                                    && showUntil > SystemClock.elapsedRealtime()) {
                                showUntil = 0;
                                HistoryDialog.show(activity);
                            }
                        });
                    }
                }
            });
        } catch (Throwable ignored) {
            XposedBridge.log("MHConnector history entry unavailable");
        }
    }

    // 部分系统只将已有任务切回前台。提供手动入口，保留标题原有点击和长按操作。
    private static boolean bindTitle(Activity activity, View view) {
        if (view instanceof TextView) {
            CharSequence title = ((TextView) view).getText();
            if ("三方数据管理".contentEquals(title) || "第三方数据管理".contentEquals(title)) {
                if (!view.isLongClickable()) {
                    view.setOnLongClickListener(v -> {
                        HistoryDialog.show(activity);
                        return true;
                    });
                }
                return true;
            }
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (bindTitle(activity, group.getChildAt(i))) return true;
            }
        }
        return false;
    }
}
