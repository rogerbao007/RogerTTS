# 第三方组件与许可

RogerTTS 本体以 GPL-3.0 发布（见 [LICENSE](LICENSE)）。下面这些随仓库或随安装包分发的组件各有其自己的许可。

## 音色（`app/src/main/assets/voices/*.npy`）

每个文件是一个 ZONOS3 说话人声纹：192 个 float32 数，不含音频。

- `zh_male_1`、`zh_male_2`、`zh_female_1`、`zh_female_2`：用 ZONOS3-Mini 的说话人编码器从
  CSEMOTIONS 数据集（https://huggingface.co/datasets/ATH-MaaS/CSEMOTIONS ，Apache License 2.0）
  里 male005、male004、female005、female004 的录音算出。
- `en_rupert`、`en_wyatt`、`en_imogen`、`en_savannah`：ZONOS3-Mini 自带预设音色
  Rupert_en-British_M_1、Wyatt_en-American_M_1、Imogen_en-British_F_1、Savannah_en-American_F_1
  （https://huggingface.co/Zyphra/ZONOS3-Mini ，revision 8843977b，Apache License 2.0）。

## 语音引擎

- **ZONOS3-Mini 模型权重**：Zyphra，Apache License 2.0（首次使用时由 App 下载，不进仓库）。
- **ZONOS3-Mini 运行时**（`third_party/zonos3`，https://github.com/Zyphra/ZONOS3-Mini ，commit 77a3baf）
  及其 `servers/ggml/ggml`（https://github.com/ggml-org/ggml ）：Zyphra 与 ggml 作者，
  Apache License 2.0 与 MIT License。含 LMDB（OpenLDAP Public License 2.8）。
- **zyphra-textnorm**（https://github.com/Zyphra/zyphra-textnorm ，commit bc3157c）：
  数字与符号的读法，Zyphra，Apache License 2.0。用到的 Rust crate：regex、regex-syntax、
  regex-automata、aho-corasick、memchr（MIT 或 Apache 2.0；memchr、aho-corasick 另有 Unlicense）、
  fancy-regex、bit-set、bit-vec（MIT 或 Apache 2.0）。
- **NPU 声码器程序**（`app/src/main/jniLibs/arm64-v8a/libggml-htp-voice-v{73,75,79,81}.so`）：
  由 ZONOS3-Mini 运行时的 ggml-hexagon 后端为 Hexagon NPU 预编译，许可同 ZONOS3-Mini 运行时。

## 变速不变调（`app/src/main/java/sonic/Sonic.java`）

Sonic 库：Copyright 2010, 2011 Bill Cox，Apache License 2.0（http://github.com/waywardgeek/sonic）。
