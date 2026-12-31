package com.operit.mhconnector;

import android.content.Context;
import java.time.Clock;
import java.util.List;

/** Construct the adapters on the worker, inside the Xiaomi host application only. */
final class HistoryJob {
    interface Listener extends HistoryTransfer.Listener {}
    private final Context context;
    private volatile HistoryTransfer task;

    HistoryJob(Context context) { this.context = context; }

    String pending() throws Exception {
        if (!"com.mi.health".equals(context.getPackageName())) {
            throw new History.Failure("请在小米运动健康中打开历史补录。");
        }
        task = new HistoryTransfer(new HistorySource(context), new HistoryWriter(context),
                context.getNoBackupFilesDir().toPath(), Clock::systemDefaultZone);
        return task.pending();
    }

    String preview(long from, long until, List<String> types, Listener listener) throws Exception {
        return task.preview(from, until, types, listener);
    }

    boolean hasRecords() { return task.hasRecords(); }
    String run(Listener listener) throws Exception { return task.write(false, listener); }
    String resume(Listener listener) throws Exception { return task.write(true, listener); }
    void pause() { if (task != null) task.pause(); }
}
