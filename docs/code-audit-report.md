# 代码审查报告 — AudioLame

> 审查范围：全仓（`:app` 模块 Kotlin 业务层、JNI C++ 桥接层、CMake/Gradle 构建配置、Manifest；第三方 `lamemp3` C 源码仅做版本与入口核验）　|　审查方式：codebase-memory 知识图谱 + 手动 grep/逐行静态审查
> 节点数：1091　|　边数：7505　|　日期：2026-12-08

## 概述

AudioLame 是一个基于 Android `MediaExtractor` / `MediaCodec` 与原生 LAME（3.99.5）实现音频解码裁剪、多段拼接并转码为 MP3 的 Android 工程（当前仅包含核心编码器类与默认 `MainActivity` 模板）。整体工程健康度**较低（不可直接编译运行）**：构建层面存在原生库命名不一致及 `CMakeLists.txt` 未实际引入 `lamemp3` 源文件的问题；业务逻辑与 JNI 边界层面存在多处**必现运行时崩溃**（`Double as Long` 强转、`System.loadLibrary` 报错）、**原生内存/文件描述符与 `MediaCodec` 资源泄漏**、**Android 10+ 分区存储失效**以及 **C++ 栈溢出/空指针解引用**隐患。

最值得优先处理的高危方向：
1. **构建与 JNI 链接断裂**：修复 `CMakeLists.txt` 与 `SimpleLame.loadLibrary` 名称对齐并接入 `lamemp3` 源码，补全 JNI 空指针与参数校验。
2. **`AudioEncoder` 运行时崩溃与资源泄漏**：修复 `Double as Long` 必现崩溃、`MediaCodec`/`MediaExtractor`/`OutputStream` 异常路径泄漏，以及硬编码外部存储路径问题。

---

## 风险清单

### 一、权限 / Manifest / 构建配置

#### 1. CMake 未引入 `lamemp3` 源文件且动态库名与 `loadLibrary` 不一致 （高）
- **位置**：`app/src/main/cpp/CMakeLists.txt:17-27`、`app/src/main/java/com/robin/audiolame/SimpleLame.kt:16-18`
- **问题**：
  ```cmake
  # app/src/main/cpp/CMakeLists.txt:17-27
  add_library(
          audiolame
          SHARED
          native-lib.cpp
          #lamemp3
          ${lamemp3})
  ```
  ```kotlin
  // app/src/main/java/com/robin/audiolame/SimpleLame.kt:16-18
  init {
      System.loadLibrary("native-lib")
  }
  ```
  1）`${lamemp3}` 变量在 `CMakeLists.txt` 中从未通过 `file(GLOB ...)` 或 `set(...)` 定义，导致 `app/src/main/cpp/lamemp3/*.c` 未被编入目标库，编译链接阶段会因找不到 `lame_init` 等符号而失败。
  2）`CMakeLists.txt` 生成的共享库名为 `audiolame`（`libaudiolame.so`），而 `SimpleLame` 加载的是 `"native-lib"`（`libnative-lib.so`），运行时必然抛出 `UnsatisfiedLinkError`。
- **建议**：统一库名并显式收集 `lamemp3` 源文件（或根据需要保留对应 C 文件）：
  ```cmake
  file(GLOB lamemp3 "${CMAKE_CURRENT_SOURCE_DIR}/lamemp3/*.c")
  add_library(
          audiolame
          SHARED
          native-lib.cpp
          ${lamemp3})
  target_include_directories(audiolame PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/lamemp3")
  ```
  同时将 `SimpleLame.kt:17` 修改为 `System.loadLibrary("audiolame")`。

#### 2. 缺失存储权限声明且硬编码废弃的外部存储根目录 （高）
- **位置**：`app/src/main/AndroidManifest.xml:1-23`、`app/src/main/java/com/robin/audiolame/AudioEncoder.kt:62-63, 75-76`
- **问题**：
  ```kotlin
  // AudioEncoder.kt:62-63
  val pcm =
      Environment.getExternalStorageDirectory().absolutePath + "/robin/" + System.currentTimeMillis() + ".pcm"
  ```
  `AndroidManifest.xml` 未声明任何存储权限（如 `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE`），而 `AudioEncoder` 直接在 `Environment.getExternalStorageDirectory()` 下拼接 `/robin/` 路径。项目配置为 `targetSdk 32`（`app/build.gradle:12`），在 Android 10+ 分区存储下直接通过文件路径在外部存储根目录建文件会被拒绝访问；此外代码未调用 `parentFile?.mkdirs()`，若 `/robin/` 目录不存在会直接 `FileNotFoundException`。
