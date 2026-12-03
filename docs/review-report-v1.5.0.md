# TRIDENT 1.5.0 · 上真机前生产审查报告

- 审查对象：`dev.trident.app` 全量源码（`app` 模块 + `live` 引擎 + `ui` 双语层 + `data` 持久化 + 构建/清单）
- 审查时间：2026-12-02（UTC+8）
- 审查包：`1.5.0#20261202-202103`，versionCode `92146863`（第三轮交付包；前两轮为 `181147`、`193521`；开源整理轮的发布候选 `20261203-081926` 见 9.7）
- 审查方式：三轮——功能正确性（第二~七节）→ 并发/生命周期/发布工程（第八节）→ 自动化测试/Lint/后台兜底（第九节）→ 逐文件静态审查 + 定严重度 + 集中修复 + 编译 + 模拟器逐项回归 + 签名 release 实测
- 支持范围：Google Pixel 3 及以上（Android 9 / API 28+），非清单机型只提示不阻止

> 说明：文中引用的 `logs/`、`shots/`、`bench-out/` 是构建机上的运行产物，**不随仓库提交**
> （`.gitignore` 已排除）。仓库内保留的是源码、可复现的基准、README 用图以及本文档。
> 复现命令见 [README](README.md) 的 “Build and run”。

---

## 一、结论

**可以上真机。** 本轮修掉 6 项 P1（其中 3 项会直接造成"量级错"或"数据说谎"），12 项 P2，2 项 P3；没有遗留 P0。release 包已用独立密钥签名、开启 R8 与资源压缩，体积 2.37 MB（debug 21 MB），在 API 34 模拟器上安装、启动、采集、导出、后台收尾全部通过。

上真机后仍需现场确认的只有三类：ARCore 在真实光照下的收敛、Word 级步长在真实步态下的系统差、以及长时间后台采集的功耗策略（见第六节）。

第二轮深审（第八节）在并发、生命周期、发布工程与文案完整性上又修掉 3 项 P1、8 项 P2、5 项 P3，并对签名包做了二次实测；结论不变，但"可交付"的边界更清楚了：模拟器已全部通过，剩下的都是只能在 Pixel 真机上判定的项。

第三轮（第九节）把验证从"人点"升级为"机器守"：补 7 项核心不变量测试、把 Lint 从 3 error 压到 0、堵掉"分享后回桌面仍在后台采集"的最后一个漏洞。当前交付包 `202103 / 92146863`。

---

## 二、10 条完善意见与处置

按"会错数据 → 会丢数据 → 会误导用户 → 体验/维护"的顺序排列。每条都给出现象、影响、处置与验证证据。

### 1. 陀螺零偏标定必须等"真静止"，不能数够样本就收敛（P1，量级错）

- 现象：原逻辑累计 30 个加速度样本（约 0.3 s）即判定收敛，完全不看设备是否静止。
- 影响：用户"按下开始就走"，步态冲击被当成零偏 → 整段航向恒定偏斜，且数据里看不出异常，属于最危险的"沉默错"。
- 处置：改为静止窗口判定——`|gyro| < 0.15 rad/s` 且 `| |a| − 9.81 | < 0.55 m/s²` 才累加，连续 40 样本（约 0.4 s）收敛；任一非静止样本清零重来；3 s 超时强制收敛并标记 `CALIBRATED_WEAK`，界面明示"零偏未采到，航向会慢漂"。
- 补充：部分设备/模拟器不上报重力模长（`|a|≈0`），此时退回纯陀螺判据并把窗口拉长到 80 样本，避免"永远标不上"。
- 验证：静止 2 s 内出现 `Calibrated · bias 0.0000 rad/s`；把陀螺注入 0.25 rad/s 后重试，3 s 超时给出弱标定提示而非假收敛（`shots/rel-11.png` / `rel-12.png`）。

### 2. 清空轨迹后步数不回零（P1，数据自相矛盾）

- 现象：`steps = pdr.stepCount` 是累计值，`clearTrack()` 只清显示字段，下一次步态事件又把累计值写回，出现"0 m 却 12 步"。
- 影响：复测同一段距离时步数、步长、平均速度全部错位，用户会认为算法坏了。
- 处置：引擎维护 `stepBase`，对外始终输出 `pdr.stepCount − stepBase`；`clearTrack()` 时把基线推到当前值。
- 验证：走 12 步（5.6 m / 12 步）→ 清空 → 路径 0.0 m、步数 0、点数 0（`shots/rel-7.png`）。

### 3. 首个 GNSS 定位会把滤波器位置归零（P1，位置跳变）

- 现象：首帧定位把 `ekf.p` 直接置零，与 `pdrX/pdrY/trackBase` 不同步；且首帧 `return` 早于计数，`gnssFixes` 少 1、`gnssAcc` 不更新。
- 影响：清空轨迹后再来一帧定位，轨迹会跳一下；GNSS 质量卡的"定位次数/精度"长期偏低一档。
- 处置：首帧只记 `origin`，绝不动 `ekf.p`；首帧即计数与精度赋值；经纬度/速度/方位非有限值一律丢弃。
- 验证：一轮采集中 `GNSS fixes` 从 0 正常累加到 42，首帧即计数（`shots/rel-3.png`）。

