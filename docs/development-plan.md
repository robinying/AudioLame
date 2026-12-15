# AudioLame 后续开发方案

> 文档版本：v1.1　|　编制日期：2026-12-15　|　适用仓库：`AudioLame`（基于 commit `fd16f24` 现状）
>
> **已确认技术基线**：UI 采用 **Jetpack Compose + Material 3**；`:audio-engine` 作为**独立可发布 AAR** 维护；`minSdk` 提升至 **24**。

---

## 一、项目现状评估

### 1.1 已有基础
经过前期修复（commit `273a29b`），工程核心编译与高危崩溃隐患已基本清零：
- **原生构建链路打通**：[CMakeLists.txt](../app/src/main/cpp/CMakeLists.txt) 已引入 `lamemp3/*.c` 并统一输出 `libaudiolame.so`，与 [SimpleLame.kt](../app/src/main/java/com/robin/audiolame/SimpleLame.kt) 对齐。
- **JNI 边界防护补全**：[native-lib.cpp](../app/src/main/cpp/native-lib.cpp) 已补充入参判空、声道范围校验、`std::vector` 缓冲区、`lame_init_params` / `fwrite` 错误检查与 `ExceptionCheck()`。
- **编码器基础健壮性提升**：[AudioEncoder.kt](../app/src/main/java/com/robin/audiolame/AudioEncoder.kt) 已修复 `Double as Long` 强转、`seekTo` 模式误传、`BufferInfo` 切片、EOS 重复送帧、`finally` 资源释放、临时文件清理及 `release()` 生命周期；[proguard-rules.pro](../app/proguard-rules.pro) 已添加 JNI keep 规则。

### 1.2 当前核心短板与遗留问题
对照完整可交付应用与高质量音频 SDK 的标准，当前仍存在以下关键缺口：