- **建议**：将中间临时文件（`.pcm` 与中间 `.mp3`）改存至外部注入的 `context.cacheDir`（应用私有目录无需存储权限，也符合分区存储规范）；仅对输入/输出目标 URI 或文件做校验并提前创建父目录：
  ```kotlin
  class AudioEncoder(private val cacheDir: File) {
      // ...
      val workDir = File(cacheDir, "audio_lame").apply { mkdirs() }
      val pcm = File(workDir, "${System.currentTimeMillis()}_tmp.pcm").absolutePath
  ```

#### 3. TargetSDK / 构建工具链过旧，Release 未配置签名与代码混淆 （中）
- **位置**：`app/build.gradle:7-12, 24-28`、`app/proguard-rules.pro:1-21`
- **问题**：
  ```groovy
  // app/build.gradle:7-12, 24-28
  compileSdk 32
  defaultConfig {
      minSdk 21
      targetSdk 32
      ...
  }
  buildTypes {
      release {
          minifyEnabled false
          proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'
      }
  }
  ```
  `targetSdk 32` 低于当前主流上架要求（Android 14/15）；`release` 构建未配置 `signingConfig` 且 `minifyEnabled false`。此外，`app/proguard-rules.pro` 为空，若未来开启 `minifyEnabled true`，被 JNI 反射回调的 `AudioEncoder.setProgress(JJ)V` 与 `SimpleLame` 会因混淆导致崩溃。
- **建议**：在 `app/proguard-rules.pro` 提前补充 JNI keep 规则，并按需升级 `compileSdk`/`targetSdk` 及补充正式签名配置：
  ```proguard
  -keep class com.robin.audiolame.SimpleLame { *; }
  -keepclassmembers class com.robin.audiolame.AudioEncoder {
      public void setProgress(long, long);
  }
  ```

---

### 二、安全 / 注入 / 密钥

> 注：经排查，项目中不存在硬编码密钥/Token/内网 IP、WebView、Zip 解压、外部命令执行或框架隐藏 API 反射；本维度主要风险集中在 **JNI / Native 边界安全校验缺失**。

#### 1. JNI 入口缺少空指针与通道数边界校验，存在 C++ 栈溢出与空指针崩溃风险 （高）
- **位置**：`app/src/main/cpp/native-lib.cpp:16-36`、`app/src/main/java/com/robin/audiolame/SimpleLame.kt:10-14`
- **问题**：
  ```cpp
  // native-lib.cpp:21-36
  const char *jwav = env->GetStringUTFChars(jwav_, 0);
  const char *jmp3 = env->GetStringUTFChars(jmp3_, 0);

  short int wav_buffer[INBUFSIZE*outChannel];
  unsigned char mp3_buffer[MP3BUFSIZE];
  struct stat st;
  stat(jwav, &st );
  jclass cls = env->GetObjectClass(encoder);
  jmethodID mid = env->GetMethodID(cls, "setProgress", "(JJ)V");

  FILE* fwav = fopen(jwav,"rb");
  FILE* fmp3 = fopen(jmp3,"wb");
  ```
  1）`SimpleLame.convert` 将 `encoder`、`jwav`、`jmp3` 均声明为可空类型（`AudioEncoder?`, `String?`, `String?`），C++ 侧未判空直接传入 `GetStringUTFChars` / `GetObjectClass`，传入 `null` 会触发 JNI Abort。
  2）`wav_buffer[INBUFSIZE*outChannel]` 为非标准 C++ 变长数组（VLA）：若 `outChannel <= 0` 会导致缓冲区大小为 0/负数（`fread` 读取 0 字节导致异常行为或死循环）；若 `outChannel` 过大则直接栈溢出。
  3）`stat`、`fopen`、`GetMethodID` 均未检查失败返回。若 `fopen` 返回 `nullptr`，后续 `fread`/`fwrite`/`fclose` 将直接触发 `SIGSEGV`。