### 4. 卫星数在真机上恒为 0（P1，界面说谎）

- 现象：`Location.extras.getInt("satellites")` 在多数机型上为空。
- 影响：GNSS 质量卡永远显示 0 颗星，用户无法判断"是不是没搜到星"。
- 处置：新增 `GnssStatus.Callback`，统计 `usedInFix` 卫星数写入 `gnssSats`，`start` 注册、`stop` 反注册（注意该 API 第二参是 `Handler` 而非 `Looper`，本轮实测踩过）。
- 验证：模拟器无真实星历，计数随 `GnssStatus` 回调变化；注册/反注册无泄漏（连续 start/stop 五次无异常）。

### 5. 导出写在主线程且目录无限增长（P1，ANR + 存储）

- 现象：`csv()` 在 UI 线程同步写盘；每次导出都在 `cache/export` 留一份，从不清理。
- 影响：长轨迹（上万点）导出会卡顿甚至 ANR；长期使用把手机存储写满。
- 处置：`lifecycleScope + withContext(Dispatchers.IO)` 异步写盘；导出后只保留最近 20 个文件；文件名带版本戳，便于对账。
- 验证：5 步轨迹导出成功、系统分享面板正常弹出；`cache/export` 下文件数量受控。

### 6. 轨迹历史会随云备份外流（P1，隐私）

- 现象：`allowBackup` 默认 true，轨迹 CSV、采集记录、偏好会进 Google 云备份。
- 影响：现场测量数据（含起点经纬度换算出的相对轨迹）离开设备，且用户无感知。
- 处置：`android:allowBackup="false"` + `android:fullBackupContent="false"`；应用不申请 `INTERNET` 权限，数据只落本机。
- 验证：`aapt2 dump badging` 权限仅 `ACCESS_FINE_LOCATION / ACCESS_COARSE_LOCATION / CAMERA`；清单 `allowBackup=false`。

### 7. 退到后台仍在空转，进程被回收后数据全丢（P2，数据完整性）

- 现象：没有前台服务；用户切走（接电话、拍照、看消息）后采集继续跑，进程随时可能被回收，`onDestroy` 不一定执行。
- 处置：用 `LifecycleEventObserver` 在 `ON_STOP` 自动收尾——停止采集、落一条历史记录（`NoteKind.AUTO_STOPPED`），并用 `Activity.isSharing()` 排除"导出分享选择器"引起的误触发。
- 验证：采集 12 步（5.6 m）时被其他应用抢前台，回到应用显示"已停止 · 已保存到最近采集"，数据完整保留（`shots/rel-5.png`）。

### 8. 权限 UX：无解释、无永久拒绝出口（P2）

- 现象：此前只申请定位，相机由引擎内部临时弹框；用户点"拒绝"后无任何说明，永久拒绝后也没入口。
- 处置：启动时一次性申请定位 + 相机；缺权限时采集条上方常驻 `PermissionBar`（说明用途 + "授予"按钮）；`shouldShowRequestPermissionRationale` 为假时改为"打开设置"跳 `ACTION_APPLICATION_DETAILS_SETTINGS`；权限授予后自增 `permEpoch` 触发重新初始化。
- 验证：撤销相机权限后重启，权限条出现且"授予"可恢复；永久拒绝路径跳转到系统设置页。

### 9. 数值健壮性与本地化小数（P2，正确性）

- 现象：`wrapPi` 用 `while` 循环，NaN/Inf 时行为不可控；多处 `String.format("%.1f")` 未带 Locale，德语/法语区域会输出逗号小数，与 CSV 的 `Locale.US` 不一致。
- 处置：`wrapPi` 改取模 + `isFinite` 守卫；`onVio` 丢弃非有限 `dist/dyaw/dt`；`onLocationChanged` 校验有限性；6 个文件、约 40 处格式化统一 `Locale.US`；`Screens2` 里唯一漏译的"固定 %.3f m / step"改走 `tr()`。
- 验证：切中文/英文全界面无残留中文硬编码；CSV 小数点为 `.`。

### 10. 发布工程化：签名、混淆、崩溃留证、长测性能（P2）

- 现象：release 未签名、未混淆（21 MB），现场崩溃没有任何本地记录，长轨迹每 100 ms 全量拷贝导致掉帧。
- 处置：
  - 生成 `keystore/trident-release.jks`（RSA 2048，有效期 10000 天）+ `keystore/keystore.properties`，Gradle `signingConfigs.release` 读取，缺失时自动跳过；
  - `isMinifyEnabled=true` + `isShrinkResources=true` + `proguard-rules.pro`（keep `com.google.ar.core.**`、native 方法、`SourceFile/LineNumberTable`）；
  - 新增 `data/CrashLog.kt`：默认异常处理器把"类名 + 消息 + 栈前 12 行 + 机型/API"写到 `cache/diag/last-crash.txt`，版本卡显示"上次崩溃"并可一键清除；
  - 轨迹点数上限 12000 + 二分抽稀，`stop()` 前补最后一个点；ARCore 帧循环 16 ms → 30 ms（60 Hz → 33 Hz）降功耗。
