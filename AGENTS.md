# RogerTTS

把 ZONOS3-Mini 本地语音模型接成安卓系统的文字转语音引擎（`TextToSpeechService`）：
任何应用点“朗读”，系统都会交给本应用在手机上离线合成语音，不联网、不需要服务器。
设置页里管：模型下载、默认音色、语速音调、NPU 开关、音色包导入导出、后台朗读、调试日志。

## 规矩

- 只做 TTS 引擎这一件事。书库、阅读器、翻译都已经删掉，不要再加回来。
- 用户不看代码，只在手机上验收：交付用中文说明点哪里、看到什么。
- 注释用英文写“为什么”；给人看的字都在 `res/values/strings.xml` 与 `res/values-en/strings.xml`。
- 提交信息用中文 conventional 风格（`feat(tts): …`、`fix(tts): …`）。只在用户要求时 push。
- 不提交 `local.properties`、keystore、模型文件。

## 架构

- `service/ZonosTtsService.kt`：`TextToSpeechService` 实现。`onGetVoices` 返回 NOT_SET（跟随 App 默认）
  加每个音色一个 Voice；`onSynthesizeText` 清洗文本 → 按分句切段 → 逐段 `SpeechEngine.synthesize` →
  16 位单声道 44.1 kHz PCM 经 `SynthesisCallback` 流式回传；语速 = 调用方 speechRate × 设置页语速，
  用 Sonic（`sonic/Sonic.java`）做变速不变调。请求停止用 `onStop` → `engine.cancel()`。
  合成完 60 秒空闲释放模型内存。
- `voice/VoiceStore.kt`：音色都在 `filesDir/voice/`，`rogertts/1` 音色包布局——
  `pack.json`（音色清单：name/locale/gender/desc，可选 mode/cfgScale/seed）、
  `voices/<id>/voice.npy`（896 字节声纹）、`voices/<id>/codes.npy`（参考音频 ZAC-1 代码，int32 [帧,10]，可选）、
  `avatars/<id>.png`（可选）。内置 8 个音色来自 `assets/voices/<id>.npy`。
  旧版 MultiTTS 布局（`config.yaml` + `zonos3/<code>/voice.npy`）在首次启动时由
  `VoicePack.migrateLegacy` 迁移一次，之后不再支持导入；导入 zip 只收带 `voice.npy` 的音色，其余跳过并报数。
  每个音色可选：`mode=reference` 用 codes 说话（否则用声纹）、`cfgScale` 说话人 CFG 强度（≠1 时
  JNI 开第二路无条件对照分支，LACI 关闭）、`seed` 采样种子偏移。
- `voice/Prefs.kt`：默认音色、语速百分比、句长、音调、随机种子、英文混读、括号/emoji 过滤、
  保持模型、后台朗读、调试日志、NPU 偏好。
- `model/ModelStore.kt`：用系统 DownloadManager 下 ZONOS3-Mini 模型（两个 gguf，约 1.1 GB），
  三个源（魔搭 / Hugging Face / hf-mirror）实测速度后由用户选，SHA-256 校验。
- `speech/`：`NativeTts`（JNI）、`SpeechEngine`（模型打开/合成/释放）、`SpeechText`（清洗/切段/种子）、
  `TrimPolicy`、`Speed`。
- 原生库 `app/src/main/cpp`（子模块 `third_party/zonos3`）：只编 `librogertts_tts.so`。
- `ui/SettingsScreen.kt` + `SettingsViewModel.kt`：唯一的界面，系统 TTS 设置里的齿轮也打开它。
- `AndroidManifest.xml`：服务带 `TTS_SERVICE` + `category.DEFAULT`（缺了系统发现不了）+ `xml/tts_engine.xml`。

## 命令（Linux arm64 宿主机）

```bash
source /vol1/1000/AI/tts-env/env.sh
./gradlew --no-daemon :app:assembleDebug      # APK → app/build/outputs/apk/debug/app-debug.apk
./gradlew --no-daemon :app:testDebugUnitTest
./gradlew --no-daemon :app:lintDebug
```

- 环境在 `/vol1/1000/AI/tts-env/`：JDK 21、arm64 Android SDK（platform 36、build-tools 36.1.0、
  cmake 4.1.2 aarch64、ndk 29.0.14206865 arm64 重打包）、Gradle 缓存、Rust 1.100.1 + aarch64 目标。
- 本机是 arm64：Google 的 aapt2 / cmake / NDK 都是 x86_64，arm64 aapt2 通过用户级
  `$GRADLE_USER_HOME/gradle.properties` 的 `android.aapt2FromMavenOverride` 指定；NDK 用社区 arm64 版（r29）。
- 原生编译慢（首次约 10 分钟，Rust 文本规范化库占大头）；改了 Kotlin 不影响 native 缓存。
- 没网/慢网时加 `--offline`。
- NPU（声码器跑 Hexagon NPU）总是编进 `librogertts_tts.so`，不需要装 Hexagon SDK：宿主侧只用到
  SDK 头文件和生成好的接口，都在 `app/src/main/cpp/hexagon/`（`sdk/` 是 SDK 6.4.0.2 头文件子集，
  `idl/htp_iface.h`、`idl/htp_iface_stub.c` 由 qaic 从 `htp_iface.idl` 生成，见该目录 README.md）。
  CMake 用 `GGML_HEXAGON_PREBUILT_SKELS=ON` + `GGML_HEXAGON_PREGENERATED_IDL=ON` 跳过 Hexagon
  编译器和 qaic，只编宿主侧；`local.properties` 可选写 `HEXAGON_SDK_ROOT` 指到完整 SDK
  （本机 `/vol1/1000/AI/tts-env/htp/sdk`）换用它的头文件。
  DSP 程序 `libggml-htp-voice-v{73,75,79,81}.so` 直接放在 `app/src/main/jniLibs/arm64-v8a/`
  （从原版 baybook release APK 抽出，同 zonos3 77a3baf）。
  `packaging.jniLibs.useLegacyPackaging = true` 让 .so 压缩打包、安装时解压成文件（NPU 加载器要文件，
  Android 的 strip 也不认识 NPU 格式，`keepDebugSymbols` 保留 `libggml-htp-*.so`）。
  宿主机没有高通 NPU，NPU 只能用真机验：设置页 NPU 卡片「实际运行在：NPU/CPU」+ 高级页调试信息。

## 已知边界

- 引擎要求 CPU 有 i8mm + dotprod（`DeviceProfile.supportsLocalModels`），没有就报“不支持”。
- 模拟器 / 非骁龙 8 系新芯片没有 NPU 程序时自动用 CPU。
