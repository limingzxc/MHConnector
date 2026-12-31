package com.operit.mhconnector;

import android.content.Context;
import android.content.pm.PackageManager;
import android.health.connect.HealthConnectException;
import android.health.connect.HealthConnectManager;
import android.health.connect.HealthPermissions;
import android.health.connect.InsertRecordsResponse;
import android.health.connect.datatypes.ActiveCaloriesBurnedRecord;
import android.health.connect.datatypes.Device;
import android.health.connect.datatypes.HeartRateRecord;
import android.health.connect.datatypes.Metadata;
import android.health.connect.datatypes.OxygenSaturationRecord;
import android.health.connect.datatypes.Record;
import android.health.connect.datatypes.SleepSessionRecord;
import android.health.connect.datatypes.StepsRecord;
import android.health.connect.datatypes.units.Energy;
import android.health.connect.datatypes.units.Percentage;
import android.os.Looper;
import android.os.OutcomeReceiver;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 仅在 Android 14 及以上使用。由后台任务提交用户确认过的批次。 */
final class HistoryWriter implements History.Writer {
    private final Context context;
    private final HealthConnectManager manager;

    HistoryWriter(Context context) throws History.Failure {
        this.context = context;
        manager = context.getSystemService(HealthConnectManager.class);
        if (manager == null) throw new History.Failure("系统健康数据共享服务不可用");
    }

    @Override public void checkPermission(String type) throws History.Failure {
        String permission;
        switch (type) {
            case "hr": permission = HealthPermissions.WRITE_HEART_RATE; break;
            case "step": permission = HealthPermissions.WRITE_STEPS; break;
            case "spo2": permission = HealthPermissions.WRITE_OXYGEN_SATURATION; break;
            case "sleep": permission = HealthPermissions.WRITE_SLEEP; break;
            case "calorie": permission = HealthPermissions.WRITE_ACTIVE_CALORIES_BURNED; break;
            default: throw new IllegalArgumentException("不支持的补录类型");
        }
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            throw new History.Failure("请先在 Health Connect 授予小米运动健康写入" + History.label(type) + "的权限。");
        }
    }

    @Override public void write(List<History.Record> records) throws Exception {
        if (records.isEmpty()) return;
        if (records.size() > 100) throw new IllegalArgumentException("单批最多补录 100 条记录");
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("补录需要在后台线程运行");
        }
        Set<String> types = new HashSet<>();
        Set<String> pending = new HashSet<>();
        List<Record> batch = new ArrayList<>(records.size());
        for (History.Record item : records) {
            if (types.add(item.type)) checkPermission(item.type);
            if (item.id == null || item.id.isEmpty() || !pending.add(item.id)) {
                throw new IllegalArgumentException("批次中存在缺失或重复的记录标识");
            }
            batch.add(convert(item));
        }

        CompletableFuture<InsertRecordsResponse> result = new CompletableFuture<>();
        manager.insertRecords(batch, Runnable::run,
                new OutcomeReceiver<InsertRecordsResponse, HealthConnectException>() {
                    @Override public void onResult(InsertRecordsResponse response) {
                        result.complete(response);
                    }

                    @Override public void onError(HealthConnectException error) {
                        result.completeExceptionally(error);
                    }
                });
        InsertRecordsResponse response;
        try {
            response = result.get(30, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (TimeoutException timeout) {
            // 已发出的系统请求仍可能成功，调用方应保留断点并复用原标识。
            throw new History.Failure("等待 Health Connect 回执超时，当前批次结果待确认。");
        } catch (ExecutionException failure) {
            HealthConnectException error = (HealthConnectException) failure.getCause();
            throw new History.Failure("Health Connect 写入失败（错误码 " + error.getErrorCode() + "），请稍后重试。");
        }
        if (response == null || response.getRecords().size() != batch.size()) {
            throw new History.Failure("Health Connect 回执数量不符，当前批次结果待确认。");
        }
        for (Record saved : response.getRecords()) {
            if (!pending.remove(saved.getMetadata().getClientRecordId())) {
                throw new History.Failure("Health Connect 回执标识不符，当前批次结果待确认。");
            }
        }
    }

    private static Record convert(History.Record item) {
        // 原应用日常同步采用毫秒时间戳作为版本。补录固定使用最低版本，避免覆盖后续更新。
        Metadata meta = new Metadata.Builder().setClientRecordId(item.id).setClientRecordVersion(0L)
                .setRecordingMethod(Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED)
                .setDevice(new Device.Builder().setManufacturer("xiaomi").build()).build();
        ZoneOffset offset = ZoneOffset.ofTotalSeconds(item.offset);
        Instant start = Instant.ofEpochSecond(item.start);
        if ("spo2".equals(item.type)) {
            return new OxygenSaturationRecord.Builder(meta, start, Percentage.fromValue(item.value))
                    .setZoneOffset(offset).build();
        }
        Instant end = Instant.ofEpochSecond(item.end);
        switch (item.type) {
            case "step":
                if (item.value != (long) item.value) throw new IllegalArgumentException("步数必须是整数");
                return new StepsRecord.Builder(meta, start, end, (long) item.value)
                        .setStartZoneOffset(offset).setEndZoneOffset(offset).build();
            case "calorie":
                return new ActiveCaloriesBurnedRecord.Builder(meta, start, end,
                        Energy.fromCalories(item.value * 1000.0))
                        .setStartZoneOffset(offset).setEndZoneOffset(offset).build();
            case "hr":
                List<HeartRateRecord.HeartRateSample> samples = new ArrayList<>(item.samples.size());
                for (History.Sample point : item.samples) {
                    samples.add(new HeartRateRecord.HeartRateSample(point.bpm, Instant.ofEpochSecond(point.time)));
                }
                return new HeartRateRecord.Builder(meta, start, end, samples)
                        .setStartZoneOffset(offset).setEndZoneOffset(offset).build();
            case "sleep":
                List<SleepSessionRecord.Stage> stages = new ArrayList<>(item.stages.size());
                for (History.Stage stage : item.stages) {
                    stages.add(new SleepSessionRecord.Stage(Instant.ofEpochSecond(stage.start),
                            Instant.ofEpochSecond(stage.end), stage.type));
                }
                return new SleepSessionRecord.Builder(meta, start, end).setStages(stages)
                        .setStartZoneOffset(offset).setEndZoneOffset(offset).build();
            default: throw new IllegalArgumentException("不支持的补录类型");
        }
    }
}