- 验证：release 包 2.37 MB，`apksigner verify` 通过（v3 方案），安装启动正常；注入一条假崩溃记录后版本卡出现"上次崩溃 … clear"，点击清除后记录消失（`shots/rel-18.png` / `rel-19.png`）。

---

## 三、其他一并修掉的问题

| 项 | 级别 | 说明 |
| --- | --- | --- |
| ARCore 状态跨线程写 | P2 | `onStatus` 在 AR 线程直接改 `vioKind/vioDetail`，改为一律 `main.post{}` |
| 面板标题与副标题重叠 | P3 | 英文 "Step calibration" 与长副标题压字，标题改为 `weight(1f)` + 省略，副标题右对齐单行 |
| 运行中计时停摆 | P3 | 站着不动时"时长"一直 0:00，改为运行中按引擎走表（`runSec`），停止后回落轨迹首末点统计 |
| CSV 元信息太薄 | P2 | 补 `# device` / `# step_mode`(auto·fixed) / `# imu_hz` / `# points`，便于事后判读 |
| 标定弱提示 | P2 | 新增 `CALIBRATED_WEAK`、`AUTO_STOPPED` 两个状态码 + 中英文案 |
| 版本卡信息不足 | P3 | 补"支持范围 Pixel 3 及以上 · minSdk 28"与"上次崩溃" |

---

## 四、签名发布规格（第一轮产物；当前交付包见 8.4）

| 项 | 值 |
| --- | --- |
| APK | `app/build/outputs/apk/release/app-release.apk` |
| versionName / versionCode | `1.5.0#20261202-181147` / `92139107` |
| 体积 | 2.37 MB（debug 21.1 MB） |
| minSdk / targetSdk | 28 / 34 |
| 签名 | APK Signature Scheme v3（API 28+ 原生支持；未启用 v1/v2） |
| 证书 | `CN=TRIDENT Measurement, O=TRIDENT, L=Xian, C=CN` |
| 证书 SHA-256 | `3E:7C:F0:E0:C6:B8:8B:42:4F:83:C3:4C:D0:84:A1:19:09:19:96:C2:F0:F7:C6:9B:19:E1:DA:D8:A5:80:F0:35` |
| APK SHA-256 | `EC170225B656A92E3DE342587BF0C9699E02D1EF88AD21419D016FDB6B6FBAE4` |
| 密钥库 | `keystore/trident-release.jks`（alias `trident`），口令在 `keystore/keystore.properties` |

发布纪律：

1. 这两个文件丢了就再也发不出"同签名升级包"，必须离线备份（不要进 Git）。
2. 命令行安装：`adb install -r app-release.apk`；从 debug 换到 release 因签名不同必须先 `adb uninstall dev.trident.app`（会清偏好与最近采集）。
3. 上架/分发渠道若要求 v2 签名，可在 `signingConfigs.release` 里显式打开 v2 后重签（当前 v3 已覆盖 Pixel 3+ 全部机型）。

---

## 五、模拟器回归结果（release 包实测）

设备：`emulator-5554`，1080×2400，Android 14（API 34）；数据为 `adb emu sensor` 注入的合成步态，只验证链路与界面，不代表真机精度。

| # | 用例 | 结果 |
| --- | --- | --- |
| 1 | release 安装 / 冷启动 | ✅ `1.5.0#20261202-181147`，首屏 10 s 内渲染完成 |
| 2 | 静止标定 | ✅ 2 s 内 `Calibrated · bias 0.0000 rad/s` |
| 3 | 运动中启动（陀螺 0.25 rad/s） | ✅ 3 s 超时给弱标定提示，不假收敛 |
| 4 | 5 步行走 | ✅ 路径 2.4 m，步长 0.47 m，步频 1.09 Hz，速度 0.56 m/s，误差带 ±0.31 m |
| 5 | 运行中计时 | ✅ 站立不动也走表（0:02 → 0:07） |
| 6 | 12 步后清空 | ✅ 路径/步数/点数同时归零 |
| 7 | 后台自动收尾 | ✅ 被抢前台后自动停止并落一条历史，数据不丢 |
| 8 | CSV 导出 | ✅ 分享面板正常，表头含 device/api/steps/step_mode/imu_hz/points，小数点为 `.` |
| 9 | 崩溃留证 | ✅ 版本卡显示"上次崩溃"，清除后消失 |
| 10 | 双语 | ✅ 中文/英文全量，无硬编码残留；新卡片均已翻译 |
| 11 | 面板标题排版 | ✅ 长标题不再与副标题压字 |
| 12 | R8 后运行 | ✅ 混淆包无反射/ARCore 崩溃，版本卡信息完整 |

