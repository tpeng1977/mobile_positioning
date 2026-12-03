# TRIDENT 1.5.1 · 折返轨迹"采不出来"的定位与修复

- 测试时间：2026-12-03（UTC+8）
- 测试设备：Android 模拟器 emulator-5554（1080×2400，Android 14 / API 34，已 root）
- 被测包：`dev.trident.app`，versionName `1.5.1#20261203-093045`（release，签名包），versionCode `92194245`
- 对照包：修复前 `1.5.0#20261203-081926`
- 数据性质：**步态与转向由 `adb emu sensor` 注入**，只验证链路、采样与绘制；不代表真机定位精度。

> `logs/`、`shots/` 是构建机上的原始证据，不随仓库提交；本文保留结论与复现命令。

## 一、现象

现场反馈：拿手机向前走约 10 m 再退回原位，实采页"轨迹竟然采集不出来"；同时感觉**采样时间间隔偏大**。

复现（注入步态）后确认两个可观测症状：

1. 点数远少于步数：去 21 步 + 回 21 步，只落 **25 点**，CSV 时间戳 1.0–2.0 s 一跳，位置一次跨 3 步（1.4 m）。
2. 去程与回程在世界坐标里几乎完全重合（同一方向上 ±1 m 内的两条线），默认按速度着色时颜色也接近，肉眼就是"一条线"，看起来像没采到回程。

## 二、证据链

| 观察 | 命令 | 结果 |
|---|---|---|
| 主线程被重绘压住 | `adb logcat` | `Choreographer: Skipped 44/55/57/91 frames`、`OpenGLRenderer: Davey! duration=740/936/1562/1622ms` |
| 传感器事件成批到达 | 加 `emit_hz` 头字段 | `imu_hz 50.0` 而 `emit_hz 2.9`（20 步 / 9.35 m / 仅 12 点） |
| 落点挂在发布节拍上 | 读 `LiveEngine.emit()` | `record(nowT())` 只在 `emit()` 内调用；`emit()` 由 `onSensorChanged` 触发，且被 `t - lastEmit >= 0.1` 节流 |
| 回调线程 | 读 `startOnEngine()` | `registerListener(this, it, SENSOR_DELAY_GAME)` **没有给 Handler**，默认落主线程 |

结论：**数据是对的，落点节奏是错的**。轨迹位置来自 PDR 每步推进（VIO 只做速度/航向观测，GNSS 只定原点与测速），所以位移准确；但"什么时候记一个点"由界面发布节拍决定，主线程一卡、传感器一批到，点就被挤成每秒一个。

## 三、根因与修复

**根因 1：传感器回调和界面渲染抢同一个主线程。**
`LiveEngine` 改为独占 `HandlerThread("trident-engine")`：加速度/陀螺/气压、GNSS、`GnssStatus`、VIO 增量全部串到该线程；对 UI 只发布不可变快照，并用 `AtomicBoolean` 合并——主线程来不及处理时后帧覆盖前帧，不排队。`start/stop/clearTrack/setFixedStep/startCalib/finishCalib` 一并投递到引擎线程，`close()` 释放线程；跨线程字段加 `@Volatile`；`csv()/runRecord()/health()/current()` 读快照，消除轨迹 `ArrayList` 的并发遍历。

**根因 2：落点跟着"界面发布"走，应该跟着"步"走。**
在步态事件分支内、`pdrX/pdrY` 推进之后直接 `record(t)`，用的是**传感器事件时间戳**而不是墙钟；`emit()` 内保留 `t - last.t >= 0.5 s && d >= 0.05 m` 的慢走兜底。

**根因 3（修复过程中暴露的次生 bug）：`lastEmit` 没在每次开始时清零。**
同一会话里第二次及以后的采集沿用上一段的发布时钟，`t - lastEmit >= 0.1` 在开头几十秒恒为假：HUD 像卡住，`emit_hz` 读数 0.8。已在 `startOnEngine()` 重置。

**可读性修复**：`LivePath3D` 默认按**时间进度**着色（青 → 琥珀），新增 9 枚沿行进方向的 V 形箭头与 `色:时间 / 色:速度` 切换；面板说明改为"每步一点（≥0.35 m），慢走每 0.5 s 补一点"。

## 四、复现命令

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
function S($v){ & $adb -s emulator-5554 emu sensor set acceleration $v | Out-Null }
function Step(){ S "0:10.40:0.81"; Start-Sleep -Milliseconds 300; S "0:9.23:0.81"; Start-Sleep -Milliseconds 320 }

# 1) 静止基线（否则步态检测器把残余加速度当步）
S "0:9.23:0.81"
# 2) 界面点"开始采集"
& $adb -s emulator-5554 shell input tap 360 735
# 3) 去程 21 步
1..21 | ForEach-Object { Step }
# 4) 原地转 180°（3.14 s，之后必须复位，否则陀螺一直积）
& $adb -s emulator-5554 emu sensor set gyroscope 0:1.0:0; Start-Sleep -Milliseconds 3140
& $adb -s emulator-5554 emu sensor set gyroscope 0:0.0:0
# 5) 回程 21 步，然后点"结束"
1..21 | ForEach-Object { Step }; S "0:9.23:0.81"
& $adb -s emulator-5554 shell input tap 838 735
```

导出走"分享"面板，CSV 落在 `/data/data/dev.trident.app/cache/export/`，取出需 `adb root` 后 `cat`。

> 坑：这台模拟器上的 `org.trader.wallet` / `org.trader.mobile` 会周期性抢前台，`input tap` 会落到别的应用上，导出拿到的是旧文件。测前 `pm disable-user` 或起一个 `am force-stop` 守护循环，测后恢复。

## 五、结果对照

| 指标 | 修复前 `081926` | 修复后 `091716` | 最终 `092342` / `093045` |
|---|---|---|---|
| 步数 | 42 | 42 | 42 |
| 路径 | 19.6 m | 19.6 m | 19.6 m |
| 落点 | 25 | 43 | 43 |
| 点间隔 | 1.0–2.0 s（一次跨 3 步） | 0.82 s 中位 | 0.80–0.96 s，一步一点 |
| `emit_hz` | 未记录 | 0.8（`lastEmit` 未重置） | 10.1 |
| 回程端点误差 | 1.05 m | 1.09 m | 1.47 m |

`093045`（1.5.1 出包版）CSV 头：

```
# steps 42  step_len_m 0.468  step_mode auto  path_m 19.63980
# imu_hz 50.0  emit_hz 10.1  points 43  sample_rule "step>=0.35m or 0.5s"
```

转向段 22.92 s → 27.88 s 之间 4.96 s 无点：原地转圈不出步态事件，**这是如实记录，不是丢点**。

门禁：`:core:test` + `:app:lintDebug` + `:app:assembleRelease` 全绿（`0 errors, 25 warnings`）。

## 六、残余与待真机验证

- ARCore 真机跟踪质量、真实 50 Hz 投递、Pixel 上是否同样存在整帧卡顿：**只能在真机验证**，模拟器只能证明"回调被主线程憋住"这条路径已解除。
- 转向段仍会出现 3–5 s 空档（无步态事件就不落点）。是否要单独标记"转向段"未定。
- 注入的原地 3 s 纯旋转不符合真人步态，回程 CSV 的 `speed_mps` 会出现 1.8–2.4 m/s 的虚高（位置不受影响）。真人折返不会触发。
- 未标定步长在 1.5–10 m 量程仍有 ±10~15% 系统差；本次回程 10 m 横向漂移 1.47 m（约 6° 航向误差）属未标定+纯陀螺航向的正常量级。
