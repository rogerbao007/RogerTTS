<div align="center">

<img src="assets/readme/banner.webp" width="100%" alt="RogerTTS" />

<h1>RogerTTS</h1>

<p><strong>系统级文字转语音引擎 · 本地离线合成 · 不联网、不需要服务器</strong><br/>
Android 原生应用（Kotlin + Jetpack Compose）</p>

<p>由 <a href="https://github.com/rogerbao007">@rogerbao007</a> 与 AI 开发助手协作开发</p>

<p>
  <img alt="Android 12 及以上" src="https://img.shields.io/badge/Android-12%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" />
  <img alt="Kotlin + Compose" src="https://img.shields.io/badge/Kotlin-Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" />
  <img alt="GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-2E86DE?style=for-the-badge" />
  <img alt="Offline TTS" src="https://img.shields.io/badge/TTS-Offline-4CAF50?style=for-the-badge" />
</p>

<p><a href="#rogertts-优势">优势</a> · <a href="#特色">特色</a> · <a href="#界面">界面</a> · <a href="#怎么用">怎么用</a> · <a href="#开发与构建">开发</a> · <a href="#常见问题">常见问题</a></p>

<p><img src="assets/readme/hero-screens.webp" width="100%" alt="RogerTTS 实拍界面：主设置页、音色选择、朗读效果" /></p>

</div>

## RogerTTS 优势

RogerTTS 把开源的 ZONOS3-Mini 语音模型接成**安卓系统的文字转语音引擎**，相比其它朗读方案：

1. **系统级**——安装并在系统「文字转语音输出」里选成本应用之后，任意 App 点「朗读」都由它来发声；
2. **离线**——模型下载一次（约 1.1 GB）之后，合成全部在手机本地完成，不联网、不经过任何服务器；
3. **可调**——8 个内置音色、支持导入 / 导出音色包（zip），每个音色可以带参考音频代码、专属 CFG 与种子参数，语速、音调、句长、英文混读都能按需调；
4. **能用上 NPU**——高通的 Hexagon NPU 可以跑声码器，速度更快也更省电；芯片不支持或开启失败时自动退回 CPU。

## 特色

### 系统 TTS 引擎

- 实现 `TextToSpeechService`：`onGetVoices` 返回一个「跟随 App 默认」的 `NOT_SET` 音色 + 每个音色一个 `Voice`；
- 请求进来后清洗文本 → 按句长切段 → 逐段合成 → 16 位单声道 44.1 kHz PCM 流式回传；
- 语速 = 调用方 `speechRate` × 设置页语速，用 Sonic 做变速不变调；音调可单独调整；
- 停止请求立即取消；合成完 60 秒空闲自动释放模型内存；
- 支持系统自带的「检查语音数据」「示例文本」回调。

### 音色

- 内置 8 个音色：中文男声 2 个、中文女声 2 个、英文男声 2 个、英文女声 2 个；
- 音色包（zip，`rogertts/1` 格式）布局：
  ```
  pack.json                     音色清单（名字、语言、性别、描述，以及可选的 mode / cfgScale / seed）
  voices/<id>/voice.npy         192 维说话人声纹（必填，896 字节）
  voices/<id>/codes.npy         参考音频的 ZAC-1 代码（int32 [帧, 10]，可选）
  avatars/<id>.png              头像（可选）
  ```
  - 每个音色默认用声纹说话（`embedding` 模式）；`pack.json` 里把 `mode` 写成 `reference` 且带有
    `codes.npy` 时改用参考音频代码说话，和 ZONOS3 官方音色的做法一致；
  - `cfgScale`（默认 1 = 关闭）是该音色的说话人 CFG 强度：开启后模型额外跑一遍去掉说话人条件的
    对照分支，按 `uncond + scale × (cond − uncond)` 混合后再采样（更贴近音色，速度约减半，此时不启用 LACI 纠错）；
  - `seed`（默认 0）叠加到该音色的采样种子上，可用来换一种读法；
  - 导入时只收 `pack.json` 里列出的、带 `voice.npy` 的音色，其余文件跳过并报数；导出的包就是上面的布局；