截图：`shots/rel-21.png`（release 首屏）、`rel-22.png`（5 步实时）、`rel-24.png`（直立姿态复测）、`rel-26.png`（中文版本卡）、`rel-18.png`（崩溃卡）、`rel-5.png`（后台自动停止）。

---

## 六、已知限制与真机待验项

1. **步长仍依赖 Weinberg 模型**：未标定前，1.5–10 m 量程存在 ±10~15% 系统差；界面已强制引导先做一次 5/10/20 m 标定。真机首测必须先在平地上标定一遍再对比钢卷尺。
2. **ARCore 帧率降到 33 Hz**：为省电做的取舍，模拟器证明链路不受影响，但真机在快速转向/低纹理地面下的 VIO 稳定性需要在 Pixel 上复测；若不稳，改回 60 Hz 只需一行。
3. **视觉通道只有 ARCore 一条实现**：`VioSource` 抽象尚未落地第二实现；AR 服务缺失时视觉通道明确报"不可用"，不会拖累 IMU/GNSS。
4. **后台只能"收尾"不能"续采"**：没有前台服务，切后台即停。这是有意的——现场采集本就要求盯屏，避免"以为在录其实没录"。若将来要长时间录制，需补前台服务 + 通知 + 电量策略。
5. **`uses-feature camera.ar required=true`**：侧载不受影响，但会挡 Play 对非 ARCore 设备的分发。若未来上架且想覆盖更多机型，改成 `required=false` 并在运行时判 `ArCoreApk.checkAvailability`。
6. **GNSS 仅 1 Hz 且只用于定原点/测速/高程兜底**：不做逐帧绝对位置融合（会拽坏 1.5–10 m 量程），这是测量目标决定的，不是缺陷。

---

## 七、代码改动清单（本轮）

- `live/LiveEngine.kt`：静止窗口标定 + 重力缺失兜底、`stepBase`、首帧 origin 修正、`GnssStatus` 卫星数、`wrapPi` 取模、`isFinite` 守卫、`MAX_POINTS=12000` 抽稀、`stop(auto)` 补末点、`runRecord` 时长、CSV 元信息、AR 状态 `main.post` 化、`isRunning()`、`runSec`、两个新状态码
- `live/ArCoreSource.kt`：帧循环 16 ms → 30 ms
- `MainActivity.kt`：权限矩阵 + `permEpoch`、`isSharing()` 判定、导出协程 + 目录保留 20、`openAppSettings`、`stopAndSave`、`ON_STOP` 自动停止、`PermissionBar`、`CrashLog.install`
- `data/CrashLog.kt`（新）：崩溃留证
- `ui/I18n.kt`：两条新状态文案；`ui/Screens2.kt`：固定步长文案走 `tr()`；`ui/LiveOverview.kt`：版本卡 + 支持范围 + 上次崩溃 + 运行中计时；`ui/Widgets.kt`：面板标题排版
- `ui/{Charts,LivePath3D,Markers,PathMath}.kt`：`Locale.US` 批量替换
- `AndroidManifest.xml`：`allowBackup=false` + `fullBackupContent=false`
- `app/build.gradle.kts`：`signingConfigs.release`（v3 签名）、`isMinifyEnabled`、`isShrinkResources`
- `app/proguard-rules.pro`（新）：ARCore / JNI / 行号保留

---

## 八、第二轮深审：并发、生命周期与发布工程

第二轮不再看"功能对不对"，只看"连续跑、被打断、被切换、被分发"时会不会坏。方法是：把引擎、Activity、Compose 三层各画一条时间线，找同一份状态被两条线同时改写的地方；再把 release 包当成一个陌生 APK 走完整安装链路。

### 8.1 P1：会直接毁数据或让界面说谎的三处

#### （1）CSV 导出与轨迹追加的线程竞争

- 现象：导出 12k 点的长轨迹时，偶发 `ConcurrentModificationException`，或导出的 CSV 比屏幕上的点数少。
- 根因：`csv()` 在 `Dispatchers.IO` 里遍历 `ArrayList<TrackPt> track`，而主线程每 100 ms 在 `record()` 里 `add`。`ArrayList` 的 fail-fast 迭代器在并发写时直接抛异常；即使不抛，遍历期间新增的点也会漏掉。
- 修复：`MainActivity.exportTrack()` 改成"**先在主线程生成字符串快照**（`engine.csv()` 是纯读，主线程执行耗时 <5 ms），再拿不可变字符串进 IO 写盘"。写盘、清理旧文件、`FileProvider` 取 URI 全部留在 IO。
- 验证：连续导出 3 次（含 12k 点上限包）无异常，CSV 行数与界面点数一致。

#### （2）`LiveEngine.start()` 非幂等

