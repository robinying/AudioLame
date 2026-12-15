# AudioLame

基于 Android `MediaExtractor` / `MediaCodec` 与原生 **LAME** 编码器的轻量级流式音频处理引擎与本地音频剪辑应用。

工程采用 **引擎与客户端解耦** 的双模块架构：
- **`:audio-engine`**：独立 Android Library（可打包发布 AAR），提供零临时大文件 PCM 落盘的流式 MP3 编码、异构音轨无损拼接、PCM 音效处理、双轨混音与实时录音直出 MP3 能力。
- **`:app`**：基于 **Jetpack Compose + Material 3** 的客户端应用，完整覆盖导入、波形裁剪、多段拼接、试听、后台流式导出与实时录音。

---

## 核心特性

- **流式 LAME JNI 编码**：Handle 会话式原生桥接，解码 PCM 分块经内存直入 LAME，无需生成体积庞大的临时 `.pcm` 文件。
- **异构音轨一次无损拼接**：内置状态保持 C++ PCM 重采样与声道归一化（`PcmResampler`），不同采样率与声道的片段在 PCM 阶段统一格式后一次性编码为 MP3，彻底消除二次有损编解码损耗。
- **多模式编码与元数据**：支持 **CBR / VBR / ABR**、Xing/LAME VBR Header 回写及 **ID3v2** 标签（标题、艺术家、专辑、年份、注释）。
- **PCM 级音效与混音**：支持软限幅音量增益（`-12 dB ~ +12 dB`）、淡入/淡出包络及双轨背景音乐混音。
- **实时录音直出 MP3**：`AudioRecord` 采集 PCM 流实时编码为 MP3，支持暂停/继续、实时电平表与自动导入剪辑队列。
- **现代 Android 适配**：
  - `minSdk = 24`（Android 7.0+），`compileSdk = targetSdk = 35`。
  - 支持 Android 10+ 分区存储（SAF `content://` 输入与 `MediaStore` `Music/AudioLame/` 输出）。
  - 前台服务（`ForegroundService`）后台安全转码与通知栏进度/取消控制。
  - 原生库适配 `arm64-v8a` / `armeabi-v7a` 与 Android 15+ **16 KB Page Size** 对齐（`-Wl,-z,max-page-size=16384`）。

---

## 工程结构

```text
AudioLame/
├── gradle/
│   └── libs.versions.toml                  # Version Catalog 依赖管理
├── docs/
│   ├── development-plan.md                 # 架构演进与开发方案
│   └── code-audit-report.md                # 代码审查报告
├── audio-engine/                           # 独立音频处理引擎 (Android Library / AAR)
│   ├── build.gradle.kts                    # explicitApi + maven-publish + CMake
│   ├── consumer-rules.pro                  # 随 AAR 分发的 JNI R8/ProGuard 规则
│   └── src/main/
│       ├── cpp/
│       │   ├── CMakeLists.txt
│       │   ├── lame_stream_jni.cpp         # 流式 LAME 与重采样 JNI 桥接
│       │   ├── pcm_processor.{h,cpp}       # 状态保持 PCM 重采样与声道归一化
│       │   └── lamemp3/                    # LAME C 源码
│       └── java/com/robin/audiolame/engine/
│           ├── AudioPipeline.kt            # Flow/Coroutines 导出与混音管线
│           ├── codec/                      # MediaCodecPcmDecoder, LameStreamEncoder, AudioFormatNormalizer
│           ├── probe/                      # AudioMetadataExtractor (元数据探测与波形抽样)
│           ├── recorder/                   # Mp3AudioRecorder (实时录音直出 MP3)
│           └── model/                      # AudioClip, ExportConfig, Id3Metadata, EncodeEvent
└── app/                                    # Jetpack Compose + Material 3 客户端
    └── src/main/java/com/robin/audiolame/
        ├── MainActivity.kt
        ├── data/ExportRepository.kt        # MediaStore 导出、记录查询与 FileProvider 分享
        ├── service/AudioExportForegroundService.kt
        └── ui/
            ├── StudioViewModel.kt
            ├── theme/Theme.kt
            ├── components/WaveformEditor.kt
            └── screens/                    # HomeScreen, EditorScreen, ExportSheet, RecorderScreen
```

