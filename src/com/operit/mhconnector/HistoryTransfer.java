package com.operit.mhconnector;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/** Serialized by HistoryDialog's worker. Only pause() is called from the UI thread. */
final class HistoryTransfer {
    interface Listener { void onProgress(String message); }

    private final History.Source source;
    private final History.Writer writer;
    private final HistoryPlan.Store store;
    private final Supplier<Clock> clock;
    private final String account;
    private HistoryPlan preview, pending;
    private volatile boolean paused;

    HistoryTransfer(History.Source source, History.Writer writer, Path directory, Supplier<Clock> clock)
            throws Exception {
        this.source = source;
        this.writer = writer;
        this.clock = clock;
        account = source.account();
        store = new HistoryPlan.Store(directory, account);
    }

    void pause() { paused = true; }
    boolean hasRecords() { return preview != null && preview.total > 0 && !paused; }

    String pending() {
        try {
            pending = store.load();
        } catch (IOException | RuntimeException e) {
            // A damaged cursor is never executed. A new confirmed preview can replace it.
            pending = null;
        }
        if (pending == null || !account.equals(pending.account)) return null;
        return pending.date(pending.from) + " 至 " + pending.date(pending.until - 1) + "\n"
                + pending.summary() + "\n已处理 " + pending.done + " / " + pending.total + " 条";
    }

    private static long today(Clock clock) {
        return LocalDate.now(clock).atStartOfDay(clock.getZone()).toEpochSecond();
    }

    private void verify(HistoryPlan p) throws Exception {
        Clock now = clock.get();
        if (!account.equals(p.account) || !account.equals(source.account())) {
            throw new History.Failure("小米账号或地区已变化，请重新打开补录。");
        }
        if (!p.zone.equals(now.getZone().getId()) || p.until > today(now)) {
            throw new History.Failure("日期或时区已变化，请重新预览。");
        }
    }

    private History.Batch read(String type, long start, long end, long previousSleepEnd) throws Exception {
        History.Batch batch = new History.Batch(source.uid(), type, start, end, previousSleepEnd);
        source.read(type, start, end, batch);
        batch.finish();
        return batch;
    }

    String preview(long from, long until, List<String> types, Listener listener) throws Exception {
        preview = null;
        Clock now = clock.get();
        Set<String> selection = new LinkedHashSet<>(types);
        if (selection.isEmpty() || from < 0 || until > today(now) || from >= until) {
            throw new History.Failure("请选择数据类型和已结束的日期。");
        }
        for (String type : selection) {
            History.label(type);
            writer.checkPermission(type);
        }
        boolean all = from == 0;
        if (all) {
            long first = until;
            for (String type : selection) {
                if (paused) return "已停止预览，未写入数据。";
                first = Math.min(first, source.first(type, until));
            }
            if (first == until) return "本机没有所选类型的历史明细。";
            from = Math.max(0, Instant.ofEpochSecond(first).atZone(now.getZone()).toLocalDate()
                    .atStartOfDay(now.getZone()).toEpochSecond());
        }
        HistoryPlan plan = new HistoryPlan(account, now.getZone().getId(), from, until);
        long skippedHeart = 0, duplicateHeart = 0, invalidHeartTime = 0;
        for (String type : selection) {
            long sleepEnd = 0;
            int days = "hr".equals(type) || "spo2".equals(type) ? 1 : 7;
            // Keep internal boundaries aligned to UTC buckets, including during DST transitions.
            for (long start = from; start < until;) {
                if (paused) return "已停止预览，未写入数据。";
                long end = Math.min(until, start - start % History.WINDOW + days * 86400L);
                listener.onProgress("正在核对" + History.label(type) + "  " + plan.date(start)
                        + "\n已找到 " + plan.total + " 条，跳过 " + plan.skipped + " 条");
                verify(plan);
                History.Batch batch = read(type, start, end, sleepEnd);
                if ("hr".equals(type)) {
                    skippedHeart += batch.skipped;
                    duplicateHeart += batch.duplicateHeart;
                    invalidHeartTime += batch.invalidHeartTime;
                }
                plan.add(type, start, end, sleepEnd, batch);
                sleepEnd = batch.sleepEnd;
                start = end;
            }
        }
        verify(plan);
        if (paused) return "已停止预览，未写入数据。";
        preview = plan;
        String prefix = all ? "本地明细起始日  " + plan.date(from) + "\n" : "";
        String skipped = skippedHeart == 0 ? "" : "\n跳过的心率中，同秒重复 " + duplicateHeart
                + " 条，时间不匹配 " + invalidHeartTime + " 条，其他无效明细 "
                + (skippedHeart - duplicateHeart - invalidHeartTime) + " 条。";
        return prefix + (plan.total == 0 ? "没有可补录的本地明细。\n" : "") + plan.summary() + skipped;
    }

    private String progress(HistoryPlan plan, int failed) {
        return "已处理 " + plan.done + " / " + plan.total + " 条，失败或待确认 " + failed
                + " 条，跳过 " + plan.skipped + " 条无效或重复数据。";
    }

    String write(boolean resume, Listener listener) throws Exception {
        HistoryPlan plan = resume ? pending : preview;
        if (plan == null || plan.total == 0) throw new History.Failure("请先预览补录范围。");
        verify(plan);
        for (String type : plan.counts.keySet()) {
            if (plan.counts.get(type) > 0) writer.checkPermission(type);
        }
        if (paused) return "已暂停，本次未写入数据。";
        if (!resume) store.save(plan);
        preview = pending = null;
        int offset = 0, inFlight = 0;
        try {
            for (HistoryPlan.Window window : plan.windows) {
                int base = offset;
                offset += window.size;
                if (plan.done >= offset) continue;
                if (paused) break;
                verify(plan);
                History.Batch batch = read(window.type, window.start, window.end, window.previousSleepEnd);
                if (batch.records.size() != window.size || !Arrays.equals(window.digest, HistoryPlan.digest(batch))) {
                    throw new History.Failure("本地明细已变化，请重新预览后补录。");
                }
                while (plan.done < offset && !paused) {
                    int first = plan.done - base;
                    int last = batchEnd(batch.records, first);
                    listener.onProgress(History.label(window.type) + "  " + plan.date(window.start)
                            + "\n" + progress(plan, 0));
                    verify(plan);
                    if (paused) break;
                    inFlight = last - first;
                    writer.write(batch.records.subList(first, last));
                    // A missing receipt, timeout or interrupted save replays the same client IDs.
                    store.advance(plan, base + last);
                    inFlight = 0;
                }
            }
        } catch (Exception e) {
            String reason = e instanceof History.Failure ? e.getMessage() : "无法完成当前批次，请检查版本、剩余空间和授权。";
            throw new History.Failure(reason + "\n" + progress(plan, inFlight) + "\n已保留断点。");
        }
        if (plan.done < plan.total) return "已暂停，重新打开补录可继续。\n" + progress(plan, 0);
        store.clear();
        return "补录完成。\n" + progress(plan, 0) + "\n处理数包含系统去重的记录，请在 Health Connect 中核对。";
    }

    // High-frequency heart data can contain thousands of samples in just a few records.
    private static int batchEnd(List<History.Record> records, int first) {
        int end = first, points = 0;
        while (end < records.size() && end - first < 100) {
            History.Record record = records.get(end);
            points += record.samples.size() + record.stages.size();
            if (end > first && points > 10000) break;
            end++;
        }
        return end;
    }
}