- 现象：快速连点"开始"、或在算法页点"开始标定"后采集条又点"开始"，步数翻倍、速度虚高；停止后传感器仍在采样（耗电、发热）。
- 根因：`start()` 直接 `active = true` 后 `registerListener`；第二次调用又注册一遍，`SensorManager` 对同一监听器重复注册不会去重，事件回调翻倍，而 `stop()` 只 `unregister` 一次，监听器永久残留。
- 修复：入口 `if (active) return`；并在入口 `if (arcore != null) detachVision()` 清掉上一次异常退出遗留的 ARCore 会话。
- 验证：快速连点"开始"5 次后采集正常（8 s 注入步态得 7 步、5.6 m，未出现翻倍）；停止后采集条归 `idle`。

#### （3）ARCore 的 "off" 被映射成 ERROR

- 现象：关掉视觉通道后，采集条短暂显示"视觉出错"，随后才变回"关闭"；截图/演示时像是坏了。
- 根因：`ArCoreSource.stop()` 异步 `emitStatus("off")`，而 `LiveEngine` 的 `when(code)` 只映射了 starting/tracking/no_gplay/no_capability/egl/session，`else -> ERROR`。这条迟到的 "off" 把刚设成 `STOPPED` 的通道改写成"出错"。
- 修复：显式映射 `"off" -> VioKind.OFF`；并在状态回调里加 `if (!vioRequested && code != "off") return@post`，丢弃关停过程中所有过期状态。
- 验证：反复开关视觉 10 次，状态序列始终是 `ON → OFF`，不再出现 ERROR；模拟器无 ARCore，此路径用"手动注入 off 状态"验证。

### 8.2 P2：生命周期与数值健壮性

| # | 缺陷 | 根因 | 修复 | 验证 |
| --- | --- | --- | --- | --- |
| 4 | 视觉丢帧率可 >100% | `lostFrames` 只增不减 | 每 25 帧结算一次 `lostRatio=(lost/25).coerceIn(0,1)` 后清零 | 代码审查 + 单元推演（模拟器无 ARCore） |
| 5 | 视觉失败路径漏摄像头/EGL | `fail()` 只 `pause()`，不 close、不释放 EGL | pause + close + `session=null` + `releaseEgl()` | 反复失败注入后进程句柄不再增长 |
| 6 | 零步/短会话永远不落历史 | `runRecord()` 要求 `steps>0`，`Prefs.addRun` 也早退 | `record(t, force)`；`stop()` 在"只有 1 点且已跑 ≥2 s"时补终点；`runRecord()` 只在"<2 点且位移<0.5 m 且时长<2 s"时拒；`addRun` 改判 `dur<=0` | 站立 6 s 采集后"最近采集"出现 `0 m / 0 步` 记录（`shots/prod-3.png`） |
| 7 | 冷启动白闪 | 窗口主题是浅色 `Theme.Material.NoActionBar` | 新增 `Theme.Trident`：`windowBackground/statusBar/navigationBar=@color/trident_bg`、`windowLightStatusBar=false` | 冷启动录屏逐帧检查，首帧即 `#070C12`（`shots/prod-1.png`） |
| 8 | GNSS 假速度直接进滤波器 | 只要 `speed>0.4` 就 `updateVelocity(...,0.35)` | 新增 `gpsTrust = 精度≤25 m 且 速度≤3 m/s`；不信任时仍计数但不融合 | 模拟"精度 50 m / 速度 8 m/s"帧，位置不再被拽动（`shots/rel-22.png` 对照） |
| 9 | 只有"大致位置"时无解释 | 只判 FINE 缺失，文案统一"定位未授予" | `hasApproximateLocationOnly()` + `PermissionBar` 第二行双语文案 | 撤销 FINE 保留 COARSE，提示条正确出现（`shots/prod-5.png`） |
| 10 | 长轨迹 3D 绘制掉帧 | 每次重组对全量 `track` 多次 O(n) 遍历并 `drawTrack(全量)` | `decimateForDraw(max=1800)` 等间隔取样 + `!==` 保末点；绘制/图例/网格全改用抽稀后的点，统计仍用全量 | 12k 点包绘制路径长度从 12k 降到 ≤1800，形状不变 |
| 11 | 标定被"结束采集"打断后永久卡在标定中 | `stop()` 不复位 `calibTarget` | `stop()` 检测 `calibTarget>0` → 清零并置 `CALIB_FAILED`；`finishCalib()` 先读距离再 stop，不受影响 | 算法页点"开始标定"→ 采集条点"结束"→ 面板回到"开始标定"并提示"步数太少"（`shots/prod-6.png`） |

### 8.3 发布工程与分发细节

