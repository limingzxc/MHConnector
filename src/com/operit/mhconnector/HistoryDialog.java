package com.operit.mhconnector;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.DatePickerDialog;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** 只在当前 Activity 展示。所有写入都需要本次界面上的明确确认。 */
final class HistoryDialog implements Application.ActivityLifecycleCallbacks {
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final Executor WORKER = Executors.newSingleThreadExecutor();
    private static final String[] KEYS = {"step", "hr", "spo2", "calorie", "sleep"};
    private static final int[] DAYS = {1, 7, 30, 90};
    private static final String[] RANGES = {"昨天", "最近 7 天", "最近 30 天", "最近 90 天", "全部历史", "自定义日期"};
    // 仅在主线程访问。旋转屏幕后，旧任务安全停下之前不能启动第二个任务。
    private static boolean showing, busy;

    private final Activity activity;
    private final Context theme;
    private final AlertDialog dialog;
    private final ScrollView scroll;
    private final LinearLayout body, options;
    private final Spinner range;
    private final CheckBox[] checks = new CheckBox[KEYS.length];
    private final LocalDate[] dates = {LocalDate.now().minusDays(1), LocalDate.now().minusDays(1)};
    private final Button positive, negative;
    private DatePickerDialog picker;
    private HistoryJob job;
    private TextView status;
    private String pending, selection;
    private boolean pausing;

