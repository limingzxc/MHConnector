# MH HealthConnect

> 为**小米运动健康（中国区）**补回 **Health Connect** 数据同步能力，支持自动周期同步和手动补录历史明细。

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-LSPosed%20%7C%20Xposed-blue)](https://github.com/LSPosed/LSPosed)
[![Android](https://img.shields.io/badge/Android-5.0%2B-green)](https://developer.android.com)

---

## 手动补录历史数据（1.4.0-beta1）

本分支基于 [xinger12/MHConnector](https://github.com/xinger12/MHConnector) 1.3.7。历史补录面向 **Android 14 及以上**，按小米运动健康 **3.62.0** 的本地数据结构适配。已在 Android 16 和 NPatch 动态模块模式下验证独立预览版的启动、单日心率读取及独立补录版的单日心率写入，并在 Health Connect 中核对记录来源与采样时间。其他数据类型的实际写入、重复执行去重及暂停恢复仍待真机验证；分批写入与断点恢复已用模拟数据测试。

### 只查看本机历史明细

「MH 历史预览」使用独立包名 `com.operit.mhconnector.history`，可与 1.3.7 共存。它只统计本地明细，不包含 Health Connect 写入器、自动同步定时器或配置服务，也不读取已有补录断点。原模块的日常同步仍按原设置运行。

1. 安装独立预览 APK。若小米运动健康已用 NPatch 动态管理，进入 NPatch 的「管理」→「应用」→「小米运动健康」→「模块作用域」。保留原模块，勾选「MH 历史预览」并点右下角的对勾保存。
2. 强行停止小米运动健康，再从桌面打开「MH 历史预览」。选好日期和类型后点「只读预览」。无需为预览修改健康权限。
3. 心率按半小时分组，每组最多生成一条记录。要核对心率明细数量，请看括号内的采样点数。同秒重复采样、无效值、采样时间与存储时间分属不同时段的明细会被跳过。预览不会查询 Health Connect 已有数据。

独立预览版没有写入按钮。

### 保留 1.3.7 并独立补录

当原模块签名与本机构建签名不一致时，可安装「MH 历史补录」（`com.operit.mhconnector.backfill`）。它只在小米运动健康主进程中提供手动补录入口，不接管原模块的定时同步，不需要卸载原模块。它和「MH 历史预览」分别使用自己的桌面入口。预览版的长按入口仍然只读。

1. 在 NPatch 的小米运动健康「模块作用域」中，保留原有选择并额外勾选「MH 历史补录」，保存并重启小米运动健康。
2. 打开桌面「MH 历史补录」。若只切换到了原有界面，可强行停止小米运动健康后，直接点补录图标冷启动。
3. 确认小米运动健康有对应类型的 Health Connect 写入权限。先在 Health Connect 检查目标日期的已有记录，再按下方步骤 3、4 预览并确认。仅打开模块或预览不会写入。

若改用 1.4 完整版，请先取消勾选独立预览与补录模块。独立补录和完整版共用宿主中的补录进度，请避免同时运行。

### 用完整版补录

1. 先在小米运动健康中同步手环，确认历史日期下能看到明细，并在 Health Connect 中为小米运动健康授予对应的写入权限。
2. 打开模块首页的「历史数据补录」→「打开小米运动健康补录」。若系统只切换到原有页面，可在小米运动健康「我的」→「三方数据管理」中长按页面标题。备用入口需要页面使用可识别且未占用长按的标题。
3. 建议先保留默认的「昨天」和「心率」，点击「只读预览」。也可以选最近 7、30、90 天、全部本地历史或自定义起止日期，均不含今天。类型包括步数、心率、血氧、活动热量和睡眠。
4. 核对预览，勾选同意并点击「确认写入」。保持小米运动健康在前台。完成后在 Health Connect 选择对应日期，检查数据来源和采样时间，再决定是否扩大范围。

### 处理规则与恢复

- 补录只读取当前账号和地区在本机保留的明细。云端汇总、已删除记录、仅手环保存的数据和运动报告不在范围内。睡眠按起床日归属，可跨午夜，筛选已完成、有设备版本且未标为手机自算的记录。
- 步数和活动热量按 UTC 半小时划分，先按设备分别求和，再取最大值。心率按同样的窗口汇集多个采样点。只覆盖半个窗口的日期边界会跳过该窗口，避免覆盖整段的记录标识。血氧逐条处理。
- 心率记录为兼容边界校验，必要时会将区间设为首个采样点前 1 秒至末个采样点后 1 秒，采样时间保持不变。午夜开始的记录可能在 Health Connect 中列到前一天的 23:59 下；核对全天记录时，请同时查看前一天末尾并点开采样明细。
- 写入使用小米日常同步的客户端标识格式和最低版本号。重试复用原标识。预览不查询 Health Connect 已有数据，处理数包含系统已去重的记录，不能当作新增数。来自其他应用或不同标识的记录可能仍然重叠。
- 点击「暂停」可在当前批次结束后停止。再次打开时选择「查看并继续上次补录」，核对后继续。回执不完整或超时会保留断点。切换账号、地区、时区或待写入的明细发生变化时，须重新核对。确认新任务会替换同一账号和地区的旧断点，已写入的数据会保留。
- 补录在小米运动健康主进程中执行，独立于自动同步开关。只在宿主私有、免备份目录保存进度、范围、计数及校验摘要，完成后清除。明细不会经过配置 Provider，也不会写回小米的数据库或同步队列。

**安装提醒**　自行构建的 APK 使用本地调试签名。与已安装模块签名不一致时无法直接覆盖。使用 NPatch 内嵌模块的安装方式还需要更新内嵌模块。请保留原应用和数据，避免为尝试测试版而卸载小米运动健康或清空数据。

## 📖 项目简介

小米运动健康（Mi Fitness）在中国区版本中，**默认不接入 Health Connect**。即使你手动授予了 HC 写入权限，数据也永远不会真正写入——因为 App 内部有一段硬编码的地区判断，中国区直接跳过整个同步流程。

本项目是一个 Xposed / LSPosed 模块，在**保持中国区**（不影响手环连接、配网、账号等功能）的前提下：

- ✅ 让"三方数据管理"页面显示 Health Connect 入口
- ✅ 放行 HC 同步链路，数据真正写入 Health Connect
- ✅ 自动周期同步，无需手动打开 App
- ✅ 可视化管理界面，可调同步频率、数据类型

---

## 🔍 问题根因

### 为什么国区永远不同步？

反编译 `com.mi.health` 3.59.2 后，可以在 `classes12.dex` 找到完整的 HC 同步实现（`StepSyncBiz`、`HrSyncBiz`、`SleepSyncBiz`、`CalorieSyncBiz`、`Spo2SyncBiz`、`HealthConnectSyncUtils`、`HealthConnectDBTriggerUtils`）。

**代码没有阉割，但启动条件被写死了。** 入口在：

```
com.xiaomi.fitness.repo.healthconnect.HealthConnectComponent.checkAndStartSync
      @ComponentTask(processName = ":device")
```

其内部协程 `HealthConnectComponent$checkAndStartSync$1` 的逻辑：

```java
boolean isInland     = RegionExtKt.isInland(RegionManager.getInstance());
boolean isHcInstalled = AccessManager.isHealthConnectInstalled(context);

if (!isInland && isHcInstalled) {
    HealthConnectDBTriggerUtils.INSTANCE.updateTriggersIfNeeded();   // 安装 DB 触发器
    HealthConnectSyncUtils.INSTANCE.syncDailyRecords(
        listOf("step", "hr", "spo2", "calorie", "sleep"));
    HealthConnectSyncUtils.INSTANCE.syncReport();
    HealthConnectDataSyncedReceiver.Companion.register();
} else {
    Logger.i("HealthConnectComponent", "main land do not use health connect!!");
}
```

国区 `isInland == true`，所以**永远走 else 分支**——连数据库触发器都不会安装。这就是为什么权限给了也白给：整条链路压根没启动。

### 为什么必须手动打开 App？

App 原生有一个自动同步机制：`HealthConnectDataSyncedReceiver` 监听三个广播来触发同步。

但发送方 `SummarySyncManager` 用的是 **`LocalBroadcastManager`**（混淆名 `Ljzf`）：

```java
Ljzf.sendBroadcast(intent);  // 进程内本地广播，出不了进程
```

所以进程一旦被回收，或者 App 没在前台，广播根本收不到 —— 必须点开 App 才能触发。

---

## ✨ 解决方案

### 1. 只放行 HC 链路，不伪造地区

直接改 `isInland` 全局返回 `false` 会带来灾难性后果：手环配对、账号区域、NFC、隐私设置全部出问题。

本模块的做法是 **hook `RegionExtKt.isInland`，但用调用栈前缀做精准过滤**：

```java
if (cn.startsWith("com.xiaomi.fitness.repo.healthconnect")
        || cn.startsWith("com.xiaomi.fit.fitness.remote.FitnessDataRemoteImpl")) {
    param.setResult(Boolean.FALSE);   // 只有 HC 链路看到"外区"
}
```

整个 APK 里 `isInland` 共有 **38 个调用点**（`mine` 15 个、`about` 6 个、`nfc` 4 个……），其余 37 处全部保持国区语义不变。

验证方式：hook 生效后 App 自己的日志会打印

```
init hc info:false - cn - true
              ↑         ↑
        被 hook 放行   地区仍然是 cn
```

地区是 `cn`，手环连接正常，只有 HC 那条路径"看起来像外区"。

### 2. 主动轮询替代失效的广播

在 `:device` 进程里起一个独立的 `HandlerThread` 定时器，绕过 `LocalBroadcastManager` 直接调用：

```java
HealthConnectSyncUtils.INSTANCE.syncDailyRecords(types);
HealthConnectSyncUtils.INSTANCE.syncReport();
```

这些方法内部自己切 `Dispatchers.IO` 起协程，不阻塞我们自己的线程。

`BaseSyncBiz` 每轮查询最近 **7 天**（`0x93a80` 秒）已进入同步队列的待处理记录。未进入队列的旧明细需要单独补录。

### 3. 触发器的时间阈值

有一个细节值得说明。App 安装触发器时生成的 SQL 带时间条件：

```sql
CREATE TRIGGER _trigger_health_connect_step_insert
AFTER INSERT ON step_record
FOR EACH ROW
WHEN new.isDeleted = 0 AND new.time >= 1796119881   -- 安装那一刻的时间戳
BEGIN
  INSERT INTO health_connect_sync_info (...) VALUES (...);
END
```

这是 App 自己的设计——避免首次启用时一次性灌入几万条历史数据。

自动同步从触发器启用后捕获符合时间条件的新记录。启用前的历史明细可从模块首页手动预览和补录。

---

## 📱 功能

### 主界面

- **运行状态**：实时显示自动同步是否运行、同步间隔、上次同步时间
- **同步设置**
  - 自动同步开关
  - 同步间隔（1 / 2 / 5 / 10 / 15 / 30 / 60 分钟）
  - 运动记录同步开关
- **数据类型开关**：步数、心率、血氧、卡路里、睡眠，可单独开关
- **版本更新**
  - 更新源可自定义为任意 GitHub 仓库（`owner/repo` 或完整 URL）
  - 检查更新、打开发布页
- **关于**：模块版本、支持版本、工作方式

### 开发者页面

展示开发者信息、个人博客、个人主页、GitHub 仓库等链接。

---

## 🔧 技术实现细节

### 跨进程配置传递

UI 运行在 `com.operit.mhconnector` 进程，hook 运行在 `com.mi.health:device` 进程，两个应用 uid 不同，无法直接读对方的 `SharedPreferences`。

传统做法是 `XSharedPreferences` + `MODE_WORLD_READABLE`，但**从 Android 7.0 (API 24) 起该 mode 已被彻底禁用**，调用直接抛异常：

```
java.lang.SecurityException: MODE_WORLD_READABLE no longer supported
```

所以本模块改用 **ContentProvider** 的 `call()` 做跨进程配置读取：

```
content://com.operit.mhconnector.config
  ├─ call("get_config")           → Bundle 全部配置
  └─ call("set_last_sync", ts)    → hook 回写同步时间给 UI
```

hook 端通过 `createPackageContext` 拿到模块 Context 后调用。每轮同步前都会刷新一次配置，所以**改完设置无需重启进程**。

### 模块不需要重启即可改设置

因为配置是每轮同步时重新拉的：

```java
refreshConfig(ctx);                    // 每轮先刷新
int interval = getInt(KEY_INTERVAL, 5); // 读到最新值
if (getBool(KEY_ENABLED, true)) {
    doAutoSync(ctx, cl, interval);
}
```

---

## 📦 安装

### 前置要求

- 已 root 的 Android 设备（推荐 KernelSU / Magisk）
- 已安装 [LSPosed](https://github.com/LSPosed/LSPosed)（Xposed API 82+）
- 小米运动健康 **中国区** 版本（测试于 3.59.2）

### 步骤

1. 下载 `MHConnector-x.x.x.apk` 并安装
2. 打开 **LSPosed 管理器** → 模块 → 启用 **MH HealthConnect**
3. 在作用域中勾选 **小米运动健康**（`com.mi.health`）
4. 强制停止小米运动健康（或重启手机）
5. 打开小米运动健康 → 我的 → 三方数据管理 → 应能看到 **Health Connect** 条目
6. 进入并授予写入权限
7. 打开本模块的 App 图标，按需要调整同步设置

### 验证是否生效

查看 logcat：

```bash
adb logcat | grep MHConnector
```

正常应该看到：

```
MHConnector isInland -> false (health connect path)
HealthConnectComponent: init hc info:false - cn - true
HealthConnectDBTriggerUtils: add trigger: _trigger_health_connect_step_insert
MHConnector autoSync triggered: types=[step, hr, spo2, calorie, sleep] report=true interval=5min
```

---

## 🏗️ 从源码构建

使用 JDK 17、Android SDK Platform 34 及以上和包含 `core-lambda-stubs.jar`、D8、apksigner 的 Build Tools。脚本自动选择已安装的工具版本，默认在 `build/` 生成本地调试密钥。请妥善保留密钥和密码文件，以后使用同一签名更新。

```bash
# Linux / Bash，提前设置 ANDROID_HOME
./build.sh
# 只构建独立预览版
./build.sh --preview-only
# 只构建独立手动补录版
./build.sh --history-only
```

```powershell
# Windows PowerShell 7.4+
./build.ps1
# 只构建独立预览版
./build.ps1 -PreviewOnly
# 只构建独立手动补录版
./build.ps1 -HistoryOnly
```

输出目录为 `out/`，完整版、独立预览版和独立手动补录版分别为 `MHConnector-1.4.0-beta1.apk`、`MHHistory-1.0-preview.apk` 和 `MHBackfill-1.0-beta1.apk`。可在项目根目录独立运行以下 JVM 测试（无需手机）。

```sh
javac --release 8 -encoding UTF-8 -d build/pure src/com/operit/mhconnector/History.java src/com/operit/mhconnector/HistoryPlan.java src/com/operit/mhconnector/HistoryTransfer.java tests/HistoryTest.java
java -cp build/pure com.operit.mhconnector.HistoryTest
# 构建独立预览版后，检查入口类及写入、定时同步相关依赖是否被排除
java tests/PreviewApkTest.java out/MHHistory-1.0-preview.apk
# 独立补录版包含写入器，排除自动同步及配置服务
java tests/PreviewApkTest.java out/MHBackfill-1.0-beta1.apk --history-only
```

构建流程：

```
aapt2 compile → aapt2 link → javac → d8 → 打包 assets/xposed_init → zipalign → apksigner
```

**依赖文件准备：**

| 文件 | 说明 |
|------|------|
| `libs/api-82.jar` | 已随仓库提供，Xposed API |
| `d8.jar` | 直接使用 Android SDK 的 `build-tools/*/lib/d8.jar` |
| `android.jar` | 使用 Android SDK 的 `platforms/android-XX/android.jar` |

> ⚠️ **注意**：`assets/xposed_init` 必须位于 APK 的 `assets/` 目录下，否则 LSPosed 无法识别模块入口类。如果打包后 LSPosed 列表里看不到模块，优先检查这一点。

---

## 📂 项目结构

```
mhconnector/
├── AndroidManifest.xml
├── build.sh / build.ps1              # 无 Gradle 构建脚本
├── tests/HistoryTest.java            # 历史补录 JVM 测试
├── preview/                          # 独立只读模块的入口、清单和共享源码列表
├── backfill/                         # 独立手动补录模块的入口和清单
├── assets/
│   └── xposed_init                   # Xposed 入口声明
├── res/
│   ├── values/strings.xml
│   └── mipmap-hdpi/ic_launcher.png
├── libs/
│   └── api-82.jar                    # Xposed API
└── src/com/operit/mhconnector/
    ├── MainHook.java                 # 核心 Hook 逻辑
    ├── MainActivity.java             # 主界面
    ├── History*.java                 # 补录界面、数据读取、转换、断点和写入
    ├── DeveloperActivity.java        # 开发者页面
    ├── ConfigProvider.java           # 跨进程配置 Provider
    ├── UpdateChecker.java            # GitHub 更新检查
    └── Prefs.java                    # 配置常量
```

---

## ⚠️ 已知限制

| 限制 | 说明 |
|------|------|
| **历史数据需要手动补录** | 补录范围取决于本机仍保留的明细及对应写入权限 |
| **进程死亡时停止** | `:device` 进程被杀后定时器停止；手环蓝牙服务通常会重新拉起进程并自动恢复 |
| **版本兼容性** | 原项目测试版本为 3.59.2，补录按 3.62.0 适配，其他版本的内部接口可能有变化 |
| **不是官方功能** | 通过 Hook 实现，App 更新后可能失效 |

---

## 🔐 隐私说明

- 本模块**不收集任何数据**，不上传任何信息
- 唯一的网络请求是**检查更新**时访问 GitHub API（`api.github.com`），且仅在你手动点击"检查更新"时触发
- 所有健康数据始终留在你的设备和 Health Connect 中

---

## 🙏 致谢

- [LSPosed](https://github.com/LSPosed/LSPosed) — 优秀的 Xposed 框架实现
- Android 逆向工具链：`apktool`、`jadx`、`d8`

---

## 📄 License

[MIT](LICENSE)

---

## 👤 作者

**小新**

- 博客：[blog.xincloud.top](https://blog.xincloud.top)
- 主页：[www.xincloud.top](https://www.xincloud.top)
- GitHub：[@xinger12](https://github.com/xinger12)

---

<p align="center">
  <sub>如果这个项目帮到了你，欢迎点个 ⭐ Star</sub>
</p>