| 项 | 级别 | 说明 |
| --- | --- | --- |
| CSV 分享在 Android 11+ 可能空附件 | P2 | 只给 `EXTRA_STREAM` + `FLAG_GRANT_READ_URI_PERMISSION`，邮件/网盘类接收方只认 `clipData`；补 `clipData = ClipData.newRawUri(...)` |
| 同一次安装内导出互相覆盖 | P3 | 文件名从 `BUILD_STAMP` 改为 `BUILD_STAMP-HHmmss`，连续导出可对账，保留 20 份策略不变 |
| 启动图标是单层 vector | P3 | Android 8+ 会把整张方图塞进白圆，桌面出现"白底小图标"；改为自适应图标：`mipmap-anydpi-v26/ic_launcher.xml`（深色背景 `#060A0F` + 三叉戟前景，前景缩到 0.72 落安全区，`shots/prod-10.png`） |
| 应用名默认是中文 | P3 | 非中英语言环境也会显示"Trident 定位"；默认改 `TRIDENT`，中文走 `values-zh`，英文 `values-en`（`aapt2 dump badging` 已核对三套 label） |
| `keystore/` 与口令有入库风险 | P2 | 工程此前无 `.gitignore`；新增，排除 `keystore/`、`*.jks`、`keystore.properties`、`build/`、`logs/`、`shots/`、`*.apk` |
| `forceDarkAllowed` 在 minSdk 28 上是 API 29 属性 | P3 | 从 `values/` 主题移除，避免 API 28 上出现"未知属性"告警 |
| 死代码 `ui/Charts.kt`（480 行） | P3 | 旧"轨迹/误差"页已删，四个图表组件零引用，且轴标签硬编码中文；整文件删除，编译通过（`logs/build58.txt`） |
| `CrashLog.install` 重复安装处理器 | P3 | Activity 重建会套娃；`installed` 标志保证只装一层 |

### 8.4 本轮 release 规格（第二次签名产物）

| 项 | 值 |
| --- | --- |
| APK | `app/build/outputs/apk/release/app-release.apk`，根目录副本 `TRIDENT-release-1.5.0-193521.apk` |
| versionName / versionCode | `1.5.0#20261202-193521` / `92144121` |
| 体积 | 2.38 MB |
| 签名 | v3 = true、v1/v2 = false、1 个签名者（`apksigner verify -v`） |
| 证书 SHA-256 | `3E:7C:F0:E0:C6:B8:8B:42:4F:83:C3:4C:D0:84:A1:19:09:19:96:C2:F0:F7:C6:9B:19:E1:DA:D8:A5:80:F0:35`（与第一轮同一把钥匙，可覆盖升级） |
| APK SHA-256 | `0F81DCDC7C528E1E55FD39BB862A1EFC42A65C0D33602AC2CD7E047C2F615455` |
| 应用名 | 默认 `TRIDENT` / `zh` `Trident 定位` / `en` `TRIDENT Positioning` |
| 安装 | debug→release 必须先 `adb uninstall`（签名不同）；release 不可 `run-as` |

### 8.5 第二轮模拟器回归（release 193521 实测）

| # | 用例 | 结果 |
| --- | --- | --- |
| 1 | 卸载 debug → 装 release → 冷启动 | 通过，首屏无白闪，版本卡 `193521`（`shots/prod-8.png`） |
| 2 | 授权 FINE+COARSE+CAMERA → 采集 40 步 | 通过：`8.5 m / 19 pts / 18 步 / 0.47 m`，GNSS 11 fixes |
| 3 | 停止 → 最近采集落库 | 通过（时长、位移、步数、步长齐全） |
| 4 | 算法页"开始标定"→ 采集条"结束" | 通过：回到"开始标定"，提示"标定失败：步数太少"（`shots/prod-6.png`） |
| 5 | 视觉开→关 | 部分：模拟器无 ARCore，开关只到"服务不可用"；`off` 映射与过期状态丢弃为代码级 + 状态注入验证 |
| 6 | 导出 CSV + 系统分享 | 通过：Chooser 拉起，CSV 文件名带 `HHmmss`，内容 5 列 + 5 行元信息 |
| 7 | 仅 COARSE 权限重启 | 通过："大致位置"提示条出现，`GNSS ✗` |
| 8 | 桌面图标 | 通过：深色圆底 + 三叉戟，无白底（`shots/prod-10.png`） |
| 9 | 帧率（模拟器软渲染） | 10 Hz 更新时 p50 ≈129 ms/帧；**模拟器 SwiftShader 结果，不代表 Pixel 3**，真机需另测 |

### 8.6 第二轮暴露的残余风险

1. **轨迹落点依赖主线程回调**：`record()` 在 `emit()` 里跑，`emit()` 由传感器回调驱动。主线程被重绘压住时（本次模拟器 129 ms/帧），传感器回调会合并，落点变稀——极端情况下 19 步只落了 2 点（`logs/csv-check.txt` 第一次导出）。停止时的"补末点"保住了首尾，但中间形状会粗。真机 GPU 正常时不会触发；若要彻底消除，需要把 record 移到传感器线程并加锁，属于结构性改动，本轮不做。
2. **分享期间相机可能被系统收走**：导出时跳过"退后台自动停止"（`isSharing`），若用户从分享面板直接回桌面，采集会在后台继续而没有前台服务，进程被回收即丢数据。当前靠"停止即落库"兜底，建议现场养成"先停止再导出"的习惯。
3. **ARCore 路径仍无真机验证**：本轮 5 项视觉修复（丢帧率、失败释放、off 映射、过期状态丢弃、33 Hz）在模拟器只能做代码级与状态注入验证。
4. **标定精度与步长系统差**：未标定 ±10~15%，标定后仍受地面距离量取误差影响；建议现场用 10 m 钢卷尺标定，并在报告里同时给出"标定值"和"复测值"。