- **建议**：校验全部入参（`outChannel` 限定为 `1` 或 `2`、字符串与 `encoder` 判空），将 `wav_buffer` 改为固定上限栈数组或 `std::vector<short>`，并对 `stat` 与 `fopen` 做错误检查及资源清理：
  ```cpp
  if (encoder == nullptr || jwav_ == nullptr || jmp3_ == nullptr) return;
  if (outChannel <= 0 || outChannel > 2) return;
  const char *jwav = env->GetStringUTFChars(jwav_, nullptr);
  const char *jmp3 = env->GetStringUTFChars(jmp3_, nullptr);
  if (!jwav || !jmp3) { /* release non-null and return */ }
  std::vector<short int> wav_buffer(INBUFSIZE * outChannel);
  FILE *fwav = fopen(jwav, "rb");
  FILE *fmp3 = fopen(jmp3, "wb");
  if (!fwav || !fmp3) {
      if (fwav) fclose(fwav);
      if (fmp3) fclose(fmp3);
      env->ReleaseStringUTFChars(jwav_, jwav);
      env->ReleaseStringUTFChars(jmp3_, jmp3);
      return;
  }
  ```

#### 2. JNI 未检查 LAME 编码返回值及 Java 异常状态，可能导致越界写入或 JNI Fatal Error （高）
- **位置**：`app/src/main/cpp/native-lib.cpp:37-65`
- **问题**：
  ```cpp
  // native-lib.cpp:46, 54-64
  lame_init_params(lameConvert);
  ...
  env->CallVoidMethod(encoder,mid,(long)st.st_size,total);
  ...
  if (outChannel == 2){
      write = lame_encode_buffer_interleaved(lameConvert,wav_buffer,read,mp3_buffer,MP3BUFSIZE);
  }else{
      write = lame_encode_buffer(lameConvert,wav_buffer,wav_buffer,read,mp3_buffer,MP3BUFSIZE);
  }
  ...
  fwrite(mp3_buffer, sizeof(unsigned char), (size_t) write, fmp3);
  ```
  1）`lame_init()` 未判空，`lame_init_params()` 返回 `< 0`（参数非法）时未中止。
  2）当 `lame_encode_buffer*` 或 `lame_encode_flush` 返回负数错误码（如 `-1`/`-2`）时，第 64 行将负值 `write` 强转为 `(size_t) write`，会变成极大无符号整数并传入 `fwrite`，导致越界读崩溃或写坏输出文件。
  3）循环内每次 `CallVoidMethod` 后未检查 `env->ExceptionCheck()`，若 Kotlin 回调抛出异常（如 `setProgress` 除零），下一次 JNI 调用会直接触发 JNI Fatal Error。
- **建议**：检查 `lame_init_params(lameConvert) < 0`；仅当 `write > 0` 时调用 `fwrite`，`write < 0` 时中止循环并清理资源；在 `CallVoidMethod` 后检查 `if (env->ExceptionCheck()) { env->ExceptionClear(); break; }`。

---

### 三、内存 / 生命周期 / 资源

#### 1. `Double as Long` 强转导致运行时 100% 抛出 `ClassCastException` （高）
- **位置**：`app/src/main/java/com/robin/audiolame/AudioEncoder.kt:134-135`、`app/src/main/java/com/robin/audiolame/AudioHolderBean.kt:6-7`
- **问题**：
  ```kotlin
  // AudioEncoder.kt:134-135
  val startTime = (holder.start * 1000 * 1000) as Long
  val endTime = (holder.end * 1000 * 1000) as Long
  ```
  `AudioHolderBean.start` 与 `end` 均为 `Double`，乘法表达式结果为 `Double`。在 Kotlin 中对 `Double` 执行 `as Long` 强转编译可通过，但运行时必然抛出 `ClassCastException: java.lang.Double cannot be cast to java.lang.Long`。
- **建议**：改用数值转换方法 `.toLong()`：
  ```kotlin
  val startTime = (holder.start * 1_000_000).toLong()
  val endTime = (holder.end * 1_000_000).toLong()
  ```

