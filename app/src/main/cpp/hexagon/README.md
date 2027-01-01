# Hexagon 构建所需的头文件与接口

声码器（ZAC codec）可以跑在高通 Hexagon NPU 上。编译宿主侧（`librogertts_tts.so` 里的
`ggml-hexagon` 后端）只需要两样东西，都放在这里，所以构建 NPU 版不需要安装 x86 的 Hexagon SDK：

- `sdk/`：Hexagon SDK 6.4.0.2 的头文件子集——`incs/`（`HAP_*.h`、`dspqueue.h`、`remote.h` 等）
  和 `ipc/fastrpc/rpcmem/inc/rpcmem.h`。版权归 Qualcomm，仅用于编译；装了完整 SDK 时可用
  `HEXAGON_SDK_ROOT` 指向 SDK 代替这里。
- `idl/`：`htp_iface.h` 与 `htp_iface_stub.c`，由 SDK 的 `qaic`（x86_64）从
  `third_party/zonos3/servers/ggml/ggml/src/ggml-hexagon/htp/htp_iface.idl` 生成后拷入。
  这样 arm64 宿主机和 GitHub 的 x86 runner 都不需要跑 qaic。

`third_party/zonos3` 子模块更新、`htp_iface.idl` 有变化时，用 SDK 的 qaic 重新生成
（`qaic -mdll -o <out> -I<sdk>/incs -I<sdk>/incs/stddef -I.../ggml-hexagon/htp <idl>`），
把新的 `htp_iface.h`、`htp_iface_stub.c` 拷回 `idl/`。
