# 预览版 5 的画面切换与弱网验证

2026-12-29，在 Windows x64 上使用 HEVC、NVENC 和只读回环会话测试。与[第一、二阶段](RESPONSIVE-STREAM.md)的版本相比，本版增加了编码器预热、同分辨率帧率切换和低带宽下的限幅探测。

## 带宽或到帧速度骤降

| 模拟输入 | 第一次降低目标 | 首次降至 2.4 Mbps | 限速期间后续探测峰值 | 解除限速后恢复到 60 Mbps |
| --- | --- | --- | --- | --- |
| 60 → 3 Mbps，往返延迟保持 40 毫秒 | 300 毫秒 | 300 毫秒 | 3.18 Mbps | 14.8 秒 |
| 60 → 3 Mbps，超出容量时往返延迟升到 140 毫秒 | 100 毫秒 | 600 毫秒 | 3.18 Mbps | 15.1 秒 |

直接运行生产控制器，每 100 毫秒反馈一次。先按 60 Mbps 提交 3 秒的样本，再把可交付视频量限制到 3 Mbps，保持 15 秒后解除限制。表内数值是控制器输出，未计入音频、纠错、协议开销和实际编码执行时间。没有把整台电脑的网卡限速。探测时仍可能短暂超过 3 Mbps，两个样例均在约 500 毫秒后退回 2.7 Mbps。

在 Windows 接收计时测试中，按 60 → 3 → 60 FPS 提交帧，3 FPS 保持 5 秒。长间隔后的新帧立即交付，没有额外排队或重播。实际只有 3 FPS 时，两帧仍相隔约 333 毫秒。控制模式下，画面停顿约 90 毫秒后可临时显示本机光标，连续收到三帧后隐藏。光标位置不代表远端已执行输入。

持续拥塞时，主机可按单个会话限制送入编码器的帧数。以 60 FPS 为例，分级降为 45 和 30 FPS，恢复时逐级回升。关键帧和必要的恢复帧优先通过。该策略不保证最低接收帧率。

## 切换时的画面间隔

在同一连接内依次切换六次。从发出每条切换指令开始，统计之后 1.5 秒内相邻新视频帧在 Qt 窗口提交时的最大间隔。相同帧的界面重绘不计入。此指标描述可见停顿，切换指令完成时间、屏幕实际扫描时间和键鼠到显示的延迟均未测量。

| 切换 | 优化前，毫秒 | 预览版 5，毫秒 |
| --- | ---: | ---: |
| 1440p60 → 720p30 | 169.3 | 146.7 |
| 720p30 → 1080p30 | 195.8 | 56.2 |
| 1080p30 → 1080p60 | 195.2 | 35.1 |
| 1080p60 → 720p90 | 216.0 | 70.2 |
| 720p90 → 720p144 | 209.0 | 18.6 |
| 720p144 → 1440p60 | 163.6 | 105.0 |

每列取一次完整测试，硬件和并发负载会影响结果。切换测试同时走旧版合成丢包反馈路径。新反馈路径另用只读回环和视频丢包测试覆盖。未测真实地铁网络、非 NVENC 主机、iPad 真机或文字清晰度评分。

## 复测

从仓库根目录运行，输出目录为 `build`。前两项使用支持 C11 和 C++20 的编译器，第三项需要已经应用补丁的 Sunshine 源码。

```powershell
New-Item -ItemType Directory -Force -Path build | Out-Null
python -B integration/sunshine-managed/verification/test_responsive.py
g++ -std=c++20 -O2 integration/moonlight-workbench/verification/FrameTimingRegression.cpp -o build/timing-test.exe
& ./build/timing-test.exe
g++ -std=c++20 -O2 -iquote tools/sunshine-build-src/src integration/sunshine-managed/verification/live_format_test.cpp -o build/live-format-test.exe
& ./build/live-format-test.exe
```

主机暂存目录为 `tools/sunshine-jrc-stage-smooth`，生成清单使用 `06-manifest.py --smooth`。按项目的构建流程核对主机清单指纹，编译 Java 和 `LocalStreamFixture`，使用 `build-client.ps1 -Verification` 生成独立验证客户端。以下命令会短暂显示测试色块。将第一行替换为实际路径。仅在支持 NVENC 的机器上使用 `--require-nvenc`。

```powershell
$client = 'build/verification/giantsRemoteClient.exe'
$fixture = 'integration/moonlight-workbench/verification/loopback_media.py'
python -B $fixture $client --ms 45000 --live-format
python -B $fixture $client --ms 90000 --packet-loss --responsive --require-nvenc
python -B $fixture $client --ms 45000 --clean --responsive
```

验证日志中 `Loopback longest new-frame gap` 之后依次给出观察窗口、目标高度、目标帧率和微秒数。负值表示没有采集到有效间隔。发布客户端不含测量和丢包注入逻辑。
