package com.operit.mhconnector;

/**
 * 模块配置常量 + 跨进程共享定义。
 *
 * 日常同步配置通过 ConfigProvider 从模块进程提供给 com.mi.health:device。
 * 历史补录在小米运动健康主进程内完成，不通过该接口传递健康记录或断点。
 */
public final class Prefs {

    public static final String MODULE_PKG = "com.operit.mhconnector";
    public static final String PREF_NAME = "mhconfig";

    /** 是否启用自动同步 */
    public static final String KEY_ENABLED = "auto_sync_enabled";
    /** 同步间隔（分钟） */
    public static final String KEY_INTERVAL = "sync_interval_min";
    /** 是否同步运动记录 / 报告 */
    public static final String KEY_SYNC_REPORT = "sync_report";

    /** 各数据类型开关 */
    public static final String KEY_TYPE_STEP = "type_step";
    public static final String KEY_TYPE_HR = "type_hr";
    public static final String KEY_TYPE_SPO2 = "type_spo2";
    public static final String KEY_TYPE_CALORIE = "type_calorie";
    public static final String KEY_TYPE_SLEEP = "type_sleep";

    /** 修复非法睡眠片段（start>=end 导致 HC 校验失败） */
    public static final String KEY_FIX_SLEEP = "fix_sleep_stage";

    /** hook 端运行状态（由 hook 写入，UI 只做展示，可能读不到） */
    public static final String KEY_LAST_SYNC = "last_sync_time";

    /** 更新检查源仓库（owner/repo） */
    public static final String KEY_UPDATE_REPO = "update_repo";
    /** 上次检查更新的时间戳 */
    public static final String KEY_LAST_CHECK_UPDATE = "last_check_update";

    // ---- 默认值 ----
    public static final boolean DEF_ENABLED = true;
    public static final int DEF_INTERVAL = 5;
    public static final boolean DEF_SYNC_REPORT = true;
    public static final boolean DEF_TYPE_STEP = true;
    public static final boolean DEF_TYPE_HR = true;
    public static final boolean DEF_TYPE_SPO2 = true;
    public static final boolean DEF_TYPE_CALORIE = true;
    public static final boolean DEF_TYPE_SLEEP = true;
    public static final boolean DEF_FIX_SLEEP = true;

    /** 可选的同步间隔（分钟） */
    public static final int[] INTERVAL_OPTIONS = {1, 2, 5, 10, 15, 30, 60};

    // ---- 开发者信息 ----
    public static final String DEV_NAME = "小新";
    public static final String DEV_GITHUB = "https://github.com/xinger12";
    public static final String DEV_REPO_URL = "https://github.com/xinger12/MHConnector";
    public static final String DEV_BLOG = "blog.xincloud.top";
    public static final String DEV_HOME = "www.xincloud.top";

    /** 当前模块版本，用于更新比较 */
    public static final String VERSION = "1.4.0-beta1";

    private Prefs() {
    }
}