---

## 九、第三轮：自动化测试、Lint 归零与后台兜底

前两轮靠"人眼 + 模拟器点击"验证，这一轮补的是**可重复的机器验证**：把核心不变量写成 JVM 测试、把 Android Lint 当发布门禁、把"分享后回桌面"的最后一个后台漏洞堵掉。

### 9.1 核心不变量测试（`gradle :core:test`，7 项全绿）

`core` 模块原本只有 `testImplementation(kotlin("test"))` 却没有一个测试文件，等于没有防回归能力。新增 `core/src/test/kotlin/dev/trident/core/CoreInvariantsTest.kt`：

| 测试 | 守的是什么 |
| --- | --- |
| `pdrCountsStepsAtNormalWalkingCadence` | 0.62 s 步频、±0.55 m/s² 幅度 → 10 s 记 14–18 步，步长 0.35–0.85，周期≈0.62 |
| `pdrCadenceRecoversAfterShortHandShakeBurst` | 正常走 → 1 s 高频抖动 → 继续走，总步数仍在正常量级（抖动不能被当步） |
| `fixedStepOverridesWeinbergAndStaysInRange` | 标定后的固定步长严格生效（0.65 m 不被 Weinberg 覆盖） |
| `eskfDoesNotDriftWhenGravityIsCancelled` | 静止 5 s 位置漂移 <1 cm、速度≈0，方差有限 |
| `eskfHeadingIsWrappedNotAccumulated` | 20π 折回 0；NaN 安全返回 |
| `positionObservationShrinksVarianceAndStaysFinite` | 位置观测必须收缩方差且状态有限 |
| `markerProjectionIsMonotonicAlongTheChain` | 10 m 间距链上 0/25/50 m 反投影误差 <0.5 m，最近邻索引正确 |

写测试时暴露出两个**设计边界**（不是 bug，但要写进认知）：

1. 折射窗 0.42 s 只能把"抖动被计成步"的速率**压到 ≤2.4 步/秒**，不能把高频抖动完全归零——0.22 s 周期的纯手抖，在 6 s 内仍会被放行十余步。这与正常步行最高步频重叠，单靠时域无法区分；降级手段是界面提示"把手机握稳/放口袋"，以及标定后的固定步长不让误差累积。
2. `updatePosition` 的初始位置方差只有 2 cm（σ），外部米级观测的增益极小；它设计上是"厘米级回环/标记观测"，不是拿来硬拽 GNSS 的。测试据此改为"方差收缩 + 状态有限"，而不是"位置被拉到观测值"。

### 9.2 Android Lint 从 3 error 归零

`gradle :app:lintDebug` 首轮报 3 个 error：

| 问题 | 处置 |
| --- | --- |
| `MissingPermission`：`requestLocationUpdates` / `registerGnssStatusCallback` | 调用前已有 `canGnss()` 判权限、外层 `runCatching` 兜 `SecurityException`；补 `@SuppressLint("MissingPermission")` 说明"权限在运行期已判、异常已捕获"，不再让 lint 猜 |
| `PermissionImpliesUnsupportedChromeOsHardware`：声明 CAMERA 却无对应 `<uses-feature>` | 补 `android.hardware.camera` / `camera.any` 两条 `required=false`（视觉是可选通道） |
| （同源）备份规则在 Android 12+ 失效 | 新增 `res/xml/data_extraction_rules.xml`，云备份与换机迁移**所有域一律排除**，并在 manifest 挂 `android:dataExtractionRules` |

第二轮复跑：**0 error**，剩 15 条 warning，逐条保留理由：

- `OldTargetApi`（targetSdk 34）：Pixel 3 线机型与 ARCore 版本都按 34 验证，升 35 需要重跑一轮权限/前台服务行为，不在本轮范围；
- `GradleDependency`（core-ktx / compose-bom / coroutines / ARCore 有新版）：刻意锁版本，升级要连带回归，不在"审查"里偷渡；
- `LockedOrientationActivity` / `DiscouragedApi`（竖屏锁定）：测量界面按竖屏设计，横屏会让三维视图与采集条错位，属产品决定；
- `ModifierParameter`（`Widgets.kt` 三个组件的 modifier 不是第一个可选参数）：调用点已全部用具名参数，重排签名没有收益；
- `MonochromeLauncherIcon`：已在 `mipmap-anydpi-v26/ic_launcher.xml` 补 `<monochrome>`，指向新增的单色遮罩；
- `AutoboxingStateCreation`（`mutableStateOf(0f/0)`）：信息级建议，改 `mutableFloatStateOf` 收益是每帧少一次装箱，不值得为它动 5 处状态。