| 维度 | 现状问题 | 具体代码位置 |
|---|---|---|
| **产品与交互** | 仅有默认 `Hello World!` 模板，无文件导入、波形裁剪、多段排序、试听、参数配置与导出交互 | [MainActivity.kt](../app/src/main/java/com/robin/audiolame/MainActivity.kt)、[activity_main.xml](../app/src/main/res/layout/activity_main.xml) |
| **编解码架构** | 多段拼接时经历「解码 PCM → 编中间 MP3 → 再解 PCM → 二次编 MP3」，存在**二次有损音质劣化**与 MP3 帧边界微静音；整段未压缩 PCM 落盘（44.1kHz 双声道约 10MB/分钟），磁盘 I/O 与空间开销大 | [AudioEncoder.kt](../app/src/main/java/com/robin/audiolame/AudioEncoder.kt#L98-L154) |
| **内核正确性** | ① 未监听 `MediaCodec.INFO_OUTPUT_FORMAT_CHANGED`（HE-AAC 等格式实际输出采样率/声道与轨道声明可能不一致）；② 外部传入 `AudioHolderBean` 需手动填 `sampleRate`/`bitRate`，且存在 `MediaFormat.KEY_BIT_RATE`（单位 bps）与 LAME（单位 kbps）混用风险；③ 单段编码跳过了 `format()` 合法性归一化；④ 仅支持文件路径，不支持 Android 10+ SAF `content://` Uri | [AudioEncoder.kt](../app/src/main/java/com/robin/audiolame/AudioEncoder.kt#L79-L96)、[AudioEncoder.kt](../app/src/main/java/com/robin/audiolame/AudioEncoder.kt#L242-L275) |
| **并发与取消** | 不支持任务中途取消（`release()` 无法打断正在执行的 `MediaCodec` 与 C++ 编码循环）；多任务排队时共享 `decoderHolder` 字段；回调仍在 `HandlerThread` 子线程触发 | [AudioEncoder.kt](../app/src/main/java/com/robin/audiolame/AudioEncoder.kt#L26-L54)、[native-lib.cpp](../app/src/main/cpp/native-lib.cpp#L123-L179) |
| **LAME 能力与兼容** | LAME 版本为 2012 年的 `3.99.5`；仅支持文件级 CBR 转换，不支持流式编码、VBR/ABR、ID3 标签与实时录音编码；未配置 ABI 过滤与 Android 15+ 要求的 **16 KB Page Size** 对齐 | [version.h](../app/src/main/cpp/lamemp3/version.h)、[app/build.gradle](../app/build.gradle) |
| **工程与测试** | Gradle 7.2 / AGP 7.1.2 / Kotlin 1.6.10 / `targetSdk 32` 严重过旧；无真实单元测试与真机编解码集成测试；业务与引擎未模块化 | [build.gradle](../build.gradle)、[app/build.gradle](../app/build.gradle)、[ExampleUnitTest.kt](../app/src/test/java/com/robin/audiolame/ExampleUnitTest.kt) |

---

## 二、产品定位与总体演进路线

建议采用**「引擎与壳应用双轨解耦」**定位：
- **底层（`:audio-engine` 模块）**：打磨为轻量、零大临时文件、支持流式编解码与裁剪拼接的 Android 音频处理库（可独立发布 AAR 供其他项目复用）。
- **上层（`:app` 模块）**：构建完整的本地音频剪辑与 MP3 转码工具应用，覆盖「导入 → 波形裁剪/多段拼接 → 试听 → 参数与标签配置 → 后台导出/分享」闭环。

```mermaid
flowchart LR
    P1["Phase 1 (P0 · 1~2周)<br/>工程现代化与内核补强"] --> P2["Phase 2 (P1 · 2~3周)<br/>模块化与流式编解码重构"]
    P2 --> P3["Phase 3 (P1 · 2~3周)<br/>客户端 UI 与核心业务闭环"]
    P3 --> P4["Phase 4 (P2 · 2~3周)<br/>进阶音频能力与发布就绪"]
```

| 阶段 | 优先级 | 周期 | 核心目标 | 里程碑验收标准 |
|---|---|---|---|---|
| **Phase 1** | P0 | 1~2 周 | 升级构建工具链，补齐内核正确性、取消机制、Uri 输入与基础测试 | 新工具链稳定编译通过；支持 `content://` 与中途取消；核心单测覆盖 |
| **Phase 2** | P1 | 2~3 周 | 拆出 `:audio-engine`，重构为内存流式 JNI 管线，消除二次有损编码与大 PCM 落盘 | 多段异构音频一次无损拼接转 MP3；支持 VBR/ID3 与 Coroutines/Flow |
| **Phase 3** | P1 | 2~3 周 | 实现完整 UI：文件导入、波形裁剪、多段拼接、试听、前台服务导出 | 用户可端到端完成裁剪/拼接并导出 MP3 到系统音乐目录与分享 |
| **Phase 4** | P2 | 2~3 周 | 实时录音转 MP3、音量/淡入淡出/混音、LAME 3.100 与 16 KB 对齐、上架准备 | 覆盖 `arm64-v8a`/`armeabi-v7a` 真机回归与 Release 混淆签名包 |

---

## 三、分阶段详细开发方案

### Phase 1：工程现代化与内核补强（P0）

#### 1.1 工具链与 SDK 升级
- 升级至现代稳定组合：**Gradle 8.x + AGP 8.x + Kotlin 2.x + JDK 17**，`minSdk` 统一提升至 **24**，`compileSdk` / `targetSdk` 升级至 **35+**。
- 升级 CMake 至 `3.22.1+`，在模块 `build.gradle` 中明确 `ndk.abiFilters 'arm64-v8a', 'armeabi-v7a'`，减少产物体积并适配 64 位上架要求。
- 迁移依赖管理至 `gradle/libs.versions.toml`（Version Catalog），预配置 `kotlinx-coroutines-android`、`androidx.lifecycle` 以及 **Jetpack Compose BOM + Material 3 + Navigation Compose** 依赖（移除旧 `viewBinding` 模板依赖）。

#### 1.2 内核正确性与输入源补齐
1. **自动探测音频元数据（MediaProbe）**：
   - 新增 `AudioMetadataExtractor`，通过 `MediaExtractor` 自动读取 `mime`、`durationUs`、`sampleRate`、`channelCount`、`bitRate`（将 bps 规范换算为 kbps），不再依赖调用方手工填写 `AudioHolderBean`。
   - 清理 [AudioHolderBean.kt](../app/src/main/java/com/robin/audiolame/AudioHolderBean.kt) 中未使用的 `name`、`mp3` 字段，或演进为不可变 `data class AudioClip`。
2. **修复解码输出格式变更与单段参数归一化**：
   - 在 [AudioEncoder.kt](../app/src/main/java/com/robin/audiolame/AudioEncoder.kt) 的解码循环中处理 `outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED`，以解码器实际输出的 `KEY_SAMPLE_RATE`、`KEY_CHANNEL_COUNT`、`KEY_PCM_ENCODING` 为准。
   - 单段编码（`list.size == 1`）同样执行合法采样率与比特率归一化，避免非法值传入 LAME 抛异常。
3. **支持 Android 10+ 分区存储（`Uri` 输入）**：
   - 支持接收 `Uri`（通过 `ContentResolver.openAssetFileDescriptor` 传递给 `MediaExtractor.setDataSource(fd, offset, length)`），兼容系统文件选择器返回的 `content://` 资源。
4. **支持任务取消与线程隔离**：
   - 每次转码生成独立 `EncodeTask` 实例与 `AtomicBoolean` 取消标志，消除多任务共享 `decoderHolder` 状态的问题。
   - 在 Kotlin 解码循环与 C++ `native-lib.cpp` 编码循环中轮询取消标志（通过传入取消回调或原子状态），确保 `cancel()` / `release()` 能在数十毫秒内安全终止并清理临时文件。
   - 明确回调派发线程（默认切回 `Dispatchers.Main` 或提供可配置的回调 `Handler`）。

#### 1.3 基础测试建设
- 替换 [ExampleUnitTest.kt](../app/src/test/java/com/robin/audiolame/ExampleUnitTest.kt)：覆盖采样率/比特率档位匹配、bps/kbps 换算、非法时间区间与空列表校验、进度边界值（0~100）。
- 替换 [ExampleInstrumentedTest.kt](../app/src/androidTest/java/com/robin/audiolame/ExampleInstrumentedTest.kt)：内置短测试音频资源（AAC/WAV/MP3），验证真机单段裁剪、多段拼接、异常输入与中途取消。

---

### Phase 2：模块化与流式编解码架构重构（P1）

#### 2.1 模块拆分与独立 AAR 规范
将工程拆分为两个 Gradle 模块：
- **`:audio-engine`**（Android Library，独立 AAR 交付物）：承载 JNI/C++、LAME、解码/重采样/拼接/编码引擎与对外 Kotlin API，零 UI 依赖。
- **`:app`**（Android Application）：通过项目依赖（或本地 Maven AAR）集成 `:audio-engine`，专注 Compose UI 交互、媒体选择、播放预览与前台服务调度。

针对 `:audio-engine` 作为独立 AAR 的工程化要求：
- **公开 API 边界冻结**：开启 Kotlin `explicitApi()` 模式，仅将 `AudioPipeline`、`AudioClip`、`ExportConfig`、`Id3Meta`、`EncodeEvent`、`LameStreamEncoder` 等稳定契约暴露为 `public`，内部实现一律标记为 `internal`。
- **自带混淆规则（Consumer ProGuard）**：配置 `consumerProguardFiles("consumer-rules.pro")`，将 JNI 入口与原生回调 keep 规则打入 AAR，下游接入方开启 R8/ProGuard 时无需手动配置。
- **独立发布配置**：接入 `maven-publish` 插件，支持一键发布 `release` AAR + `sourcesJar` 至 `MavenLocal`（及后续 JitPack / 私有 Maven 仓库），遵循语义化版本（SemVer）。
- **Native 打包隔离**：确保 `libaudiolame.so` 仅通过 `:audio-engine` 随 AAR 打包输出（`arm64-v8a` / `armeabi-v7a`），`:app` 不再保留任何 C++/CMake 配置。

#### 2.2 JNI 流式编码接口重构（核心架构升级）
将当前「文件到文件阻塞式 `SimpleLame.convert`」升级为**会话句柄式流式 API**，彻底消除临时大 `.pcm` 文件与多段拼接时的二次有损 MP3 编解码：

```mermaid
flowchart LR
    Src1["Clip 1 (AAC/WAV/MP3)"] --> Dec["MediaExtractor + MediaCodec<br/>按区间解码输出 PCM Chunk"]
    Src2["Clip 2 (异构采样率/声道)"] --> Dec
    Dec --> Norm["PCM 归一化器<br/>声道转换 + 重采样(Resampler)"]
    Norm --> Lame["LameStreamEncoder (JNI Handle)<br/>encodePcm() 内存流式编码"]
    Lame --> Out["BufferedOutputStream<br/>直接写入目标 MP3 / Uri"]
```

**Native 接口设计（`LameStreamEncoder`）**：
- `nativeInit(inSampleRate, inChannels, outSampleRate, outChannels, bitrateKbps, vbrMode, vbrQuality, quality, id3Meta): Long` → 返回 `lame_global_flags*` 句柄指针（封装在 C++ Context 结构体中）。
- `nativeEncodeInterleaved(handle: Long, pcm: ShortArray, samplesPerChannel: Int, mp3Out: ByteArray): Int` → 编码一帧 PCM 块，返回写入 `mp3Out` 的字节数。
- `nativeFlush(handle: Long, mp3Out: ByteArray): Int` → 冲刷 LAME 内部剩余帧。
- `nativeWriteVbrTag(handle: Long, mp3PathOrFd: Int): Int` → 回写 Xing/LAME VBR Header，确保播放器正确显示总时长与拖动 seek。
- `nativeClose(handle: Long)` → 释放 `lame_t` 与上下文，配合 Kotlin `AutoCloseable` 保证不泄漏。

#### 2.3 多段异构音频一次无损拼接
- 引入轻量级 PCM 重采样与声道归一化（如 C/C++ 线性/Sinc 插值或集成轻量 `libsamplerate` / `oboe` 重采样思路），将多段不同采样率（如 48kHz 与 44.1kHz）与声道（Mono/Stereo）在 **PCM 阶段** 统一到目标格式后，连续送入同一个 `LameStreamEncoder` 实例。
- **收益**：消除二次有损 MP3 编解码、消除拼接处 MP3 帧填充静音、磁盘临时空间降至接近 0、整体耗时预计降低 40%~60%。

#### 2.4 扩展编码能力与现代 Kotlin API
- **编码模式**：支持 CBR（恒定码率）、VBR（动态码率 `V0~V9`）、ABR（平均码率）。
- **ID3v2 元数据**：通过 LAME 内置 `id3tag_*` 接口支持写入标题、艺术家、专辑、年份、注释与封面图。
- **Coroutines / Flow API**：
  ```kotlin
  interface AudioPipeline {
      fun exportMp3(
          clips: List<AudioClip>,
          output: OutputTarget, // File 或 ContentUri
          config: ExportConfig
      ): Flow<EncodeEvent> // Progress(percent, stage) / Completed(uri) / Failed(error)
  }
  ```
  自动响应 Coroutine `CancellationException`，天然适配 ViewModel 与前台服务生命周期。

---

### Phase 3：客户端 UI 与核心业务闭环（P1）

#### 3.1 核心功能页面规划
全面采用 **Jetpack Compose + Material 3 + MVVM（ViewModel + StateFlow 单向数据流）**，配合 `Navigation Compose` 管理路由与 `Media3 (ExoPlayer)` 实现片段试听：

1. **首页 / 项目工作台（HomeScreen）**
   - 导入本地音频：通过 `rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments())` 调用系统文件选择器，并支持 `MediaStore.Audio` 扫描（适配 Android 13+ `READ_MEDIA_AUDIO`）。
   - 最近导出记录列表（`LazyColumn`）：支持快捷播放、查看音频信息（时长/码率/大小）、重命名、分享、删除。
2. **音频剪辑与拼接页（EditorScreen）**
   - **波形可视化（`WaveformEditor` Composable）**：基于 Compose `Canvas` 绘制振幅峰值波形，结合 `pointerInput` 手势支持双指缩放、拖动与双滑块精准区间裁剪。
   - **精准区间微调与试听**：支持起止时间毫秒级微调按钮，结合 `Media3 ExoPlayer` 按选定区间循环试听。
   - **多段拼接管理**：支持添加多段音频、拖拽排序、单段删除与切换选中裁剪。
3. **导出配置与进度页（ExportScreen / ModalBottomSheet）**
   - Material 3 分段按钮 / 芯片选择预设档位（语音 64kbps / 标准 128kbps / 高品 192kbps / 极品 320kbps）与自定义参数（CBR/VBR、采样率、单/双声道）。
   - ID3 标签编辑表单（歌名、歌手、专辑）。
   - **后台安全转码**：使用 `ForegroundService`（`foregroundServiceType="dataSync"` 或 `mediaProcessing`，适配 Android 14/15）展示系统通知栏进度条，防止切后台被杀进程；支持通知栏与页面一键取消。
   - **导出与分享**：通过 `MediaStore.Audio.Media` 写入 `Music/AudioLame/` 公共目录，并通过 `FileProvider` 支持系统分享。

---

### Phase 4：进阶音频能力与发布就绪（P2）

#### 4.1 进阶音频处理能力
1. **实时录音直出 MP3**：
   - 基于 `AudioRecord` 采集 PCM 流，复用 Phase 2 的 `LameStreamEncoder` 边录边编为 MP3，支持暂停/继续与实时分贝波形展示。
2. **PCM 级基础音效**：
   - 音量增益 / 响度归一化（避免爆音的软限幅 Soft Clipping）。
   - 片段首尾**淡入淡出（Fade In / Fade Out）**与多段交叉淡化（Crossfade），提升拼接听感。
   - 多轨混音（如人声 + 背景音乐按比例混合）。

#### 4.2 原生层升级与商店合规
- **评估升级 LAME 3.100**：替换当前 2012 年的 LAME `3.99.5`（修复多个历史 CVE 与边界崩溃），并开启 `-Wall -Wextra` 编译检查。
- **16 KB Page Size 适配**：升级 NDK 至 r27+ 并在 CMake 链接参数中配置 `-Wl,-z,max-page-size=16384`，满足 Android 15+ 及 Google Play 合规要求。
- **Release 构建完善**：配置签名注入（从环境变量/本地 keystore 读取，不入库）、开启 `minifyEnabled true` 与 `shrinkResources true`，验证混淆包下 JNI 回调与流式编解码全链路正常。

---

## 四、目标工程架构与目录规划

```text
AudioLame/
├── gradle/
│   └── libs.versions.toml          # 统一依赖版本管理
├── docs/
│   ├── code-audit-report.md        # 代码审查报告
│   └── development-plan.md         # 本文档
├── audio-engine/                   # 独立音频处理引擎模块 (Android Library / AAR)
│   ├── build.gradle.kts            # explicitApi + maven-publish + CMake
│   ├── consumer-rules.pro          # 随 AAR 打包的 JNI Keep 规则
│   └── src/main/
│       ├── cpp/
│       │   ├── CMakeLists.txt
│       │   ├── lame_stream_jni.cpp # 流式 JNI 桥接（Handle 管理 + ID3 + VBR）
│       │   ├── pcm_resampler.cpp   # 轻量 PCM 重采样与声道归一化
│       │   └── lamemp3/            # LAME 源码（计划升级至 3.100）
│       └── java/com/robin/audiolame/engine/
│           ├── model/              # AudioClip, ExportConfig, Id3Meta, EncodeEvent
│           ├── probe/              # AudioMetadataExtractor, WaveformExtractor
│           ├── codec/              # MediaCodecPcmDecoder, LameStreamEncoder
│           ├── recorder/           # Mp3AudioRecorder (Phase 4)
│           └── AudioPipeline.kt    # 对外统一 Flow/Coroutines 入口
└── app/                            # 客户端应用模块 (Jetpack Compose + Material 3)
    ├── build.gradle.kts
    └── src/main/java/com/robin/audiolame/
        ├── ui/
        │   ├── theme/              # Material 3 Color / Typography / Theme
        │   ├── components/         # WaveformEditor(Canvas), RangeSlider 等复用组件
        │   ├── navigation/         # NavHost 路由定义
        │   ├── home/               # HomeScreen + HomeViewModel
        │   ├── editor/             # EditorScreen + EditorViewModel
        │   ├── export/             # ExportSheet/Screen + ExportViewModel
        │   └── recorder/           # RecorderScreen (Phase 4)
        ├── service/                # AudioExportForegroundService
        └── data/                   # MediaStore 导出、历史记录持久化
```

---

## 五、测试与质量保障策略

| 测试层级 | 覆盖范围 | 执行方式 |
|---|---|---|
| **JVM 单元测试** | 参数归一化、bps/kbps 换算、时间区间校验、波形抽样算法、ViewModel 状态流转 | `./gradlew :audio-engine:testDebugUnitTest :app:testDebugUnitTest` |
| **真机集成测试（Instrumented）** | AAC/WAV/M4A/MP3 解码裁剪、异构多段无损拼接、VBR/CBR 输出校验（用 `MediaExtractor` 反读验证时长与格式）、中途取消无泄漏、SAF `Uri` 读写 | `./gradlew connectedDebugAndroidTest` |
| **原生层健壮性验证** | C++ 编译器告警清零、大文件（>1 小时音频）内存峰值监控（目标 RSS 稳定无增长）、`arm64-v8a` / `armeabi-v7a` 双架构与 16 KB 对齐检查 | NDK `llvm-readelf` + Android Studio Profiler |
| **兼容性矩阵** | Android 8 / 10 / 13 / 15 分区存储权限、前台服务通知权限、主流厂商 `MediaCodec` 差异 | 真机 + 模拟器覆盖 |

---

## 六、已确认技术决策与约束

| 决策项 | 确认结论 | 对方案的影响 |
|---|---|---|
| **UI 技术栈** | Jetpack Compose + Material 3 | `:app` 移除旧 XML/ViewBinding 模板，采用 Compose + Material 3 + Navigation Compose + `Canvas` 波形组件 |
| **引擎模块交付** | `:audio-engine` 作为独立 AAR | 开启 `explicitApi()`、配置 `consumer-rules.pro` 与 `maven-publish`，Native 代码与 `.so` 完全收口至 `:audio-engine` |
| **最低系统版本** | `minSdk = 24`（Android 7.0） | 统一使用 API 24+ 媒体与 NDK 能力，简化低版本兼容分支 |

> 后续可直接按 **Phase 1（工具链升级 + 内核补强 + 基础单测）** 启动实施。
