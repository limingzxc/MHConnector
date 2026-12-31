package com.operit.mhconnector;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/** JVM tests. No Android user data, network or Health Connect service needed. */
public final class HistoryTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long END = LocalDate.of(2025, 4, 1).atStartOfDay(ZONE).toEpochSecond();
    private static final long DAY = END - 86400;
    private static final HistoryTransfer.Listener QUIET = s -> {};
    private static int checks;

    private static void check(boolean valid, String name) {
        if (!valid) throw new AssertionError(name);
        checks++;
    }

    private interface Action { void run() throws Exception; }
    private static void fails(Action action, String message) throws Exception {
        try { action.run(); } catch (History.Failure e) {
            check(e.getMessage().contains(message), "expected " + message + ", got " + e.getMessage());
            return;
        }
        throw new AssertionError("Expected rejection: " + message);
    }

    private static void aggregation() throws Exception {
        History.Batch hr = new History.Batch("test", "hr", DAY, END, 0);
        for (long t : new long[]{DAY + 1799, DAY, DAY, DAY + 1800, DAY - 1, END}) {
            hr.point(t, t, 0, "A", 60);
        }
        for (double bad : new double[]{0, -1, 301, 33.5, Double.NaN}) hr.point(DAY + 10, DAY + 10, 0, "A", bad);
        hr.point(DAY + 1, DAY + 1, 70000, "A", 80);
        hr.finish();
        check(hr.records.size() == 2 && hr.samples == 3 && hr.skipped == 9, "HR bounds and duplicate");
        History.Record first = hr.records.get(0);
        check(first.id.equals("test-0-hr-" + DAY + "-" + (DAY + 1799)), "inclusive range client ID");
        check(first.start == DAY - 1 && first.end == DAY + 1800, "edge sample handling");
        check(first.samples.get(0).time == DAY && first.samples.get(1).time == DAY + 1799, "sorted HR");
        for (String type : Arrays.asList("step", "calorie")) {
            History.Batch batch = new History.Batch("test", type, DAY, END, 0);
            double unit = "step".equals(type) ? 1 : 0.125;
            batch.point(DAY, DAY, 0, "A", 20 * unit);
            batch.point(DAY + 60, DAY + 60, 0, "A", 10 * unit);
            batch.point(DAY, DAY, 0, "B", 26 * unit);
            batch.point(DAY + 1800, DAY + 1800, 0, "B", 45 * unit);
            batch.point(END, END, 0, "B", 12 * unit);
            batch.finish();
            check(batch.records.size() == 2 && batch.records.get(0).value == 30 * unit
                    && batch.records.get(1).value == 45 * unit, type + " multi-device max");
        }
        History.Batch oxygen = new History.Batch("test", "spo2", DAY, END, 0);
        for (double v : new double[]{0, 105, 97, 96}) oxygen.point(DAY, DAY, -18000, "A", v);
        oxygen.finish();
        check(oxygen.records.size() == 1 && oxygen.skipped == 3, "oxygen validation");
        check(oxygen.records.get(0).id.equals("test-0-spo2-" + DAY + "--18000"), "signed offset ID");
        History.Batch sleep = new History.Batch("test", "sleep", DAY, END, 0);
        long bed = DAY - 3600, wake = DAY + 7200;
        sleep.sleep(bed, bed, wake, 0, Arrays.asList(new History.Stage(DAY, wake, 4),
                new History.Stage(bed, DAY, 5), new History.Stage(bed, bed, 2),
                new History.Stage(bed + 1, DAY + 5, 2), new History.Stage(wake, wake + 1, 1)));
        sleep.sleep(bed, bed, wake, 0, null);
        sleep.sleep(DAY, DAY, END, 0, null);
        sleep.sleep(DAY, DAY, wake + 60, 0, null);
        sleep.finish();
        check(sleep.records.size() == 1 && sleep.skipped == 3, "sleep boundaries and overlap");
        History.Record session = sleep.records.get(0);
        check(session.start == bed && session.end == wake && session.stages.size() == 2
                && session.stages.get(0).type == 5, "sleep stages and midnight");
        check(session.id.equals("test-0-sleep-" + bed + "-" + (bed + 1799)), "sleep ID uses row time");
    }

    private static final class Fixture implements History.Source, History.Writer {
        final Path dir = Files.createTempDirectory("history-test-");
        final Map<String, History.Record> accepted = new HashMap<>();
        final List<Integer> sizes = new ArrayList<>();
        Clock clock = Clock.fixed(Instant.ofEpochSecond(END + 1), ZONE);
        String account = "test";
        long start = DAY, increment = 60;
        int rows = 205, value = 96;
        boolean deny, failAfterReceipt;
        Runnable after = () -> {};
        Fixture() throws Exception {}
        HistoryTransfer task() throws Exception { return new HistoryTransfer(this, this, dir, () -> clock); }
        public String account() { return account; }
        public String uid() { return "test"; }
        public long first(String type, long until) { return rows == 0 ? until : start; }
        public void read(String type, long from, long until, History.Sink sink) throws Exception {
            for (int i = 0; i < rows; i++) {
                long t = start + i * increment;
                if (t >= from && t < until) sink.point(t, t, 28800, "watch", value);
            }
        }
        public void checkPermission(String type) throws History.Failure {
            if (deny) throw new History.Failure("未授权");
        }
        public void write(List<History.Record> records) throws Exception {
            sizes.add(records.size());
            for (History.Record record : records) accepted.put(record.id, record);
            after.run();
            if (failAfterReceipt) throw new History.Failure("回执丢失");
        }
    }

    private static void pauseAndRetry() throws Exception {
        Fixture f = new Fixture();
        HistoryTransfer first = f.task();
        fails(() -> first.write(false, QUIET), "预览");
        String summary = first.preview(0, END, Arrays.asList("spo2", "spo2"), QUIET);
        check(first.hasRecords() && summary.contains("205 条") && f.accepted.isEmpty()
                && f.task().pending() == null, "read-only preview");
        f.after = first::pause;
        check(first.write(false, QUIET).contains("已暂停") && f.accepted.size() == 100, "pause after ack");
        HistoryTransfer second = f.task();
        check(second.pending().contains("100 / 205"), "persisted progress");
        f.after = () -> {};
        f.failAfterReceipt = true;
        fails(() -> second.write(true, QUIET), "回执丢失");
        HistoryTransfer third = f.task();
        check(third.pending().contains("100 / 205") && f.accepted.size() == 200, "uncertain batch not advanced");
        f.failAfterReceipt = false;
        third.write(true, QUIET);
        check(f.sizes.equals(Arrays.asList(100, 100, 100, 5)), "only outstanding batches retried");
        check(f.accepted.size() == 205 && f.task().pending() == null, "stable replay and clear");
        HistoryTransfer repeat = f.task();
        repeat.preview(DAY, END, Collections.singletonList("spo2"), QUIET);
        repeat.write(false, QUIET);
        check(f.accepted.size() == 205, "repeat is idempotent in ID-keyed sink");
    }

    private static void guards() throws Exception {
        Fixture f = new Fixture();
        HistoryTransfer t = f.task();
        List<String> types = Collections.singletonList("spo2");
        fails(() -> t.preview(DAY, END + 1, types, QUIET), "日期");
        fails(() -> t.preview(END, DAY, types, QUIET), "日期");
        fails(() -> t.preview(DAY, END, Collections.emptyList(), QUIET), "类型");
        f.rows = 0;
        t.preview(0, END, types, QUIET);
        check(!t.hasRecords(), "empty source");
        f.rows = 205;
        t.preview(DAY, END, types, QUIET);
        f.deny = true;
        fails(() -> t.write(false, QUIET), "未授权");
        f.deny = false;
        f.account = "changed";
        fails(() -> t.write(false, QUIET), "账号");
        f.account = "test";
        f.value = 95;
        fails(() -> t.write(false, QUIET), "已变化");
        check(f.accepted.isEmpty(), "same count, changed values rejected");
        f.account = "changed";
        check(f.task().pending() == null, "account isolation");
        f.account = "test";
        HistoryTransfer resume = f.task();
        check(resume.pending() != null, "old account still resumable");
        f.clock = Clock.fixed(Instant.ofEpochSecond(END + 86400), ZoneId.of("UTC"));
        fails(() -> resume.write(true, QUIET), "时区");
    }

    private static void ranges() throws Exception {
        Fixture f = new Fixture();
        ZoneId zone = ZoneId.of("America/New_York");
        LocalDate finish = LocalDate.of(2025, 3, 11);
        long until = finish.atStartOfDay(zone).toEpochSecond();
        f.start = finish.minusDays(9).atStartOfDay(zone).toEpochSecond();
        f.clock = Clock.fixed(Instant.ofEpochSecond(until), zone);
        f.increment = 1800;
        f.rows = 500;
        HistoryTransfer t = f.task();
        String preview = t.preview(0, until, Collections.singletonList("hr"), QUIET);
        check(preview.contains("430 个采样点"), "9 days crossing DST, aligned windows");
        t.write(false, QUIET);
        check(f.accepted.size() == 430 && Collections.max(f.sizes) <= 100, "multi-window write");
        Fixture replaced = new Fixture();
        HistoryTransfer a = replaced.task();
        a.preview(DAY, END, Collections.singletonList("spo2"), QUIET);
        replaced.after = a::pause;
        a.write(false, QUIET);
        HistoryTransfer b = replaced.task();
        b.pending();
        b.preview(DAY, END, Collections.singletonList("hr"), QUIET);
        replaced.after = () -> {};
        b.write(false, QUIET);
        check(replaced.accepted.size() == 107 && replaced.task().pending() == null, "new plan replaces cursor");
        Fixture dense = new Fixture();
        dense.rows = 18000;
        dense.increment = 1;
        HistoryTransfer highFrequency = dense.task();
        highFrequency.preview(DAY, END, Collections.singletonList("hr"), QUIET);
        highFrequency.write(false, QUIET);
        check(dense.sizes.equals(Arrays.asList(5, 5)), "bound high-frequency payloads");
    }

    private static void heartPreview() throws Exception {
        Fixture f = new Fixture();
        f.rows = 288;
        f.increment = 300;
        HistoryTransfer task = f.task();
        String result = task.preview(DAY, END, Collections.singletonList("hr"), QUIET);
        check(result.contains("48 条（288 个采样点）"), "heart preview counts windows and samples separately");
        f.rows = 3;
        f.increment = 0;
        result = task.preview(DAY, END, Collections.singletonList("hr"), QUIET);
        check(result.contains("1 条（1 个采样点）") && result.contains("跳过 2 条"), "same-second duplicates");
        check(result.contains("同秒重复 2 条") && result.contains("其他无效明细 0 条"), "heart skip reason");
        check(f.sizes.isEmpty() && f.task().pending() == null, "repeated previews leave no writes or checkpoints");
    }

    public static void main(String[] args) throws Exception {
        aggregation();
        pauseAndRetry();
        guards();
        ranges();
        heartPreview();
        System.out.println("History tests passed: " + checks + " checks");
    }
}