    static void show(Activity activity) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            activity.runOnUiThread(() -> show(activity));
            return;
        }
        if (activity.isDestroyed() || activity.isFinishing() || showing) return;
        if (Build.VERSION.SDK_INT < 34 || busy) {
            Toast.makeText(activity, busy ? "上一项任务正在结束，请稍后再试" : "历史补录需要 Android 14 或更高版本",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            new HistoryDialog(activity);
        } catch (RuntimeException | LinkageError e) {
            Toast.makeText(activity, "补录界面无法打开，请重新进入小米运动健康后重试", Toast.LENGTH_SHORT).show();
        }
    }

    private HistoryDialog(Activity activity) {
        this.activity = activity;
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        theme = builder.getContext();
        scroll = new ScrollView(theme);
        body = column();
        int pad = Math.round(22 * theme.getResources().getDisplayMetrics().density);
        body.setPadding(pad, pad / 2, pad, pad / 2);
        scroll.addView(body);
        options = column();
        range = new Spinner(theme, Spinner.MODE_DIALOG);
        buildOptions();
        dialog = builder.setTitle("历史数据补录").setView(scroll)
                .setNegativeButton("关闭", null).setPositiveButton("预览", null).create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d -> {
            if (busy && job != null) job.pause();
            if (picker != null) picker.dismiss();
            activity.unregisterActivityLifecycleCallbacks(this);
            showing = false;
        });
        dialog.show();
        showing = true;
        activity.registerActivityLifecycleCallbacks(this);
        positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        load();
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(theme);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView note(String message) {
        TextView text = new TextView(theme);
        text.setTextSize(15);
        text.setLineSpacing(0, 1.18f);
        text.setText(message);
        body.addView(text);
        return text;
    }

    private void buildOptions() {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(theme, android.R.layout.simple_spinner_item, RANGES);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        range.setAdapter(adapter);
        range.setPrompt("补录日期（不含今天）");
        range.setMinimumHeight(Math.round(48 * theme.getResources().getDisplayMetrics().density));
        options.addView(range);
        LinearLayout custom = column();
        custom.setVisibility(View.GONE);
        options.addView(custom);
        for (int i = 0; i < dates.length; i++) {
            final int index = i;
            final String label = i == 0 ? "开始日期　" : "结束日期　";
            Button button = new Button(theme);
            button.setText(label + dates[i]);
            button.setOnClickListener(v -> {
                LocalDate date = dates[index];
                picker = new DatePickerDialog(activity, (view, y, m, day) -> {
                    dates[index] = LocalDate.of(y, m + 1, day);
                    button.setText(label + dates[index]);
                }, date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth());
                ZoneId zone = ZoneId.systemDefault();
                picker.getDatePicker().setMaxDate(LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli() - 1);
                picker.show();
            });
            custom.addView(button);
        }
        range.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int index, long id) {
                custom.setVisibility(index == RANGES.length - 1 ? View.VISIBLE : View.GONE);
            }
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        for (int i = 0; i < KEYS.length; i++) {
            CheckBox check = checks[i] = new CheckBox(theme);
            check.setText(History.label(KEYS[i]));
            check.setChecked("hr".equals(KEYS[i]));
            options.addView(check);
        }
    }

    private void page(String title, String back, Runnable onBack, String next, Runnable onNext) {
        dialog.setTitle(title);
        body.removeAllViews();
        scroll.scrollTo(0, 0);
        dialog.setCancelable(!busy);
        negative.setText(back);
        negative.setEnabled(onBack != null);
        negative.setOnClickListener(onBack == null ? null : v -> onBack.run());
        positive.setVisibility(onNext == null ? View.GONE : View.VISIBLE);
        positive.setEnabled(onNext != null);
        positive.setText(next);
        positive.setOnClickListener(onNext == null ? null : v -> onNext.run());
    }

    private void load() {
        try {
            job = new HistoryJob(activity.getApplicationContext());
        } catch (RuntimeException | LinkageError e) {
            finish("暂时无法初始化补录，请检查小米运动健康版本和登录状态。", Phase.LOAD, true);
            return;
        }
        HistoryJob current = job;
        start(Phase.LOAD, l -> current.pending());
    }

    private void form() {
        page("历史数据补录", "关闭", dialog::dismiss, "只读预览", this::preview);
        if (pending != null) {
            note("上次补录尚未完成\n" + pending);
            Button resume = new Button(theme);
            resume.setText("查看并继续上次补录");
            resume.setOnClickListener(v -> confirm(pending, true));
            body.addView(resume);
        }
        note("选择日期和数据类型，预览小米运动健康中已有的记录。日期均不含今天。");
        body.addView(options);
    }

    private void preview() {
        List<String> types = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < checks.length; i++) {
            if (checks[i].isChecked()) {
                types.add(KEYS[i]);
                names.add(History.label(KEYS[i]));
            }
        }
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        int index = Math.max(0, range.getSelectedItemPosition());
        boolean custom = index == RANGES.length - 1;
        LocalDate first = custom ? dates[0] : index < DAYS.length ? today.minusDays(DAYS[index]) : null;
        LocalDate last = custom ? dates[1] : today.minusDays(1);
        if (types.isEmpty() || !last.isBefore(today) || (first != null && first.isAfter(last))) {
            Toast.makeText(activity, types.isEmpty() ? "请至少选择一类数据" : "请检查起止日期，最晚可选昨天",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        long from = first == null ? 0 : first.atStartOfDay(zone).toEpochSecond();
        long until = last.plusDays(1).atStartOfDay(zone).toEpochSecond();
        selection = (first == null ? "全部历史，截至 " + last : first.equals(last) ? last.toString() : first + " 至 " + last)
                + "\n" + String.join("、", names);
        HistoryJob current = job;
        start(Phase.PREVIEW, l -> current.preview(from, until, types, l));
    }

    private void confirm(String summary, boolean resume) {
        HistoryJob current = job;
        page(resume ? "继续上次补录" : "补录预览", "返回", this::form, resume ? "继续写入" : "确认写入",
                () -> start(Phase.WRITE, resume ? current::resume : current::run));
        note((resume ? "" : selection + "\n\n") + summary);
        note("\nHealth Connect 会按记录标识去重，实际新增数可能更少。写入时请保持小米运动健康在前台。");
        if (!resume && pending != null) note("\n开始新任务后将替换上次断点，已写入的记录会保留。");
        CheckBox consent = new CheckBox(theme);
        consent.setText("我已核对范围，同意写入 Health Connect");
        consent.setFilterTouchesWhenObscured(true);
        positive.setFilterTouchesWhenObscured(true);
        positive.setEnabled(false);
        consent.setOnCheckedChangeListener((button, checked) -> positive.setEnabled(checked));
        body.addView(consent);
    }

    private interface Work { String perform(HistoryJob.Listener listener) throws Exception; }

    private enum Phase {
        LOAD("正在检查上次进度"), PREVIEW("正在预览，尚未写入"), WRITE("正在补录");
        final String title;
        Phase(String title) { this.title = title; }
    }

    private void start(Phase phase, Work work) {
        if (busy) return;
        busy = true;
        pausing = false;
        boolean loading = phase == Phase.LOAD;
        page(phase.title, loading ? "请稍候" : "暂停", loading ? null : () -> {
            pausing = true;
            negative.setEnabled(false);
            status.setText("正在暂停，请等待当前批次结束…");
            job.pause();
        }, null, null);
        ProgressBar bar = new ProgressBar(theme, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        body.addView(bar);
        status = note("请稍候…");
        submit(new WeakReference<>(this), phase, work);
    }

    // 后台只持有任务及 Application Context。进度消息不延长已销毁 Activity 的生命周期。
    private static void submit(WeakReference<HistoryDialog> owner, Phase phase, Work work) {
        WORKER.execute(() -> {
            String result;
            boolean failed = false;
            try {
                result = work.perform(new HistoryJob.Listener() {
                    long next;
                    public void onProgress(String message) {
                        long now = SystemClock.uptimeMillis();
                        if (now < next) return;
                        next = now + 150;
                        UI.post(() -> {
                            HistoryDialog d = owner.get();
                            if (d != null && !d.pausing && d.dialog.isShowing()) d.status.setText(message);
                        });
                    }
                });
            } catch (Exception | LinkageError e) {
                failed = true;
                result = e instanceof History.Failure && e.getMessage() != null ? e.getMessage()
                        : phase == Phase.WRITE ? "未能完成补录，请检查 Health Connect 写入权限和剩余空间。"
                        : "无法读取本地明细，请检查小米运动健康版本和登录状态。";
            }
            final String summary = result;
            final boolean error = failed;
            UI.post(() -> {
                busy = false;
                HistoryDialog d = owner.get();
                if (d != null && d.dialog.isShowing() && !d.activity.isDestroyed() && !d.activity.isFinishing()) {
                    d.finish(summary, phase, error);
                }
            });
        });
    }

    private void finish(String summary, Phase phase, boolean failed) {
        if (phase == Phase.LOAD && !failed) {
            pending = summary;
            form();
        } else if (phase == Phase.PREVIEW && !failed && !pausing && job.hasRecords()) {
            confirm(summary, false);
        } else {
            String title = failed ? "任务未完成" : phase == Phase.PREVIEW ? "预览结果" : "补录结果";
            page(title, "关闭", dialog::dismiss, phase == Phase.LOAD ? "重试" : "返回设置", this::load);
            note(phase == Phase.PREVIEW && !failed ? selection + "\n\n" + summary : summary);
        }
    }

    @Override public void onActivityDestroyed(Activity a) {
        if (a == activity) dialog.dismiss();
    }
    @Override public void onActivityCreated(Activity a, Bundle b) {}
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityResumed(Activity a) {}
    @Override public void onActivityPaused(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
}
