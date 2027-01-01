# RogerTTS

把 ZONOS3-Mini 本地语音模型接成安卓系统的文字转语音（TTS）引擎：任何应用点“朗读”，系统都会交给本应用在手机上离线合成语音，不联网、不需要服务器。

- 系统 TTS 引擎（`TextToSpeechService`），在系统设置 → 文字转语音输出里选为本应用即可
- 8 个内置音色（中文 4、英文 4），支持导入 MultiTTS 格式的音色包（zip）
- 语速、音调、句长限制、随机种子、英文混读、过滤括号内容 / emoji
- NPU 加速（高通 Hexagon，可选；芯片不支持或开启失败时自动用 CPU）
- 后台朗读（唤醒锁、常驻通知）
- 设置页与「高级」页：模型下载（三个源实测速度）、NPU 状态、朗读记录、调试日志导出

## 目录结构

```
app/src/main/
  java/app/rogertts/
    RogerApp.kt          应用入口（Hilt、内存回收回调）
    MainActivity.kt      设置页宿主
    speech/              合成引擎：SpeechEngine、NativeTts（JNI）、SpeechText（清洗与切句）、
                         TrimPolicy（内存回收策略）、Speed（Sonic 变速变调）
    voice/               音色与设置：VoiceStore、VoicePack（导入导出 zip）、Prefs、PreviewPlayer、
                         Language、Voice
    model/               模型下载：ModelStore（DownloadManager）、ModelSource（三个下载源与 SHA-256）
    device/              设备能力：DeviceProfile（CPU 特性与线程数）、Npu、Diag（调试报告）
    service/             ZonosTtsService（TextToSpeechService 实现）、CheckVoiceDataActivity、
                         GetSampleTextActivity、TtsLog（朗读记录）
    ui/                  SettingsScreen / SettingsViewModel / IosTheme / IosComponents
    util/                Hash、SystemDownload、Failure（错误码）
  java/sonic/Sonic.java  第三方变速变调库（Apache 2.0）
  cpp/                   原生库 librogertts_tts.so：tts_jni.cpp（JNI）、CMakeLists.txt、patches/
  jniLibs/arm64-v8a/     NPU 声码器程序 libggml-htp-voice-v{73,75,79,81}.so（预编译，可删则退回纯 CPU）
  assets/voices/         内置音色声纹（.npy）
  res/                   字符串（中文 / 英文）与资源
app/src/test/            单元测试（JVM，不依赖设备）
third_party/zonos3/      ZONOS3-Mini 运行时子模块（含 servers/ggml/ggml、third_party/zyphra-textnorm）
```

## 构建

环境：Linux / macOS，JDK 21，Android SDK（platform 36、build-tools 36.1.0）、
NDK 29.0.14206865、CMake 4.1.2，Rust 1.100.1（`app/src/main/cpp/rust-toolchain.toml` 已固定，
rustup 会自动装上并补 `aarch64-linux-android` 目标）。

```bash
git clone --recurse-submodules <repo-url> RogerTTS
cd RogerTTS

# local.properties（不进 git）
cat > local.properties <<'EOF'
sdk.dir=/path/to/android-sdk
EOF

./gradlew :app:assembleDebug      # APK → app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
```

首次编译原生库较慢（Rust 文本规范化库占大头）；只改 Kotlin 不会重编原生库。

`app/build.gradle.kts` 用 `git rev-list --count HEAD` 当 versionCode、`git rev-parse --short=7 HEAD`
进 versionName（设置页「关于」里能看到），所以每次提交后重新构建就是新版本，不用手改版本号。

签名：`local.properties` 或环境变量里给 `ROGERTTS_KEYSTORE`、`ROGERTTS_KEYSTORE_PASSWORD`、
`ROGERTTS_KEY_ALIAS`、`ROGERTTS_KEY_PASSWORD` 就用这把钥匙签 debug 和 release；
不给就用本机默认 debug 钥匙。

### NPU（可选）

声码器可以跑在高通 Hexagon NPU 上，需要：
1. [Hexagon SDK 6.4.0.2](https://developer.qualcomm.com/software/hexagon-dsp-sdk/tools)
   解压后在 `local.properties` 里写 `HEXAGON_SDK_ROOT=/path/to/sdk`；
2. `app/src/main/jniLibs/arm64-v8a/` 里的预编译 DSP 程序（已在仓库里）。

没有 SDK 时 CMake 自动跳过 NPU 部分，App 只用 CPU，其余功能不受影响。
宿主机没有高通 NPU，NPU 只能在真机上看设置页「运行状态」卡片。

## 音色包格式

与 MultiTTS 音色包一致，zip 根目录下：

```
config.yaml           引擎 → 发音人列表
engines.yaml          引擎信息
<engine>/<code>/voice.npy    声纹（896 字节）
<engine>/avatar/<code>.png   头像（可选）
```

只导入 `zonos3` 引擎下带 `voice.npy` 的发音人，其余跳过并在结果里报数。

## 许可

GPL-3.0，见 [LICENSE](LICENSE)。第三方组件与音色来源见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