#### 2. `MediaCodec`、`MediaExtractor` 与 `OutputStream` 未在 `finally` 中释放且异常后继续解引用 `null` （高）
- **位置**：`app/src/main/java/com/robin/audiolame/AudioEncoder.kt:101-118, 137-223, 231-282`
- **问题**：
  ```kotlin
  // AudioEncoder.kt:156-158, 175, 220-222
  } catch (e: IOException) {
      e.printStackTrace()
  }
  ...
  while (true) {
      extractorInputBuffer(audioExtractor, audioDecoder)
      val outIndex = audioDecoder!!.dequeueOutputBuffer(info, 50000)
  ...
  audioDecoder.stop()
  audioDecoder.release()
  audioExtractor.release()
  ```
  1）`decoderPCM` 和 `encoderMP3` 捕获 `IOException` 后仅打印堆栈并继续往下执行，一旦初始化失败或源文件无音频轨道，`audioDecoder` 为 `null`，第 175/253/286 行的 `!!` 会直接抛 `NullPointerException`。
  2）`audioDecoder.stop()` / `release()`、`audioExtractor.release()` 以及 `pcmos` 输出流均未放入 `finally`（或 `use {}`）中，异常发生时原生编解码器句柄与文件描述符会永久泄漏。
- **建议**：使用 `try ... finally` 统一保证 `MediaCodec`、`MediaExtractor` 与 `FileOutputStream` 的释放；初始化失败或未找到 `"audio/"` 轨道时立即失败返回并通知回调。

#### 3. `MediaExtractor.seekTo` 参数误传、`ByteBuffer` 切片越界与 EOS 无限送帧 （高）
- **位置**：`app/src/main/java/com/robin/audiolame/AudioEncoder.kt:148, 177-186, 255-262, 285-310`
- **问题**：
  1）第 148 行 `audioExtractor.seekTo(startTime, audioTrackIndex)` 将轨道索引误当成 `seekTo` 的第二个参数 `mode`（应为 `MediaExtractor.SEEK_TO_PREVIOUS_SYNC` / `CLOSEST_SYNC`）。
  2）第 184-185 行、260-261 行读取输出缓冲区时直接取 `data!!.remaining()`，未根据 `info.offset` 与 `info.size` 设置 `data.position(info.offset)` 与 `data.limit(info.offset + info.size)`，可能读入脏数据。
  3）`extractorInputBuffer` 未记录输入是否已达 EOS；当 `mediaExtractor.advance()` 返回 `false` 后，若解码器仍在输出剩余帧，下一次循环还会继续调用 `dequeueInputBuffer` 并重复送入 `BUFFER_FLAG_END_OF_STREAM`。
- **建议**：
  ```kotlin
  // seekTo 使用明确的 mode 常量
  audioExtractor.seekTo(startTime, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

  // 读取输出 ByteBuffer 前按 BufferInfo 裁剪范围
  data.position(info.offset)
  data.limit(info.offset + info.size)
  val bytes = ByteArray(info.size)
  data.get(bytes)
  ```
  并在解码循环中增加 `var inputSawEos = false`，送入 `BUFFER_FLAG_END_OF_STREAM` 后置为 `true` 不再调用 `extractorInputBuffer`。

#### 4. 进度计算与空列表缺少保护，存在多处除零（`ArithmeticException`）及越界风险 （高）
- **位置**：`app/src/main/java/com/robin/audiolame/AudioEncoder.kt:42, 171, 195, 269, 332`
- **问题**：
  - 第 42 行直接访问 `list[0]`，若传入空列表会 `IndexOutOfBoundsException`。
  - 第 195 行 `duration = endTime - startTime`，若 `end <= start` 则 `duration <= 0`，计算进度发生 `/ by zero`。
  - 第 269 行使用 `duration`（前序 `decoderPCM` 累计的微秒数），若 `duration == 0L` 同样除零。
  - 第 332 行 `setProgress(size: Long, total: Long)` 直接 `total * 50 / size`，当 `pcm` 文件为空或 C++ 侧 `stat` 失败导致 `size == 0L` 时触发除零崩溃。
- **建议**：在 `encoders` 入口校验 `if (list.isEmpty())`；所有进度除法前增加 `if (duration > 0)` / `if (size > 0)` 保护。

#### 5. 临时 PCM/MP3 文件从未清理，且同毫秒循环会造成文件名碰撞覆盖 （高）
- **位置**：`app/src/main/java/com/robin/audiolame/AudioEncoder.kt:62-87, 97-128`
- **问题**：
  当 `list.size > 1` 时，第 75-76 行在循环内使用 `System.currentTimeMillis() + ".mp3"` 生成中间文件；如果单段音频处理耗时不足 1ms，相邻两段会生成**相同路径**并互相覆盖，`mp3s` 列表中也会存入重复路径。同时，整个流程结束（包括单段与多段）后，临时 `.pcm` 文件与 `mp3s` 中所有中间 `.mp3` 文件均未被删除，持续占用磁盘空间。
