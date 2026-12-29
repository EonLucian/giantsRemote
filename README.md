<div align="center">

<img src="packaging/assets/app-icon.png" width="84" height="84" alt="giantsRemote 应用图标" />

# giantsRemote

**换一块屏幕，接着用你的电脑。**<br />在 iPad 或另一台电脑上远程操作 Windows 桌面

[![预览版 4][release-badge]][release] [![下载 Windows x64 单文件 EXE][windows-badge]][windows] [![下载 iPadOS 15+ 未签名 IPA][ipad-badge]][ipad]

[快速开始](#快速开始) · [常用操作](#常用操作) · [文档与扩展](#文档与扩展) · [致谢与许可](#致谢与许可)

<img src="docs/remote-desktop.svg" alt="远程桌面示意图，Windows 电脑与 iPad 显示同一幅雪山湖景" width="100%" />

</div>

## 功能亮点

- **双屏独立显示**　把显示器标签拖出 Windows 远控窗口，两块远端屏幕就能各占一个窗口，分别移动或全屏。关掉任一窗口，标签会自动合并。
- **从观看切到控制**　用 iPad 查看电脑上的渲染进度。想改个参数时，轻点悬浮按钮，在控制中心切到「控制」即可。
- **跨设备传文件**　在 Windows 工作台选中整个文件夹发送，或把文件拖进远控画面。大文件支持暂停和断点续传。
- **自动调节码率**　网络拥塞时降低码率，网络恢复后逐步调高。也可以在「控制中心 → 画质」手动设置。

## 快速开始

### 下载 [预览版 4][release]

| 平台 | 下载与校验 | 安装 |
| --- | --- | --- |
| **Windows x64** | [单文件 EXE][windows] · [SHA-256][windows-sha] | 双击运行，无需安装 JDK。两台电脑用同一个 EXE。 |
| **iPadOS 15+** | [未签名 IPA][ipad] · [SHA-256][ipad-sha] | 自行签名后安装，用于控制或观看 Windows 电脑。 |

### 第一次连接

1. **准备主机**　在两台设备上登录 [Tailscale](https://tailscale.com/download)，确认能互相访问。在被控的 Windows 电脑上打开 giantsRemote，首次使用时设置账号和密码。
2. **找到电脑**　在另一台设备上登录同一个 giantsRemote 账号。Windows 会自动同步设备。iPad 首次使用时点「添加设备」，输入电脑的 Tailscale IPv4 地址。
3. **连接桌面**　选中在线电脑，核对设备并完成配对。点「开始控制」操作电脑，或点「开始观看」只看画面。

> [!TIP]
> 关闭 Windows 工作台后，giantsRemote 会留在系统托盘，仍可接受连接。升级前请右键单击托盘图标，选择「退出」。

<details>
<summary>工作台显示「使用 Tailscale 登录」时，如何连接？</summary>

两端都使用内置网络版时，直接在应用内登录，无需另装 Tailscale 或配置系统 VPN。iPad 需要 iPadOS 17 或更高版本。

1. 两端都点「使用 Tailscale 登录」，在浏览器中用同一个 Tailscale 个人账号授权并加入同一网络。此入口不接受原有的 giantsRemote 账号密码。
2. 如果网络要求审批，请批准两端新注册的设备，并确认访问规则允许互访。列表只显示自己的设备，其他用户的设备、共享设备和带标签的设备会被过滤。
3. 确认 Windows 工作台显示「本机可被连接」，再从另一端选择电脑并配对。手动添加时，填写对方 **giantsRemote 工作台** 显示的 Tailscale IPv4。

授权有效期间，重新打开应用会自动恢复登录。需要常驻时，可开启「登录 Windows 后启动」。

</details>

## 常用操作

| 想做什么 | Windows 远控窗口 | iPad 控制中心 |
| --- | --- | --- |
| 切换操作模式 | 按 <kbd>F8</kbd> | 点「控制」或「观看」 |
| 查看另一块屏幕 | 点显示器标签，或拖出标签单独显示 | 「更多 → 切换显示器」 |
| 使用隐私屏 | <kbd>F7</kbd> 请求开启，<kbd>Shift</kbd> + <kbd>F7</kbd> 关闭 | 「安全 → 被控端隐私屏」 |

隐私屏需要被控电脑授权。iPad 在控制模式下支持三指轻点画面，显示或收起键盘。

<details>
<summary>如何在两端复制内容、收发文件？</summary>

- **剪贴板**　在控制模式下同步文本。两端支持图片和富文本时，也可以直接复制粘贴。iPad 需在「控制中心 → 更多」开启自动同步，切回观看模式后停止同步。
- **Windows**　打开「文件传输」，在左侧「本机」和右侧「远端」分别选好文件与目标目录，再点「发送到远端」或「取回到本机」。
- **iPad**　在工作台点「发送文件」，收到的文件可在「文件收件箱」查看。传输期间请保持应用在前台。若要在电脑上浏览收件目录，可将该目录共享给已配对的电脑。

详见[文件传输与跨设备复制](integration/moonlight-workbench/FILE-TRANSFER.md)。

</details>

<details>
<summary>如何调整清晰度，让桌面适配 iPad 窗口？</summary>

- **画质**　在「控制中心 → 画质」选择分辨率和帧率。支持实时切换的 Windows 主机会在串流中应用设置。
- **双屏总览**　若控制中心提供此选项，可同时查看主机的两块独立屏幕。两屏共用一路视频和码率。
- **超级屏**　若工作台提供此选项，完成配对后先结束串流，将 iPad 调到目标方向和窗口大小，再点「超级屏 · 匹配当前窗口」。在 Windows 上确认后重新连接。

</details>

## 文档与扩展

| 方向 | 从这里开始 |
| --- | --- |
| 桌面客户端 | [Windows 工作台](integration/moonlight-workbench/README.md) · [Qt / QML 界面](integration/moonlight-workbench/ui/) |
| 平板客户端 | [iPad 使用与构建](integration/moonlight-ipad/README.md) · [iPad 客户端集成](integration/moonlight-ipad/) |
| Windows 主机 | [Sunshine 集成](integration/sunshine-managed/README.md) · [主机构建](integration/sunshine-managed/build-env/README.md) · [主机接口](integration/sunshine-managed/docs/PROTOCOL.md) |
| 测试与验收 | [测试说明](TESTING.md) · [文件传输双机验收](integration/moonlight-workbench/FILE-TRANSFER.md#双机验收) |

<details>
<summary>从源码构建 Windows 应用并运行测试</summary>

准备 JDK 17、MSVC、Qt、项目指定的 Moonlight Qt 源码及依赖，并按[主机构建说明](integration/sunshine-managed/build-env/README.md)准备 Sunshine。测试还需要 Node.js 和 Python。在仓库根目录运行以下命令。

```powershell
.\build-release.ps1
.\test.ps1
python .\tests\http_smoke.py
```

构建产物为 `dist\giantsRemote-Windows-x64.exe`。iPad 构建请参阅 [macOS 与 Xcode 环境要求](integration/moonlight-ipad/README.md#构建)。

</details>

项目已完成本机回环串流与模拟网络测试，双机长时间运行和 iPad 真机体验仍待验证。欢迎[提交反馈][issues]，请附上两端的系统版本、应用版本和复现步骤。

## 致谢与许可

感谢以下开源项目及其贡献者。

- **串流客户端**　Windows 和 iPad 客户端分别基于 [Moonlight Qt](https://github.com/moonlight-stream/moonlight-qt) 和 [Moonlight iOS](https://github.com/moonlight-stream/moonlight-ios)，共用 [Moonlight Common C](https://github.com/moonlight-stream/moonlight-common-c) 串流库。详见[上游版本与许可记录](integration/upstream/upstream-lock.json)。
- **桌面采集与编码**　Windows 主机集成了 [Sunshine](https://github.com/SunshineStream/Sunshine)，保留其[许可](integration/sunshine-managed/docs/UPSTREAM-LICENSE)和[版权声明](integration/sunshine-managed/docs/UPSTREAM-NOTICE)。
- **设备互联**　[Tailscale](https://github.com/tailscale/tailscale) 让不同网络中的设备互相访问。详见[网络组件声明](THIRD-PARTY-NOTICES.md)。
- **界面图标**　Windows 工作台使用 [Lucide](https://github.com/lucide-icons/lucide) 图标，详见[图标许可](integration/moonlight-workbench/ui/icons/LICENSE)。

第三方组件各自遵循其许可。原生视频测试所用的依赖另列于[原生视频组件声明](NATIVE-VIDEO-NOTICES.md)。

[release-badge]: https://img.shields.io/badge/Preview-4-6554c0?style=flat-square
[windows-badge]: https://img.shields.io/badge/Windows_x64-EXE-0969da?style=flat-square
[ipad-badge]: https://img.shields.io/badge/iPadOS_15%2B-IPA-00897b?style=flat-square

[release]: https://github.com/EonLucian/giantsRemote/releases/tag/v0.2.0-preview.4
[windows]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.4/giantsRemote-Windows-x64.exe
[windows-sha]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.4/giantsRemote-Windows-x64.exe.sha256
[ipad]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.4/giantsRemote-iPad.ipa
[ipad-sha]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.4/giantsRemote-iPad.ipa.sha256
[issues]: https://github.com/EonLucian/giantsRemote/issues
