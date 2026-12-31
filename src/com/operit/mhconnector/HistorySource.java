package com.operit.mhconnector;

import android.content.Context;
import android.database.Cursor;
import android.health.connect.datatypes.SleepSessionRecord.StageType;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 仅在宿主内使用当前登录用户的 Room 实例。游标由本类关闭，数据库由宿主管理。 */
final class HistorySource implements History.Source {
    private static final String FITNESS = "com.xiaomi.fit.fitness.";
    private static final String ITEM = FITNESS + "export.data.item.";
    private static final String ACCOUNT = "com.xiaomi.fitness.account.";
    private static final String REGION = "com.xiaomi.fitness.login.export.";

    private final ClassLoader loader;
    private final Object db, parser;
    private final Method query, fromJson;
    private final String uid, region, digest;
    private final Map<String, Model> models = new HashMap<>();

    HistorySource(Context context) throws Exception {
        loader = context.getClassLoader();
        uid = currentUid();
        region = currentRegion();
        byte[] key = (uid + "\0" + region).getBytes(StandardCharsets.UTF_8);
        digest = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(key));

        Class<?> fitness = loader.loadClass(FITNESS + "persist.db.FitnessDatabase");
        Object companion = fitness.getField("Companion").get(null);
        db = companion.getClass().getMethod("getInstance").invoke(companion);
        query = loader.loadClass("androidx.room.RoomDatabase")
                .getMethod("query", String.class, Object[].class);
        Class<?> utils = loader.loadClass(FITNESS + "persist.utils.FitnessPersistUtils");
        parser = utils.getField("INSTANCE").get(null);
        fromJson = utils.getMethod("fromJson", String.class, Class.class);
        account();
    }

    private Object manager(Class<?> type, String extension) throws Exception {
        Object companion = type.getField("Companion").get(null);
        return loader.loadClass(extension).getMethod("getInstance", companion.getClass())
                .invoke(null, companion);
    }

    private String currentUid() throws Exception {
        Class<?> type = loader.loadClass(ACCOUNT + "manager.AccountManager");
        Object account = manager(type, ACCOUNT + "extensions.AccountManagerExtKt");
        if (Boolean.TRUE.equals(type.getMethod("isLogin").invoke(account))) {
            String id = (String) type.getMethod("getUserId").invoke(account);
            if (id != null && !id.trim().isEmpty()) return id;
        }
        throw new History.Failure("请先登录小米运动健康");
    }

    private String currentRegion() throws Exception {
        Class<?> type = loader.loadClass(REGION + "RegionManager");
        Object manager = manager(type, REGION + "RegionExtKt");
        String value = (String) type.getMethod("getCurrentRegion").invoke(manager);
        if (value == null || value.trim().isEmpty()) throw new History.Failure("请先确认小米运动健康的地区");
        return value;
    }

    @Override public String account() throws Exception {
        if (!uid.equals(currentUid()) || !region.equals(currentRegion())) {
            throw new History.Failure("小米账号或地区已切换，请重新预览");
        }
        return digest;
    }

    @Override public String uid() { return uid; }

    // 表名与类型仅从固定映射中取得，宿主字段名或方法不兼容时中止。
    private final class Model {
        final String table;
        final Class<?> item;
        final Method value, time;

        Model(String table, String name, String getter, boolean sample) throws Exception {
            this.table = table;
            item = loader.loadClass(ITEM + name);
            value = getter == null ? null : item.getMethod(getter);
            time = sample ? item.getMethod("getTime") : null;
        }
    }

    private Model model(String type) throws Exception {
        Model model = models.get(type);
        if (model != null) return model;
        switch (type) {
            case "hr": model = new Model("hr_record", "HrItem", "getHr", true); break;
            case "spo2": model = new Model("spo2_record", "Spo2Item", "getSpo2", true); break;
            case "step": model = new Model("step_record", "StepItem", "getSteps", false); break;
            case "calorie": model = new Model("calorie_record", "CaloriesItem", "getCalories", false); break;
            case "sleep": model = new Model("sleep_segment", "SleepSegmentReport", null, false); break;
            default: throw new History.Failure("不支持的补录类型");
        }
        models.put(type, model);
        return model;
    }

    private Object decode(String json, Class<?> item) throws Exception {
        if (json == null || json.isEmpty()) return null;
        try {
            return fromJson.invoke(parser, json, item);
        } catch (InvocationTargetException e) {
            // 只跳过单条无法解析的 JSON。查询、反射和下游回调的错误均向上传递。
            if (e.getCause() instanceof RuntimeException && !(e.getCause() instanceof SecurityException)) return null;
            throw e;
        }
    }

    @Override public long first(String type, long until) throws Exception {
        return scan(type, 1L, until, null);
    }

    @Override public void read(String type, long from, long until, History.Sink sink) throws Exception {
        if (sink == null) throw new IllegalArgumentException();
        scan(type, from, until, sink);
    }

    private long scan(String type, long from, long until, History.Sink sink) throws Exception {
        account();
        Model model = model(type);
        boolean sleep = "sleep".equals(type);
        // 睡眠可跨午夜，向前多查一天，按实际起床时间归属；ID 仍使用原始行时间。
        long lower = Math.max(1L, sleep ? from - 86400L : from);
        String sql = "SELECT time, zoneOffsetInSec, sid, value" + (sleep ? ", isComplete" : "")
                + " FROM " + model.table + " WHERE isDeleted=0 AND time>=? AND time<?"
                + " ORDER BY time, sid, `key`";
        long earliest = until;
        try (Cursor c = (Cursor) query.invoke(db, sql, new Object[] {lower, until})) {
            int count = 0;
            while (c.moveToNext()) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if ((count++ & 63) == 0) account();
                long rowTime = c.getLong(0);
                int offset = c.getInt(1);
                String sid = c.getString(2);
                Object item = decode(c.getString(3), model.item);
                if (item == null) {
                    if (sink != null && rowTime >= from) sink.skip();
                    continue;
                }
                if (sleep) {
                    long wake = (long) model.item.getMethod("getWakeupTime").invoke(item);
                    if (wake <= 0) {
                        if (sink != null && rowTime >= from) sink.skip();
                        continue;
                    }
                    if (wake < from || wake >= until) continue;
                    long bed = (long) model.item.getMethod("getBedTime").invoke(item);
                    Integer version = (Integer) model.item.getMethod("getVersion").invoke(item);
                    int quarters = (int) model.item.getMethod("getTzIn15Min").invoke(item);
                    if (c.getInt(4) == 0 || version == null || version <= 0 || sid == null || sid.isEmpty()
                            || sid.startsWith("hlth.gen_") || bed <= 0 || bed >= wake
                            || wake - bed > 86400L || quarters < -72 || quarters > 72) {
                        if (sink != null) sink.skip();
                        continue;
                    }
                    earliest = Math.min(earliest, wake);
                    if (sink != null) sink.sleep(rowTime, bed, wake, quarters * 900,
                            stages((List<?>) model.item.getMethod("getSleepItems").invoke(item)));
                } else {
                    long time = model.time == null ? rowTime : (long) model.time.invoke(item);
                    double value = ((Number) model.value.invoke(item)).doubleValue();
                    if ("hr".equals(type) && (time < from || time >= until || time <= 0
                            || time / History.WINDOW != rowTime / History.WINDOW)) {
                        if (sink != null) sink.skipHeartTime();
                        continue;
                    }
                    if (time < from || time >= until || time <= 0 || !Double.isFinite(value)
                            || value <= 0 || offset < -64800 || offset > 64800
                            || (model.time == null && (sid == null || sid.isEmpty()))
                            || ("hr".equals(type) && value > 300)
                            || ("spo2".equals(type) && value > 100)
                            || ("step".equals(type) && value > 1000000)
                            || ("calorie".equals(type) && value > 100000)) {
                        if (sink != null) sink.skip();
                        continue;
                    }
                    earliest = rowTime;
                    if (sink == null) break;
                    sink.point(rowTime, time, offset, sid, value);
                }
            }
        }
        account();
        return earliest;
    }

    private List<History.Stage> stages(List<?> items) throws Exception {
        List<History.Stage> result = new ArrayList<>();
        if (items == null || items.isEmpty()) return result;
        Class<?> item = loader.loadClass("com.xiaomi.fit.data.common.data.daily.SleepStateItem");
        Method start = item.getMethod("getStartTime"), end = item.getMethod("getEndTime");
        Method state = item.getMethod("getSleepState");
        for (Object stage : items) {
            if (stage == null) continue;
            int type;
            switch ((int) state.invoke(stage)) {
                case 2: type = StageType.STAGE_TYPE_SLEEPING_DEEP; break;
                case 3: type = StageType.STAGE_TYPE_SLEEPING_LIGHT; break;
                case 4: type = StageType.STAGE_TYPE_SLEEPING_REM; break;
                case 5: type = StageType.STAGE_TYPE_AWAKE; break;
                default: type = StageType.STAGE_TYPE_UNKNOWN;
            }
            // History.Batch 统一整理阶段顺序、越界和重叠。
            result.add(new History.Stage((long) start.invoke(stage), (long) end.invoke(stage), type));
        }
        return result;
    }
}
