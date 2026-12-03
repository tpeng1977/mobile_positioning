# TRIDENT · 手机三源融合定位实验台

**只开 IMU（或 GNSS / 视觉之一）时，从一点出发走 100 m 再回到原地，闭环误差有多大？**

同一个 15 维 ESKF、同一个位姿图后端，七种传感器组合（I、G、V、I+G、I+V、G+V、I+G+V）
回答这一个问题。仓库里是三个东西：纯 Kotlin 融合算法库、蒙特卡洛基准、以及一台手机就能
在真实现场复现同一测量的 Android App。

![platform](https://img.shields.io/badge/platform-Android%209%2B-3DDC84)
![kotlin](https://img.shields.io/badge/Kotlin-1.9-7F52FF)
![license](https://img.shields.io/badge/license-Apache--2.0-blue)
![apk](https://img.shields.io/badge/release%20APK-2.38%20MB-informational)
[![CI](https://github.com/tpeng1977/mobile_positioning/actions/workflows/ci.yml/badge.svg)](https://github.com/tpeng1977/mobile_positioning/actions/workflows/ci.yml)

[English README](README.md) · [架构说明](docs/architecture.md) ·
[实验报告](docs/experiment-report.html) · [现场作业手册](docs/field-manual.zh-CN.md)

---

## 30 秒结论（20 次随机试验的中位值）

| 场景 | 仅 IMU | 仅 GNSS | 仅视觉 | 三源融合 |
| --- | --- | --- | --- | --- |
| 街区闭环 100 m（周长 100 m） | 1.11 m | 3.36 m | 0.64 m | **0.63 m** |
| 直线往返 100 m（累计 203.5 m） | 10.07 m | 2.81 m | 1.42 m | **1.43 m** |

同一块 IMU，两种“闭环”差了 9 倍：闭环对航向偏差是旋转不变的，往返路径会把掉头处的
航向偏差 θ 放大成 2θ·D 的端点偏差。所以“闭环误差多大”必须连路径一起问。

## 界面

| 概览 | 实采（三维轨迹） |
| --- | --- |
| ![概览](docs/images/overview.png) | ![三维轨迹](docs/images/live-3d.png) |
| **标记（靶标链）** | **算法 / 标定** |
| ![标记](docs/images/markers.png) | ![算法](docs/images/engine.png) |

截图取自 release `1.6.0#20261203-142315`。中英切换在运行时生效，所有文案都走同一个
`tr(中文, English)`。

## 仓库结构

```
.
├── core/     纯 Kotlin/JVM：数学、传感器模型、仿真、ESKF、PDR、位姿图（无 Android 依赖）
├── bench/    蒙特卡洛基准：7 组合 × 2 场景 × N 种子，输出 JSON 与分位数表
├── app/      Android App（Compose）：现场采集、三维轨迹、标记、步长标定
├── docs/     架构、实验报告、生产审查、测试记录、现场作业手册
└── tools/    基准资产抽稀脚本
```

`core` 不依赖 Android，估计器可以在普通 JVM 上毫秒级跑完测试；`app` 是 `core` 的一层
视图，不是第二套实现。

### 算法要点

- **ESKF 15 维**：δp、δv、δθ、δbg、δba；机体系误差约定 `q ← q ⊗ exp(δθ)`，
  协方差按 `F = I + A·dt + ½A²dt²` 传播。`A[v,θ] = -[a_w]× R` 的符号与约定强绑定，
  写反会让 I+G 的航向发散。
- **PDR**：加速度模长峰检测步频 + Weinberg 步长；以**各向异性**噪声注入速度矢量
  （沿航向可信、垂直方向按航向不确定度放宽），避免“自参考量测”把航向拖飞。
- **ZUPT + 重力**：只约束横滚/俯仰；重力观测的零空间就是航向，因此门限拒绝时的方差
  膨胀只作用于 roll/pitch。
- **鲁棒层**：马氏距离门限 + 观测方差自适应膨胀 + 单次修正限幅（航向 ≤3°/次）+
  协方差相关系数净化。
- **后端**：2D 位姿图（x, y, θ）+ Levenberg–Marquardt + 末→首回环边；LM 的梯度与
  步长方向都有符号校验。
- **数值安全**：`solveSpd` 替代 `Mat.inverse()` 求增益；角度归一化用
  `a - 2π·rint(a/2π)`；各状态方差有上限，滤波被污染后仍能恢复。

### App 要点

- 自由路径采集：起点即原点，折返、绕圈、上下楼都可以。
- 三维轨迹：颜色 = 时间（可切到水平速度），箭头指行进方向，网格自适应，高度轴自动夸张；
  每走一步落一个点，折返路径不会退化成一条线；绘制前抽稀到 1800 点。
- 步长标定（5 / 10 / 20 m）写入本地，换人换鞋需重标。
- CSV 经 `FileProvider` + `ClipData` 分享，不使用 `file://` URI。两种形态：原始落点
  （每步一点，就是测量值）或 10 Hz 网格（多一列 `interp` 标出每个算出来的行）；
  超过 3 s 的空档写成 `# gap` 行并注明 `turn` / `pause` / `idle`，不悄悄补直线。
- 退到后台自动停止并落库；导出时若直接回桌面，45 s 兜底收尾。
- 双语界面、自适应图标（含单色层）、无遥测、无网络请求、云备份关闭。

## 构建与运行

前置：JDK 17、Android SDK platform 34 + build-tools 34.0.0。

```bash
echo "sdk.dir=$ANDROID_SDK_ROOT" > local.properties   # 每台机器一次

./gradlew :core:test          # 7 条估计器不变量，无需设备
./gradlew :app:assembleDebug  # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:lintDebug      # 门禁：0 error
./gradlew :bench:run --args="20 bench-out/benchmark.json"
```

安装启动：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.trident.app/.MainActivity
```

### 发布包

release 签名读取 `keystore/keystore.properties`，文件不存在时自动跳过，因此别人 clone
下来仍能编 debug。密钥库与口令**绝不入库**，配置方法见 [keystore/README.md](keystore/README.md)。

```bash
./gradlew :app:assembleRelease
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

已发布 `1.6.0#20261203-142315`：`versionCode 92211795`、2.39 MB、APK Signature
Scheme v3、SHA-256
`6BB33AE3E4ED002A8A2007971E0E83F1EF6AEDA8B4594A7A4968C955F93B93BC`。
APK 走 GitHub Releases 附件，不进版本库。

## 支持范围

**标定范围**是 Google Pixel 3 及以上（Android 9 / API 28 起）：Pixel 3 之后的机型全部通过
ARCore 认证并带气压计，Pixel 4 起为双频 GNSS。步长模型与误差带只在这条线上拟合。

**其他安卓机一律能装能跑**，只是按实际家底分级。界面里的「设备与支持」卡会直接告诉你
落在哪一级：

| 等级 | 含义 | 误差带 |
|---|---|---|
| `已标定` | Pixel 3+，ARCore 可用 | 按发表值（±0.3 m 量级） |
| `三源` | 非 Pixel，但 ARCore 可用 | 步长未标定，三路观测 |
| `两源` | 无 ARCore（国内普通机型常态：没有 Play 服务） | IMU + GNSS，1.5–10 m 量级，随距离增长 |
| `仅里程` | 无陀螺仪 | 只有距离与高程，方向不可用 |
| `开发机` | 模拟器 / 开发板 | 只验链路，数字不作数 |

**ARCore 不是必需品**。`android.hardware.camera.ar` 已改成 `required="false"`，相机与定位
feature 同样降级为可选，唯一必需的传感器是加速度计——所以没有 Google Play 服务的机器不会
在安装/分发环节被过滤掉。缺 ARCore 时：视觉通道默认关闭、V 芯片显示 `no AR`、**完全不索取
相机权限**，IMU + GNSS 照常测；有 ARCore 时视觉通道与以前完全一致。

`minSdk 28` 已在 API 28 模拟器实测（安装、图标、采集、导出）；**无 ARCore 分支**在未安装
ARCore 的 API 34 模拟器上实测：41 点 / 18.7 m 折返 / 闭合差 0.86 m / `imu_hz 50.0`，
全程未申请相机权限。

## 已知边界

- 基准数据来自**仿真**（消费级 MEMS、开阔天空 GNSS、纹理良好的 VIO）。城市峡谷、弱纹理
  场景会更差，报告中的数字应视为乐观边界。
- 未标定步长在 1.5–10 m 量程有 ±10~15% 系统差，现场先做一次钢卷尺标定。
- ARCore 有意降到 33 Hz 省电；快速转向/弱纹理下的跟踪质量仍需 Pixel 复测。
- 轨迹点由引擎线程在识别到"一步"时落点，不再挂在界面发布节拍上，掉帧压不稀轨迹。
  采样按事件时间：每步一点（位移 ≥0.35 m），慢走每 0.5 s 补一点；折返一趟的点数约为步数，
  间隔是"一步"（约 0.7~0.9 s），不是"一帧"。
- 没有前台服务：不支持后台续采，切后台即停止并落库（测量时屏幕保持常亮）。
- 没有磁力计时航向只靠陀螺积分，长距离会缓慢漂，暂无用罗盘做观测量回灌。
- 传感器实际投递率取决于 ROM 对 `SENSOR_DELAY_GAME` 的实现（请求 50 Hz，部分千元机只有
  20–30 Hz）；界面与 CSV 里报的是**实测** `imu_hz`，不是假设值。
- 既无 ARCore 又无气压计时，高程退回 GNSS 高程（米级、做了平滑），Live 页的 Δz 会标明来源。

## 文档

- [docs/architecture.md](docs/architecture.md) — 坐标系、状态、管线、生命周期
- [docs/experiment-report.html](docs/experiment-report.html) — 完整实验数据与假设
- [docs/review-report-v1.5.0.md](docs/review-report-v1.5.0.md) — 三轮生产审查
- [docs/test-record-v1.5.0.md](docs/test-record-v1.5.0.md) — 执行记录与残余风险
- [docs/test-record-v1.5.1.md](docs/test-record-v1.5.1.md) — 折返轨迹"采不出来"的定位与修复
- [docs/export-format.md](docs/export-format.md) — CSV 契约：原始 vs 10 Hz、空档原因
- [docs/test-record-v1.6.0.md](docs/test-record-v1.6.0.md) — 无 ARCore 实测：安装、权限、两源数字
- [docs/field-manual.zh-CN.md](docs/field-manual.zh-CN.md) — 标定、测量、判读、故障对照
- [CHANGELOG.md](CHANGELOG.md) · [CONTRIBUTING.md](CONTRIBUTING.md) · [SECURITY.md](SECURITY.md)

## 许可

Apache License 2.0，见 [LICENSE](LICENSE)。ARCore 为 Google SDK，遵循其自身条款。



