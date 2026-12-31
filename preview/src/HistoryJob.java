package com.operit.mhconnector;

import android.content.Context;
import java.time.Clock;
import java.util.List;

/** Preview build has no Health Connect writer and never loads the regular module's checkpoints. */
final class HistoryJob {
    interface Listener extends HistoryTransfer.Listener {}
    private final Context context;
    private volatile HistoryTransfer task;
    HistoryJob(Context context) { this.context = context; }

    String pending() throws Exception {
        if (!"com.mi.health".equals(context.getPackageName())) throw new History.Failure("请在小米运动健康中预览。");
        History.Writer disabled = new History.Writer() {
            public void checkPermission(String type) {}
            public void write(List<History.Record> records) throws History.Failure { throw readOnly(); }
        };
        task = new HistoryTransfer(new HistorySource(context), disabled,
                context.getNoBackupFilesDir().toPath(), Clock::systemDefaultZone);
        return null;
    }

    String preview(long from, long until, List<String> types, Listener listener) throws Exception {
        return task.preview(from, until, types, listener) + "\n\n仅预览，未写入 Health Connect。";
    }

    boolean hasRecords() { return false; }
    private static History.Failure readOnly() { return new History.Failure("当前为只读预览版。"); }
    String run(Listener listener) throws Exception { throw readOnly(); }
    String resume(Listener listener) throws Exception { throw readOnly(); }
    void pause() { if (task != null) task.pause(); }
}