- **建议**：为中间文件加上循环索引或使用 `File.createTempFile("seg_${index}_", ".mp3", workDir)`；在 `encoders` 的 `finally` 块中清理 `pcm` 与 `mp3s` 临时文件（注意 `list.size == 1` 时 `mp3 == path`，切勿误删最终输出文件）。

#### 6. `HandlerThread` 无生命周期停止与资源解绑机制 （中）
- **位置**：`app/src/main/java/com/robin/audiolame/AudioEncoder.kt:14-16, 355-359`
- **问题**：`init` 块中直接启动了名为 `"AudioEncoder"` 的 `HandlerThread`，但整个类没有提供 `release()` / `destroy()` 方法去调用 `audioThread.quitSafely()` 与置空 `encoderListener`。如果页面销毁而未解绑监听，`HandlerThread` 及回调持有的外部页面引用将一直泄漏。
- **建议**：新增 `release()` 方法，在销毁时清理消息队列、退出线程并释放回调：
  ```kotlin
  fun release() {
      encoderListener = null
      audioHandler.removeCallbacksAndMessages(null)
      audioThread.quitSafely()
  }
  ```

#### 7. 多段音频拼接未做重采样/声道归一化且经历两次有损 MP3 编解码 （中）
- **位置**：`app/src/main/java/com/robin/audiolame/AudioEncoder.kt:45-59, 67-124`
- **问题**：多段输入音频各自经 `MediaCodec` 解码为 PCM 后，采样率与声道数仍为各源音频的原始格式（`encoders` 仅用 `min(sampleRate)` 和 `min(channelCount)` 作为后续目标编码参数，传入 `SimpleLame.convert` 的 `inSampleRate` 为 `holder.sampleRate`，但 `outChannel` 却直接传了全局最小 `channelCount`）。若一段为双声道、另一段为单声道，传入单声道 PCM 给双声道 LAME 编码（`native-lib.cpp:56`）会按错误步长交错读取，产生严重破音与越界读风险；此外先编成中间 MP3 再解回 PCM 拼接再二次编码 MP3 会带来不必要的音质损耗。
- **建议**：在 `SimpleLame.convert` 区分 `inChannel` 与 `outChannel`（LAME 支持将单声道左声道复制/混音为双声道或指定 `inNumChannels`），并在最终二次编码阶段统一输入 PCM 格式或直接基于统一后的 PCM 拼接，避免重复编解码。

---

### 四、代码质量 / 规范

#### 1. 吞掉异常的 `catch` 块较多且缺少错误回调通知 （中）
- **位置**：`app/src/main/java/com/robin/audiolame/AudioEncoder.kt:104, 116, 156, 167, 190, 217, 247, 265`
- **问题**：8 处 `catch (e: IOException / FileNotFoundException)` 全部仅调用 `e.printStackTrace()`，未向上层抛出也未在 `OnAudioEncoderListener` 中提供 `onError(Throwable)` 回调，异常发生后程序继续带着无效状态往下执行并触发后续崩溃。
- **建议**：为 `OnAudioEncoderListener` 增加 `onError(e: Exception)` 回调；一旦发生 IO 或编解码异常，立即记录日志、在 `finally` 释放资源并回调 `onError` 中止当前任务。

#### 2. 多线程共享状态与回调线程安全问题 （中）
- **位置**：`app/src/main/java/com/robin/audiolame/AudioEncoder.kt:16, 25-28, 90-92, 125-127, 194-201, 268-271, 331-338`
- **问题**：
  1）`encoderListener` 可从任意线程写入，在工作线程读取，且代码多处使用 `if (encoderListener != null) { encoderListener!!... }`，存在检查-使用竞态（TOCTOU）引发 `NPE` 的可能。
  2）`onDecoder` / `onEncoder` / `onOver` 均在 `HandlerThread("AudioEncoder")` 子线程中直接触发，调用方若不了解内部线程模型直接更新 UI 会崩溃。
  3）`AudioEncoder.kt` 全文件共有 15 处 `!!` 非空断言。
- **建议**：使用 `@Volatile` 修饰 `encoderListener` 并通过局部变量快照调用 `val listener = encoderListener ?: return`，彻底消除 `!!`；在文档或实现中明确回调线程（如通过主线程 `Handler(Looper.getMainLooper())` 派发）。

