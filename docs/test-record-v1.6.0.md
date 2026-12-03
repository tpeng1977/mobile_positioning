# 测试记录 · 1.6.0（无 ARCore 环境）

日期：2026-12-03　包：`1.6.0#20261203-141015`（发布件为 `1.6.0#20261203-142315`，
两者只差设备卡副标题与传感器行文案，采集链路相同）　环境：`emulator-5554`，1080×2400，API 34，
**未安装 `com.google.ar.core`**，相机权限初始为 `granted=false`。

目的只有一句话：在国内普通安卓机那种"没有 Play 服务、没有 ARCore"的环境里，
能不能装、能不能测、界面会不会把人吓跑。

## 一、安装与分发属性

```
$ aapt dump badging app-release.apk | grep uses-feature
uses-feature-not-required: android.hardware.camera
uses-feature-not-required: android.hardware.camera.any
uses-feature-not-required: android.hardware.camera.ar      ← 本轮改的就是这一条
uses-feature-not-required: android.hardware.location
uses-feature-not-required: android.hardware.location.gps
uses-feature:              android.hardware.sensor.accelerometer
uses-feature-not-required: android.hardware.sensor.barometer
uses-feature-not-required: android.hardware.sensor.compass
uses-feature-not-required: android.hardware.sensor.gyroscope
```

必需项只剩加速度计（加 `faketouch`、`screen.portrait` 两条系统隐式项）。1.5.2 时
`camera.ar` 是 `required=true`，安装器与商店会直接过滤掉不带 ARCore 的机器。

## 二、首次启动不索取相机

1. `adb install -r` 后 `pm revoke CAMERA`，冷启动。
2. 界面：V 芯片 `no AR`（中文 `无 AR`），通道行 `IMU ✓ · gyro ✓ · baro ✓ · GNSS ✓ · cam ✗ · vis ✗`。
3. 全程无相机权限弹窗；跑完后复查：

```
android.permission.CAMERA: granted=false
```

即"没 ARCore 就不问相机"这条落地了。定位权限照旧，只问一次，且可用"精确位置"。

## 三、两源采集（注入步态，闭合折返）

20 步 → 竖持原地转 180°（陀螺 Y 轴 1.0 rad/s × 3.14 s）→ 20 步 → 结束。

| 指标 | 值 |
| --- | --- |
| 步数 | 40 |
| 轨迹点 | 41（每步一点） |
| 里程 | 18.70 m |
| 端点位移 | (0.0, −0.9) m，闭合差 0.86 m |
| 时长 | 0:43 |
| `imu_hz` | 50.0（请求 50 Hz，本机给足） |
| 空档台账 | `# gap 20.98 25.78 span_s 4.80 dist_m 0.47 reason turn` |
| 视觉 | `vision off`，全程未接相机 |

CSV 经分享面板导出，`logs/track-1.6.0-noarc.csv`，头 7 行与 41 行数据齐全。

同一轮里还修掉一个旧问题：**未开始采集时**概览写"未授权定位"、通道整排 ✗——
快照从未被初始化过。现在 `LiveEngine.prime()` 在界面接好回调后先算一遍初始状态，
同一台机器上显示为"等待首次定位（通常户外 5–30 s）"。

## 四、单元测试

```
:core:test  20 passed / 0 failed
  CoreInvariantsTest      7
  TrackResampleTest       7
  SupportPolicyTest       6   ← 新增
```

`SupportPolicyTest` 锁的是判定口径：无 GMS 的机器是 `IMU_ONLY`（两源），
不是"不支持"；Pixel 即使 ARCore 未就绪也仍是 `SUPPORTED`；无陀螺仪一律 `LIMITED`；
模拟器一律 `DEVELOPMENT`。

## 五、没验证到的

- **没有真机**。本文件所有数字来自注入步态，证明的是链路与判定逻辑，不是精度。
  国产机两源的真实误差带仍需在真机上按 10 m / 20 m 折返重复测。
- 千元机上 `SENSOR_DELAY_GAME` 的实际投递率（预期 20–30 Hz）、无磁力计长走的航向漂移、
  各家 ROM 的省电策略对 30 min 长测的影响，都还要真机。
- 陀螺仪缺失（`LIMITED`）分支只有 JVM 判定测试，没有在真实无陀螺设备上跑过界面。
