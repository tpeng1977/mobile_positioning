# TRIDENT 1.6.0 — 没有 Google 服务也能用

国内普通安卓机没有 Google Play 服务，也就没有 ARCore。1.6.0 之前，清单里
`android.hardware.camera.ar required=true` 会让安装器/商店**直接把这类机器过滤掉**，
装都装不上；侥幸装上的机器，界面还会写"不在支持范围"。

这一版把 AR 从"前提"降级为"可选通道"。

## 能装

- `camera.ar`、`camera(.any)`、`location(.gps)`、`location` 全部 `required=false`；
  唯一必需的传感器是加速度计。
- 发出去的包里已经是：`uses-feature-not-required: android.hardware.camera.ar`。
- 新增 `<queries>` 声明 `com.google.ar.core` 与 `com.google.android.gms`，
  Android 11+ 上的可用性查询不再一律返回 "unknown"。

## 能用

- 支持等级从三档改为五档：`已标定` / `三源` / `两源` / `仅里程` / `开发机`。
  判定是一个纯函数（`:core` 里的 `SupportPolicy.level`），6 个 JVM 用例锁住口径：
  **没有 GMS 的手机是 `两源`，不是"不支持"**。
- 没有 ARCore 时：视觉通道默认关闭、V 芯片置灰显示 `no AR`、**完全不索取相机权限**，
  IMU + GNSS 照常测；有 ARCore 时视觉与以前完全一致。
- 设备卡按实际家底说话：`ACC · GYRO · BARO · MAG`，ARCore 一栏写
  "无（未装 Play 服务，不影响测量）"，不再出现"本机不支持"。
- 高程在无气压计机型上退回 GNSS 高程（米级、已平滑），Live 页 Δz 标出来源。

## 顺手修掉的一个显示 bug

没开始采集时，概览会写"未授权定位"、通道行整排 ✗——状态快照从未初始化过。
现在 `LiveEngine.prime()` 在界面接好回调后先算一遍初始态。

## 实测（API 34 模拟器，未安装 ARCore）

| 项 | 结果 |
|---|---|
| 安装 / 启动 | 正常，无相机权限弹窗 |
| 相机权限 | 全程 `granted=false`，从未申请 |
| 20 步 + 转身 + 20 步 | 41 点 / 18.7 m / 0:43 / 闭合差 0.86 m |
| `imu_hz` | 50.0 |
| 空档台账 | `# gap … reason turn` |
| 导出 | 分享面板正常，CSV 41 行数据 |

## 别当成精度结论

上面的数字来自**注入步态**，证明的是"链路通、判定对"，不是"国产机上有多准"。
两源的真实误差带要按 **1.5–10 m 量级、随距离增长** 对外说，并且必须在真机上重测；
千元机 `SENSOR_DELAY_GAME` 实际 20–30 Hz、无磁力计长走漂移，都还没有真机数据。

详见 `docs/test-record-v1.6.0.md` 与现场手册第八节「在中国境内的普通安卓机上用」。