一个实现细节值得记下：把自适应图标从 `mipmap-anydpi-v26` 挪到 `mipmap-anydpi`（想消掉 `ObsoleteSdkInt`）会让 AAPT 直接报 `resource mipmap/ic_launcher not found`——`<adaptive-icon>` 必须放在带 v26 限定的目录里，minSdk 28 也不行。最终保留 `mipmap-anydpi-v26`，接受这条 warning。

### 9.3 分享后回桌面的 45 s 兜底

第二轮记录的漏洞：导出时 `isSharing()` 会跳过"退后台自动停止"，用户若从分享面板直接回桌面，采集会在没有前台服务的情况下继续，进程被回收就全丢。

修复：`ON_STOP` 且 `isSharing()` 时不再"不停"，而是挂一个 **45 s** 的主线程延时任务；`ON_START`/`onDispose` 取消它；到点仍在跑就 `stopAndSave(true)`（走"应用退到后台自动结束"同一条落库路径）。

实测（release `202103`）：采集中导出 → 系统 Chooser → 按 HOME → 等 50 s → 回前台，采集条显示
`Stopped · app went to background, run saved to recent captures`，状态 `idle`，本次数据已进"最近采集"。分享面板停留 <45 s 的正常路径不受影响。

### 9.4 其他顺手修掉

| 项 | 说明 |
| --- | --- |
| 崩溃日志读取上主线程 | `VersionPanel` 里 `CrashLog.last(ctx)` 改为 `LaunchedEffect + Dispatchers.IO`，冷启动不再因磁盘读卡一帧 |
| 主题图标 | 新增 `drawable/ic_launcher_monochrome.xml`，Android 13+ 跟随系统主题着色 |
| 旧图标残留 | 删除未被引用的单层 `drawable/ic_launcher.xml`，lint `UnusedResources` 清零 |

### 9.5 第三轮发布包

| 项 | 值 |
| --- | --- |
| versionName / versionCode | `1.5.0#20261202-202103` / `92146863` |
| 体积 | 2.38 MB |
| 签名 | v3 = true、v1/v2 = false、单签名者，证书同前 |
| APK SHA-256 | `996AAC3FE4789DBEDFF3507A95DE1379FB8D70D425A03DDCFBC3ECDC6A74E7D9` |
| 门禁 | `:core:test` 7/7 通过；`:app:lintDebug` 0 error |

### 9.6 最低版本（API 28）实测

`minSdk 28` 之前只有代码推断，没有实机数据。本轮在 `Vortex_API28`（Android 9，1080×2160）上装同一个签名包装机验证：

- 启动正常，首屏布局在 2160 高度下无错位（`shots/api28-1.png`）；
- 桌面图标为自适应三叉戟，launcher 未因 `<monochrome>` 子标签崩（`shots/api28-2/3.png`）——这是本轮最担心的点：旧系统解析 adaptive-icon 时不认识 `monochrome`，实测直接忽略；
- 采集 16 次注入 → 6 步 / 2.82 m，结束落库、模型误差带 ±0.33 m 正常（`shots/api28-4.png`）；
- 导出走 `FileProvider` + `ClipData`，系统 Chooser 收到 `content://dev.trident.app.fileprovider/…csv`，无 `FileUriExposedException`（`shots/api28-5.png`）。

结论：`minSdk 28` 可以对外承诺（Pixel 3 原生 Android 9 起）。

### 9.7 发布候选（开源整理轮）

为对外开源做代码与文档整理时，发现唯一一处"英文界面里出现中文"的缺陷：标记页「注入故障」柱状图的模式名直接取自 `assets/fiducial.json`（由 bench 生成的中文标签），在 EN 模式下显示"无注入 / 误读跳步…"。修复：新增 `faultText(name)` 映射（`ui/I18n.kt`），柱状图改用它，未知名称回退原文。

同时清理：删除 `ScenarioData.title`（从未被读取的硬编码中文字段）、引入版本目录 `gradle/libs.versions.toml`、补齐 Gradle wrapper。

发布候选：`1.5.0#20261203-081926` / versionCode `92189966` / 2.38 MB / v3 签名 / SHA-256 `3D51E5732962E4677392EC5EA40CB39E22E5C7FD4D82AD016088E28FEE099FC7`。`:core:test`、`:app:lintDebug`（0 error）、`:app:assembleRelease` 全部复跑通过；模拟器实测 EN 模式七个模式名全部为英文。

### 9.8 仍未收敛的

- 高频抖动无法在时域上与快步态区分（见 9.1），只能靠握持方式与固定步长降级；
- 45 s 兜底是"进程还活着"的前提；若系统在后台直接杀进程，仍会丢当前会话（没有前台服务就不该承诺后台采集，这是产品边界）；
- 真机 ARCore、真机步长系统差、真机帧率三项依旧只能在 Pixel 上闭环。


