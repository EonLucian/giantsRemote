<div align="center">

# <img src="docs/remote-desktop.svg" alt="giantsRemote" width="100%" />

**简体中文** · [English](README.en.md)

**换一块屏幕，接着用你的电脑。**<br />giantsRemote 是一款支持双屏分窗、剪贴板同步和文件传输的远程桌面工具。

[首次连接](#首次连接) · [操作速查](#操作速查) · [常见问题](#常见问题) · [文档与扩展](#文档与扩展)

<table align="center">
<tr>
<td width="50%" align="center" valign="top">

[![下载 Windows x64 单文件 EXE][windows-badge]][windows]

**可控制，也可被控**<br />单文件，双击运行

[EXE][windows] · [SHA-256][windows-sha]

</td>
<td width="50%" align="center" valign="top">

[![下载未签名 IPA，应用内登录需要 iPadOS 17 或以上版本][ipad-badge]][ipad]

**远程观看与控制**<br />安装前需自行签名

[IPA][ipad] · [SHA-256][ipad-sha]

</td>
</tr>
</table>

[预览版 7 发布说明][release] · [全部版本][releases] · [反馈问题][issues]

</div>

## 首次连接

先在要远程访问的电脑上打开 giantsRemote。两台 Windows 电脑之间可以互相控制，使用同一个 EXE 即可，无需另装 JDK。

1. **登录同一个网络**　两端打开 giantsRemote，选择「使用 Tailscale 登录」，在浏览器中登录同一个 Tailscale 个人账号。无需另装 Tailscale。iPad 应用内登录需要 iPadOS 17 或以上版本。
2. **核对访问权限**　若网络需要审批，请批准两台新设备，确认它们可以互访。升级旧版后可能需要重新配对。
3. **选中电脑**　等 Windows 工作台显示「本机可被连接」，再从另一端选择电脑并完成配对。手动添加时填写对方工作台显示的 Tailscale IPv4 地址。

选「**开始观看**」就能查看进度，不会把键鼠操作发给远端。需要操作电脑时，选「**开始控制**」。

> [!TIP]
> 离开电脑前，可以关闭工作台窗口，让 giantsRemote 留在系统托盘。要停止接受连接或升级应用，请右键点击托盘图标，选择「退出」。

## 操作速查

| 想做什么 | Windows 远控窗口 | iPad 控制中心 |
| --- | --- | --- |
| 切换观看和控制 | <kbd>F8</kbd> | 点「观看」或「控制」 |
| 切换显示器 | 点窗口顶部的显示器标签 | 更多 → 切换显示器 |
| 调整码率 | 控制中心 → 画质 | 画质 → 自动调整码率 |
| 请求隐私屏 | <kbd>F7</kbd> 开启，<kbd>Shift</kbd> + <kbd>F7</kbd> 关闭 | 安全 → 被控端隐私屏 |

**双屏分窗**　在 Windows 上把显示器标签拖出窗口，两块屏幕就能分别全屏。关闭任一窗口，标签会自动合并。

**触控输入**　在 iPad 上轻点悬浮按钮打开控制中心。控制模式下，三指轻点画面即可显示或收起键盘。

**隐私屏**　请先在被控电脑上授权。发出请求后，在控制中心确认隐私屏已开启。

**传送文件**　两台 Windows 电脑之间可以互发整个文件夹。打开工作台的「文件传输」，或把文件拖到控制模式下的远程桌面。大文件支持暂停和断点续传。[查看操作说明](integration/moonlight-workbench/FILE-TRANSFER.md)

## 常见问题

<details>
<summary><strong>设备在线，为什么工作台里找不到它？</strong></summary>

确认双方都已在 giantsRemote 内登录同一 Tailscale 个人账号。Tailscale 显示在线只表示设备已接入网络。打开「添加设备」，填写对方的 Tailscale IPv4 地址，再查看工作台的连接状态。

</details>

<details>
<summary><strong>看到「使用 Tailscale 登录」按钮时，怎么配对？</strong></summary>

两端都使用内置网络版时，无需另装 Tailscale 或配置系统 VPN。iPad 需要 iPadOS 17 或更高版本。

1. 在两端点「使用 Tailscale 登录」，通过浏览器用同一个 Tailscale 个人账号加入同一网络。此入口不接受原有的 giantsRemote 账号密码。
2. 如果网络要求审批，请批准新注册的两台设备，并确认访问规则允许互访。列表只显示自己的设备，不包括共享设备和带标签的设备。
3. 等 Windows 工作台显示「本机可被连接」，再从另一端选择电脑并配对。手动添加时，请填写对方 **giantsRemote 工作台** 显示的 Tailscale IPv4 地址。

授权有效期间，重新打开应用会自动恢复登录。需要常驻时，可开启「登录 Windows 后启动」。

</details>

<details>
<summary><strong>网络不稳定，怎么让画面更流畅？</strong></summary>

打开「控制中心 → 画质」，开启「自动调整码率」。网络拥塞时应用会降低码率，恢复后再逐步调高。如果画面仍然卡顿，可以尝试降低分辨率或帧率。支持实时切换的主机会在当前连接中应用设置。

</details>

<details>
<summary><strong>为什么可以看画面，却不能打字或粘贴？</strong></summary>

观看模式会停用键鼠输入和剪贴板同步。先切到「控制」，再打开「控制中心 → 更多」检查剪贴板设置。iPad 需要手动开启自动接收。两端都支持时，还可同步图片和富文本。

</details>

<details>
<summary><strong>怎样取回远端文件，或者在 iPad 上收发文件？</strong></summary>

- **双栏文件传输**　在「本机」和「远端」两栏选好文件和目标目录，点「发送到远端」或「取回到本机」。
- **iPad 文件收件箱**　工作台提供「发送文件」时，可选择单个文件发送。接收期间请保持应用在前台。若要从电脑浏览收件目录，先将目录共享给已配对的电脑。

查看[双向文件传输](integration/moonlight-ipad/README.md#双向文件传输)与[自定义接收目录](integration/moonlight-workbench/FILE-TRANSFER.md#自定义接收目录)。

</details>

<details>
<summary><strong>如何在 iPad 上同时查看双屏或匹配窗口大小？</strong></summary>

- 若控制中心提供「双屏总览」，可以同时查看两块独立屏幕。两屏共用一路视频和码率。
- 若工作台提供「超级屏」，请在配对后结束串流，调好 iPad 方向和窗口大小，点「超级屏 · 匹配当前窗口」。在 Windows 上确认后重新连接。

</details>

## 文档与扩展

| 想了解的部分 | 使用说明与源码 |
| --- | --- |
| Windows 客户端 | [工作台](integration/moonlight-workbench/README.md) · [Qt / QML 界面](integration/moonlight-workbench/ui/) · [文件传输](integration/moonlight-workbench/FILE-TRANSFER.md) |
| Windows 便携版更新 | [GitHub 下载、同账号设备共享、断点续传及可选镜像](docs/windows-updates.md) |
| iPad 客户端 | [使用说明](integration/moonlight-ipad/README.md) · [构建 IPA](integration/moonlight-ipad/README.md#构建) · [客户端集成](integration/moonlight-ipad/) |
| 主机端 | [Sunshine 集成](integration/sunshine-managed/README.md) · [构建环境](integration/sunshine-managed/build-env/README.md) · [主机接口](integration/sunshine-managed/docs/PROTOCOL.md) |
| 测试 | [测试说明](TESTING.md) · [双机验收](integration/moonlight-workbench/FILE-TRANSFER.md#双机验收) |

<details>
<summary><strong>在 Windows 上构建并测试</strong></summary>

准备 JDK 17、MSVC、Qt、项目指定的 Moonlight Qt 源码及依赖，并按[主机构建说明](integration/sunshine-managed/build-env/README.md)准备 Sunshine。测试还需要 Node.js 和 Python。在仓库根目录运行以下命令。

```powershell
.\build-release.ps1
.\test.ps1
python .\tests\http_smoke.py
```

构建产物为 `dist\giantsRemote-Windows-x64.exe`。

</details>

### 参与贡献

项目已完成本机回环串流和模拟网络测试，仍需验证双机长时间运行和 iPad 真机体验。

- [反馈问题][issues]时，请附上两端的系统和应用版本、复现步骤、预期结果与实际表现。截图请遮住账号和设备地址。
- [提交 Pull Request][pulls] 时，请说明改动解决了什么问题，以及在哪些设备上做过验证。也欢迎补充使用示例和文档。

## 致谢与许可

感谢 [Moonlight Qt](https://github.com/moonlight-stream/moonlight-qt)、[Moonlight iOS](https://github.com/moonlight-stream/moonlight-ios) 和 [Moonlight Common C](https://github.com/moonlight-stream/moonlight-common-c) 提供串流客户端基础，感谢 [Sunshine](https://github.com/SunshineStream/Sunshine) 提供桌面采集与编码能力。设备通过 [Tailscale](https://github.com/tailscale/tailscale) 互联，工作台使用 [Lucide](https://github.com/lucide-icons/lucide) 图标。

<details>
<summary>查看第三方许可与版权声明</summary>

- [上游版本与许可记录](integration/upstream/upstream-lock.json)
- [Sunshine 许可](integration/sunshine-managed/docs/UPSTREAM-LICENSE) · [版权声明](integration/sunshine-managed/docs/UPSTREAM-NOTICE)
- [网络组件声明](THIRD-PARTY-NOTICES.md) · [原生视频组件声明](NATIVE-VIDEO-NOTICES.md) · [图标许可](integration/moonlight-workbench/ui/icons/LICENSE)

</details>

[windows-badge]: https://img.shields.io/badge/Windows_x64-%E4%B8%8B%E8%BD%BD_EXE-0969da?style=for-the-badge&labelColor=102d5b
[ipad-badge]: https://img.shields.io/badge/iPadOS_17%2B-%E4%B8%8B%E8%BD%BD_IPA-008b87?style=for-the-badge&labelColor=103c4b

[releases]: https://github.com/EonLucian/giantsRemote/releases
[pulls]: https://github.com/EonLucian/giantsRemote/compare
[release]: https://github.com/EonLucian/giantsRemote/releases/tag/v0.2.0-preview.7
[windows]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.7/giantsRemote-Windows-x64.exe
[windows-sha]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.7/giantsRemote-Windows-x64.exe.sha256
[ipad]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.7/giantsRemote-iPad.ipa
[ipad-sha]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.7/giantsRemote-iPad.ipa.sha256
[issues]: https://github.com/EonLucian/giantsRemote/issues