---

## 环境要求

| 工具 | 推荐版本 |
|---|---|
| JDK | 17+ |
| Gradle / AGP | Gradle 8.13 / AGP 8.9.1 |
| Kotlin | 2.1.20 |
| Android SDK | `compileSdk 35` / `minSdk 24` |
| NDK / CMake | NDK 27+（默认配置 `28.2.13676358`）/ CMake `3.22.1` |

---

## 快速开始

### 1. 编译与测试

```bash
# 运行 JVM 单元测试
./gradlew :audio-engine:testDebugUnitTest :app:testDebugUnitTest

# 构建 Debug / Release APK（Release 开启 R8 混淆与资源压缩）
./gradlew :app:assembleDebug :app:assembleRelease

# 在已连接的 Android 设备/模拟器上运行真机集成测试
./gradlew :audio-engine:connectedDebugAndroidTest :app:connectedDebugAndroidTest
```

### 2. 构建并发布独立 `:audio-engine` AAR

```bash
# 打包 Release AAR（内置 arm64-v8a / armeabi-v7a .so 与 consumer-rules.pro）
./gradlew :audio-engine:assembleRelease

# 发布至本地 Maven 仓库 (~/.m2/repository)
./gradlew :audio-engine:publishToMavenLocal
```

其他工程接入坐标示例：

```kotlin
dependencies {
    implementation("com.robin.audiolame:audio-engine:1.0.0")
}
```

### 3. Release 签名配置（可选）

Release 构建支持通过环境变量注入正式签名，避免在仓库中保存任何密钥信息：

```bash
export AUDIOLAME_KEYSTORE_PATH=/path/to/release.keystore
export AUDIOLAME_KEYSTORE_PASSWORD=your_store_password
export AUDIOLAME_KEY_ALIAS=your_key_alias
export AUDIOLAME_KEY_PASSWORD=your_key_password

./gradlew :app:assembleRelease
```

---

## `:audio-engine` 核心用法示例

### 流式裁剪、多段拼接并导出 MP3

```kotlin
val pipeline = AudioPipeline(context)

val clips = listOf(
    AudioClip(
        source = AudioSource.ContentUri(uri1),
        displayName = "clip1.m4a",
        durationMs = 5000L,
        startMs = 500L,
        endMs = 4000L,
        gainDb = 1.5f,
        fadeInMs = 200L,
        fadeOutMs = 200L,
    ),
    AudioClip(
        source = AudioSource.FilePath("/path/to/clip2.wav"),
        displayName = "clip2.wav",
        durationMs = 3000L,
    ),
)

val config = ExportConfig(
    sampleRate = 44100,
    channelCount = 2,
    bitrateMode = BitrateMode.VBR,
    vbrQuality = 2,
    id3 = Id3Metadata(title = "Mix Demo", artist = "AudioLame"),
)

pipeline.exportMp3(
    clips = clips,
    output = OutputTarget.FileTarget(outputFile),
    config = config,
).collect { event ->
    when (event) {
        is EncodeEvent.Progress -> println("${event.stage}: ${event.percent}%")
        is EncodeEvent.Completed -> println("Done: ${event.outputPath} (${event.fileSizeBytes} bytes)")
    }
}
```

### 实时录音直出 MP3

```kotlin
val recorder = Mp3AudioRecorder()
// 需确保已获取 android.permission.RECORD_AUDIO 权限
recorder.start(outputFile)
// recorder.pause() / recorder.resume()
val mp3File = recorder.stop()
```

---

## 相关文档

- [开发方案与架构规划](docs/development-plan.md)
- [代码审查报告](docs/code-audit-report.md)
