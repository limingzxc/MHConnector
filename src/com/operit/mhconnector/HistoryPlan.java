package com.operit.mhconnector;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Keep only the selection, counts and window checksums in the host's private no-backup directory. */
final class HistoryPlan {
    private static final int FORMAT = 1;
    final String account, zone, id;
    final long from, until;
    final List<Window> windows = new ArrayList<>();
    final Map<String, Integer> counts = new LinkedHashMap<>();
    long samples, skipped;
    int total, done;

    HistoryPlan(String account, String zone, long from, long until) {
        this(account, zone, from, until, UUID.randomUUID().toString());
    }

    private HistoryPlan(String account, String zone, long from, long until, String id) {
        this.account = account;
        this.zone = zone;
        this.from = from;
        this.until = until;
        this.id = id;
    }

    static final class Window {
        final String type;
        final long start, end, previousSleepEnd;
        final int size;
        final byte[] digest;

        Window(String type, long start, long end, long previousSleepEnd, int size, byte[] digest) {
            this.type = type;
            this.start = start;
            this.end = end;
            this.previousSleepEnd = previousSleepEnd;
            this.size = size;
            this.digest = digest;
        }
    }

    void add(String type, long start, long end, long previousSleepEnd, History.Batch batch) throws Exception {
        int size = batch.records.size();
        counts.merge(type, size, Integer::sum);
        skipped += batch.skipped;
        samples += batch.samples;
        total += size;
        if (size > 0) windows.add(new Window(type, start, end, previousSleepEnd, size, digest(batch)));
    }

    // Resume may reread the same rows after a sync. Never write a different batch under old consent.
    static byte[] digest(History.Batch batch) throws Exception {
        MessageDigest sum = MessageDigest.getInstance("SHA-256");
        OutputStream discard = new OutputStream() {
            public void write(int b) {}
            public void write(byte[] bytes, int offset, int length) {}
        };
        try (DataOutputStream out = new DataOutputStream(new DigestOutputStream(discard, sum))) {
            for (History.Record record : batch.records) {
                out.writeUTF(record.id);
                out.writeLong(record.start);
                out.writeLong(record.end);
                out.writeInt(record.offset);
                out.writeDouble(record.value);
                out.writeInt(record.samples.size());
                for (History.Sample point : record.samples) {
                    out.writeLong(point.time);
                    out.writeLong(point.bpm);
                }
                out.writeInt(record.stages.size());
                for (History.Stage stage : record.stages) {
                    out.writeLong(stage.start);
                    out.writeLong(stage.end);
                    out.writeInt(stage.type);
                }
            }
        }
        return sum.digest();
    }

    String date(long timestamp) {
        return Instant.ofEpochSecond(timestamp).atZone(ZoneId.of(zone)).toLocalDate().toString();
    }

    String summary() {
        StringBuilder s = new StringBuilder();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            s.append(History.label(e.getKey())).append("  ").append(e.getValue()).append(" 条");
            if ("hr".equals(e.getKey())) s.append("（").append(samples).append(" 个采样点）");
            s.append('\n');
        }
        s.append("共 ").append(total).append(" 条，跳过 ").append(skipped).append(" 条无效或重复数据。");
        if (counts.containsKey("sleep")) s.append("\n睡眠按起床日归属，保留跨夜时段。");
        if (total > 0) s.append("\n按记录标识去重，实际新增数可能更少。请保持小米运动健康在前台。");
        return s.toString();
    }

    /** Write the potentially large manifest once. A tiny, plan-specific cursor advances on receipt. */
    static final class Store {
        private final Path plan, cursor;
        Store(Path directory, String account) {
            if (!account.matches("[a-zA-Z0-9_-]{1,128}")) throw new IllegalArgumentException();
            plan = directory.resolve("mhc-history-" + account + ".plan");
            cursor = plan.resolveSibling(plan.getFileName() + ".progress");
        }

        private interface Write { void put(DataOutputStream out) throws IOException; }

        private static void replace(Path path, Write write) throws IOException {
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                write.put(out);
            }
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }

        void save(HistoryPlan p) throws IOException {
            replace(plan, out -> {
                out.writeInt(FORMAT);
                out.writeUTF(p.account);
                out.writeUTF(p.zone);
                out.writeLong(p.from);
                out.writeLong(p.until);
                out.writeUTF(p.id);
                out.writeLong(p.samples);
                out.writeLong(p.skipped);
                out.writeInt(p.windows.size());
                for (Window w : p.windows) {
                    out.writeUTF(w.type);
                    out.writeLong(w.start);
                    out.writeLong(w.end);
                    out.writeLong(w.previousSleepEnd);
                    out.writeInt(w.size);
                    out.write(w.digest);
                }
            });
        }

        void advance(HistoryPlan p, int done) throws IOException {
            replace(cursor, out -> { out.writeUTF(p.id); out.writeInt(done); });
            p.done = done;
        }

        HistoryPlan load() throws IOException {
            if (!Files.exists(plan)) return null;
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(plan)))) {
                if (in.readInt() != FORMAT) throw new IOException();
                HistoryPlan p = new HistoryPlan(in.readUTF(), in.readUTF(), in.readLong(), in.readLong(), in.readUTF());
                p.samples = in.readLong();
                p.skipped = in.readLong();
                int n = in.readInt();
                if (n < 1 || n > 100000 || p.from < 0 || p.from >= p.until) throw new IOException();
                for (int i = 0; i < n; i++) {
                    String type = in.readUTF();
                    History.label(type);
                    long start = in.readLong(), end = in.readLong(), sleepEnd = in.readLong();
                    int size = in.readInt();
                    if (start < p.from || end > p.until || start >= end || size < 1) throw new IOException();
                    byte[] digest = new byte[32];
                    in.readFully(digest);
                    p.windows.add(new Window(type, start, end, sleepEnd, size, digest));
                    p.counts.merge(type, size, Integer::sum);
                    p.total = Math.addExact(p.total, size);
                }
                if (Files.exists(cursor)) {
                    try (DataInputStream pos = new DataInputStream(Files.newInputStream(cursor))) {
                        if (p.id.equals(pos.readUTF())) p.done = pos.readInt();
                    }
                }
                if (p.done < 0 || p.done > p.total) throw new IOException();
                return p.done == p.total ? null : p;
            }
        }

        void clear() throws IOException {
            Files.deleteIfExists(plan);
            Files.deleteIfExists(cursor);
        }
    }
}