- 支持搜索、试听、设为默认；多选 / 全选 / 批量删除（删除前有确认）；
- 想用自己的声音？用配套的小工具 [RogerPack](https://github.com/rogerbao007/RogerPack) 在手机上把一段参考音频做成音色包 zip，再在这里导入。

### 文本处理

- 中文里夹的英文单词用英文音色读（可关）；
- 去掉 emoji、去掉括号里的内容（如「（笑声）」），均可关；
- 句长限制：超过设定字数在句末与逗号处切段，越小开始说话越快；
- 随机种子开关：默认同一句话在同一个音色下每次读得一样，打开后每次随机。

### 后台朗读

- 唤醒锁：每次朗读期间自动持有并在结束后释放，可选「防止系统休眠」长期持有；
- 通知保活：可选以媒体播放类型前台服务运行并显示常驻通知，减少被系统杀掉的可能；
- 可选申请忽略电池优化。

### 调试

- 设置页「高级」：把本机信息、最近朗读记录、应用日志拼成一段文本，一键复制发给开发者；
- 「NPU 加速」页的「运行状态」卡片：NPU 程序代号、最近一次合成实际跑在 NPU 还是 CPU、CPU 步进与编解码耗时、内存占用、模型文件大小，以及像素块状的 NPU 利用率图（最近 24 秒）。

## 界面

- iOS 风格设置页：浅色 / 深色跟随系统（`IosTheme.kt` 的 systemBlue 令牌），分组卡片列表 + 发丝线分隔；
- 主设置页：系统语音设置入口、朗读模型、中文 / 英文默认音色、朗读效果、NPU 加速、后台运行、试听文本、音色包、朗读记录、高级、关于；
- 音色页：搜索、试听、多选删除；音色包页：导入 / 导出 `rogertts/1` 格式音色包；
- 朗读效果页：语速、音调、句长限制、英文用英文音色、随机变化、括号 / emoji 过滤、朗读后保持模型；
- NPU 页：开关、运行状态卡片、像素块状利用率图；高级页可把调试日志一键复制到剪贴板。

## 怎么用

1. 安装后打开 RogerTTS，点「朗读模型」下载模型（约 1.1 GB，三个下载源任选，会先测速）；
2. 在系统设置 → 辅助功能 / 文字转语音输出里，把首选引擎选为 **RogerTTS**；
3. 回到 RogerTTS 选默认音色、调语速音调；
4. 任意 App 点「朗读」即可；想看效果可点「试听」。

## 模型与数据从哪来

- **语音模型**：ZONOS3-Mini（两个 gguf 文件，约 1.1 GB），首次使用时从以下任一源下载并做 SHA-256 校验：
  魔搭社区、Hugging Face、hf-mirror 镜像；
- **合成**：模型跑在手机本地（ZONOS3-Mini 的 C++/ggml 运行时，经 JNI 调用），**不联网**；
- **NPU**：声码器可跑在高通 Hexagon NPU 上，构建不需要安装 SDK——所需头文件与接口随仓库提供（见下方 NPU 一节）。

> 模型文件本身不随仓库分发，应用内下载。

## 开发与构建

**前置**：Linux / macOS，JDK 21，Android SDK（`compileSdk 36.1`、`targetSdk 36`、`minSdk 31`）、
NDK `29.0.14206865`、CMake `4.1.2`，Rust `1.100.1`（`app/src/main/cpp/rust-toolchain.toml` 已固定，
rustup 会自动装上并补 `aarch64-linux-android` 目标）。

```bash
git clone --recurse-submodules <repo-url> RogerTTS
cd RogerTTS

# local.properties（不进 git）
cat > local.properties <<'EOF'
sdk.dir=/path/to/android-sdk
EOF

./gradlew :app:assembleDebug        # 产物：app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest    # 34 个 JVM 单元测试，不依赖设备
./gradlew :app:lintDebug
```

- **版本号**：`versionCode` 取 `git rev-list --count HEAD`，`versionName` 为 `1.2.0 (<commit>)`，
  设置页「关于」里能看到，不用手改版本号。
- **签名**：`local.properties` 或环境变量里给 `ROGERTTS_KEYSTORE`、`ROGERTTS_KEYSTORE_PASSWORD`、
  `ROGERTTS_KEY_ALIAS`、`ROGERTTS_KEY_PASSWORD` 就用这把钥匙签 debug 和 release；不给就用本机默认 debug 钥匙。
- **原生编译**：首次较慢（约 8–10 分钟，Rust 文本规范化库占大头）；只改 Kotlin 不会重编原生库。
- **内存**：宿主内存吃紧时用 `--no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1024m -Dkotlin.daemon.jvmargs=-Xmx1024m`，
  并先停掉其他占内存的进程；不要同时开两个 Gradle。

| 目录 / 文件 | 内容 |
|---|---|
| `app/src/main/java/app/rogertts/` | `RogerApp`（入口）、`MainActivity`（设置页宿主） |
| `…/speech/` | 合成引擎：`SpeechEngine`、`NativeTts`（JNI）、`SpeechText`（清洗与切句）、`TrimPolicy`、`Speed` |
| `…/voice/` | 音色与设置：`VoiceStore`、`VoicePack`、`Prefs`、`PreviewPlayer`、`Language`、`Voice` |
| `…/model/` | 模型下载：`ModelStore`（DownloadManager）、`ModelSource`（三个源与 SHA-256） |
| `…/device/` | 设备能力：`DeviceProfile`（CPU 特性与线程数）、`Npu`、`Diag`（调试报告） |
| `…/service/` | `ZonosTtsService`（`TextToSpeechService` 实现）、`CheckVoiceDataActivity`、`GetSampleTextActivity`、`TtsLog` |
| `…/ui/` | `SettingsScreen`、`SettingsViewModel`、`IosTheme`、`IosComponents` |
| `…/util/` | `Hash`、`Json`（音色包清单读写）、`SystemDownload`、`Failure`（错误码） |
| `app/src/main/java/sonic/` | 第三方变速变调库（Apache 2.0） |
| `app/src/main/cpp/` | 原生库 `librogertts_tts.so`：`tts_jni.cpp`、`CMakeLists.txt`、`patches/` |
| `app/src/main/jniLibs/arm64-v8a/` | 预编译 NPU 声码器程序 `libggml-htp-voice-v{73,75,79,81}.so` |
| `app/src/main/assets/voices/` | 内置音色声纹（`.npy`） |
| `app/src/test/` | JVM 单元测试 |
| `third_party/zonos3/` | ZONOS3-Mini 运行时子模块（含 `servers/ggml/ggml`、`third_party/zyphra-textnorm`） |
| `assets/readme/` | README 用的图片（banner 与实拍界面图） |

### NPU

声码器可以跑在高通 Hexagon NPU 上，NPU 支持总是编进 `librogertts_tts.so`，**构建不需要安装 Hexagon SDK**：

- 编译宿主侧只用到 SDK 头文件与生成好的接口，两者都在 `app/src/main/cpp/hexagon/`
  （`sdk/` 为 Hexagon SDK 6.4.0.2 头文件子集，`idl/` 为 `htp_iface.idl` 预生成的接口文件）；
- `app/src/main/jniLibs/arm64-v8a/` 里的预编译 DSP 程序 `libggml-htp-voice-v{73,75,79,81}.so`（已在仓库里）；
- 装了完整 SDK 时可在 `local.properties` 写 `HEXAGON_SDK_ROOT=/path/to/sdk` 换用 SDK 的头文件，不写也可以。

宿主机没有高通 NPU，NPU 只能在真机上看设置页「运行状态」卡片。

## 常见问题

**要花钱吗？**  
不用。应用免费、无广告、无内购。

**数据安全吗？**  
没有统计 / 崩溃 / 广告 SDK；设置只在本机；模型下载完成后合成全程离线，不向任何服务器发文本。

**为什么我的手机提示「不支持」？**  
引擎要求 CPU 支持 i8mm 与 dotprod（骁龙 8 系、天玑 9000 系及之后），更老的芯片不加载原生库，
避免直接崩溃。NPU 也只在有对应 DSP 程序的骁龙代际（73–81）上可用，其余自动用 CPU。

**为什么 NPU 开关打开了却显示跑在 CPU？**  
芯片没有对应程序、或 NPU 打开失败时会自动回退 CPU，设置页会如实显示「实际运行在」。

**为什么有的音色包导入后少了很多音色？**  
音色包只认 `rogertts/1` 格式（`pack.json` + `voices/<id>/voice.npy`）：清单里没有的文件、缺少 `voice.npy` 的条目都会跳过，导入结果会报数。旧的 MultiTTS 格式（`config.yaml`）不再支持导入，但旧版本装过的话会在首次启动时自动迁移成新布局。

**为什么开启 CFG 后合成变慢了？**  
CFG 要同时跑「带说话人条件」和「去掉说话人条件」两路，每帧多一遍主干计算，速度约减半；它只在音色包里该音色写了 `cfgScale ≠ 1` 时启用，默认关闭。

## 声明与许可

- **本仓以 [GPL-3.0](LICENSE) 发布**；分发修改版需同样以 GPL-3.0 开源。
- **第三方组件与音色来源**见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)：
  ZONOS3-Mini 模型与运行时（Zyphra，Apache 2.0）、ggml（MIT / Apache 2.0）、zyphra-textnorm（Apache 2.0）、
  Sonic（Bill Cox，Apache 2.0）、内置音色（CSEMOTIONS 与 ZONOS3-Mini 预设音色，Apache 2.0）。
- **签名**：仓库不含任何签名文件；debug 包使用 AGP 默认的用户调试签名，仅用于本机自测。
  对外分发请使用你自己的正式签名。
- 开发协作：**[@rogerbao007](https://github.com/rogerbao007) + AI 开发助手**。

<div align="center">
<br/>
<sub>RogerTTS — 朗读这件事，留在手机上。</sub>
</div>