#### 3. 遗留死代码、冗余成员与缺失单元测试 （低）
- **位置**：
  - `app/src/main/java/com/robin/audiolame/MainActivity.kt:18-21`：保留了创建项目时的无用注释。
  - `app/src/main/java/com/robin/audiolame/AudioHolderBean.kt:5, 11`：`name` 与 `mp3` 字段在全仓中未被任何代码读写。
  - `app/src/main/java/com/robin/audiolame/AudioEncoder.kt:30`：`audioTrackIndex` 作为类字段仅在 `decoderPCM` 内使用，应降级为局部变量。
  - `app/src/main/cpp/native-lib.cpp:8-9`：`LOG_TAG "HMSDK"` 与 `LOGD` 宏定义未使用。
  - `app/src/test/java/com/robin/audiolame/ExampleUnitTest.kt`、`app/src/androidTest/java/com/robin/audiolame/ExampleInstrumentedTest.kt`：均为默认模板测试，无任何真实业务与 JNI 边界测试覆盖。
- **建议**：清理未使用的字段与模板注释，为 `format()` 参数匹配逻辑、空列表/非法时间区间防护补充单元测试，并补充真机/模拟器音频编解码集成测试。

---

## Top 必修清单

| 序 | 风险 | 文件:行 | 性质 |
|---|---|---|---|
| 1 | `CMakeLists.txt` 未编入 `lamemp3` 源码且与 `loadLibrary("native-lib")` 名称不匹配 | `app/src/main/cpp/CMakeLists.txt:17-27` / `SimpleLame.kt:17` | 编译/运行必崩 |
| 2 | `(holder.start * 1000 * 1000) as Long` 对 `Double` 使用 `as Long` 强转 | `app/src/main/java/com/robin/audiolame/AudioEncoder.kt:134-135` | 运行必崩 |
| 3 | JNI 缺少入参判空、`outChannel` 越界与 `fopen`/`lame_encode_*` 返回值校验 | `app/src/main/cpp/native-lib.cpp:16-65` | Native 崩溃/越界 |
| 4 | `MediaCodec` / `MediaExtractor` / `OutputStream` 异常路径未释放且 `!!` 空指针崩溃 | `app/src/main/java/com/robin/audiolame/AudioEncoder.kt:137-286` | 原生资源泄漏/崩溃 |
| 5 | 缺失存储权限且硬编码 `Environment.getExternalStorageDirectory()` + `/robin/` | `app/src/main/AndroidManifest.xml` / `AudioEncoder.kt:62-63, 75-76` | 分区存储失效 |
| 6 | 临时 PCM/MP3 从未删除且同毫秒文件名碰撞覆盖 | `app/src/main/java/com/robin/audiolame/AudioEncoder.kt:62-87, 97-128` | 磁盘泄漏/数据错误 |
| 7 | `seekTo` 误传 trackIndex、`ByteBuffer` 未按 `BufferInfo` 切片、EOS 重复送帧 | `app/src/main/java/com/robin/audiolame/AudioEncoder.kt:148, 177-186, 285-310` | 音频损坏/死循环 |
| 8 | 进度计算除零风险与空列表访问 | `app/src/main/java/com/robin/audiolame/AudioEncoder.kt:42, 195, 269, 332` | 运行崩溃 |

---

## 未覆盖 / 需进一步验证

1. **Gradle 编译与测试实跑未完成**：受当前沙箱环境对 `~/.gradle/wrapper/dists` 写锁限制，未能执行 `./gradlew :app:testDebugUnitTest` 及实际 NDK/CMake 编译验证（上述 CMake 与运行时问题均通过静态代码审阅确认）。
2. **第三方 `lamemp3` C 源码未逐行审计**：`app/src/main/cpp/lamemp3/` 为 LAME 3.99.5（`version.h` 标明为 `3.99 release 5`）上游 C 代码，包含大量高圈复杂度信号处理函数（如 `lame_init_params` 复杂度 119、`VBR_encode_frame` 复杂度 64），本次未对这 40 余个 C/H 文件做安全漏洞与内存越界逐行审计；此外 LAME 3.99.5 版本较老（2012 年），建议评估是否需要升级至 LAME 3.100。
3. **Android 真机编解码与跨架构 ABI 行为需实机验证**：不同厂商设备 `MediaCodec` 音频解码输出 PCM 的声道/采样率/字节序及 `lame_encode_buffer` 在 `arm64-v8a` / `armeabi-v7a` 下的表现需通过真机 Instrumented Test 验证。
