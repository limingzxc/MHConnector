package com.operit.mhconnector;

import java.util.*;

/** All times and UTC offsets are seconds. The source reads one bounded window at a time. */
final class History {
    static final int WINDOW = 1800;

    interface Source {
        String account() throws Exception;
        String uid();
        long first(String type, long until) throws Exception;
        void read(String type, long from, long until, Sink sink) throws Exception;
    }

    interface Sink {
        void point(long rowTime, long time, int offset, String sid, double value) throws Exception;
        void sleep(long rowTime, long bed, long wake, int offset, List<Stage> stages) throws Exception;
        void skip() throws Exception;
        default void skipHeartTime() throws Exception { skip(); }
    }

    interface Writer {
        void checkPermission(String type) throws Failure;
        void write(List<Record> records) throws Exception;
    }

    /** Only messages constructed by the module are suitable for display. */
    static final class Failure extends Exception {
        Failure(String message) { super(message); }
    }

    static String label(String type) {
        switch (type) {
            case "hr": return "心率";
            case "step": return "步数";
            case "spo2": return "血氧";
            case "sleep": return "睡眠";
            case "calorie": return "活动热量";
            default: throw new IllegalArgumentException();
        }
    }

    static final class Sample {
        final long time, bpm;
        Sample(long time, long bpm) { this.time = time; this.bpm = bpm; }
    }

    static final class Stage {
        final long start, end;
        final int type;
        Stage(long start, long end, int type) {
            this.start = start;
            this.end = end;
            this.type = type;
        }
    }

    static final class Record {
        final String id, type;
        final long start, end;
        final int offset;
        final double value;
        final List<Sample> samples;
        final List<Stage> stages;

        Record(String id, String type, long start, long end, int offset, double value,
               List<Sample> samples, List<Stage> stages) {
            this.id = id;
            this.type = type;
            this.start = start;
            this.end = end;
            this.offset = offset;
            this.value = value;
            this.samples = samples == null ? Collections.emptyList() : samples;
            this.stages = stages == null ? Collections.emptyList() : stages;
        }
    }

    private static final class Bucket {
        final int offset;
        final Map<String, Double> totals = new HashMap<>();
        final Map<Long, Sample> samples = new TreeMap<>();
        Bucket(int offset) { this.offset = offset; }
    }

    // Same UTC half-hour boundaries and inclusive ID end as the daily sync queue.
    private static long bucket(long time) { return time - time % WINDOW; }

    static final class Batch implements Sink {
        private final String type, prefix;
        private final long from, until;
        private final Map<Long, Bucket> buckets = new TreeMap<>();
        private final Set<String> ids = new HashSet<>();
        private final List<Record> sleeps = new ArrayList<>();
        final List<Record> records = new ArrayList<>();
        long skipped, samples, sleepEnd, duplicateHeart, invalidHeartTime;

        Batch(String uid, String type, long from, long until, long sleepEnd) {
            this.type = type;
            this.prefix = uid + "-0-" + type + "-";
            this.from = from;
            this.until = until;
            this.sleepEnd = sleepEnd;
        }

        private String id(long start) { return prefix + start + "-" + (start + WINDOW - 1); }
        private boolean inside(long time) { return time > 0 && time >= from && time < until; }
        private boolean offsetValid(int seconds) { return seconds >= -64800 && seconds <= 64800; }
        @Override public void skip() { skipped++; }
        @Override public void skipHeartTime() { invalidHeartTime++; skip(); }

        @Override public void point(long rowTime, long time, int offset, String sid, double value) {
            if (!inside(rowTime) || !inside(time) || !offsetValid(offset) || !Double.isFinite(value)
                    || value <= 0 || "sleep".equals(type)) {
                skip();
                return;
            }
            if ("spo2".equals(type)) {
                String id = prefix + rowTime + "-" + offset;
                if (value > 100 || !ids.add(id)) { skip(); return; }
                records.add(new Record(id, type, time, time, offset, value, null, null));
                return;
            }
            long start = bucket(rowTime);
            // A partial window must never claim the ID of a complete one.
            if (start < from || start + WINDOW > until || bucket(time) != start) { skip(); return; }
            boolean heart = "hr".equals(type);
            if ((heart && (value > 300 || value != (long) value))
                    || ("step".equals(type) && (value > 1000000 || value != (long) value))
                    || (!heart && (sid == null || sid.isEmpty()))) { skip(); return; }
            Bucket window = buckets.computeIfAbsent(start, key -> new Bucket(offset));
            if (heart) {
                if (window.samples.putIfAbsent(time, new Sample(time, (long) value)) != null) {
                    duplicateHeart++;
                    skip();
                }
            } else {
                window.totals.merge(sid, value, Double::sum);
            }
        }

        @Override public void sleep(long rowTime, long bed, long wake, int offset, List<Stage> stages) {
            if (!"sleep".equals(type) || !inside(wake) || rowTime <= 0 || bed <= 0 || bed >= wake
                    || !offsetValid(offset) || wake - bed > 86400L) { skip(); return; }
            List<Stage> clean = new ArrayList<>();
            if (stages != null) {
                List<Stage> sorted = new ArrayList<>(stages);
                sorted.sort(Comparator.comparingLong(s -> s.start));
                long last = bed;
                for (Stage stage : sorted) {
                    if (stage.start < last || stage.start >= stage.end || stage.end > wake
                            || stage.type < 0 || stage.type > 7) continue;
                    clean.add(stage);
                    last = stage.end;
                }
            }
            sleeps.add(new Record(id(bucket(rowTime)), type, bed, wake, offset, 0, null, clean));
        }

        void finish() {
            sleeps.sort(Comparator.comparingLong((Record r) -> r.end).thenComparingLong(r -> r.start));
            for (Record sleep : sleeps) {
                if (sleep.start < sleepEnd || !ids.add(sleep.id)) { skip(); continue; }
                records.add(sleep);
                sleepEnd = sleep.end;
            }
            for (Map.Entry<Long, Bucket> entry : buckets.entrySet()) {
                long start = entry.getKey(), end = start + WINDOW - 1;
                Bucket window = entry.getValue();
                if ("hr".equals(type)) {
                    List<Sample> list = new ArrayList<>(window.samples.values());
                    // Keep edge samples inside the interval without altering the stable client ID.
                    long min = list.get(0).time, max = list.get(list.size() - 1).time;
                    boolean edge = min == start || max == end;
                    records.add(new Record(id(start), type, edge ? min - 1 : start,
                            edge ? max + 1 : end, window.offset, 0, list, null));
                    samples += list.size();
                } else {
                    double total = Collections.max(window.totals.values());
                    if (total > ("step".equals(type) ? 1000000 : 100000)) { skip(); continue; }
                    records.add(new Record(id(start), type, start, end, window.offset, total, null, null));
                }
            }
        }
    }
}
