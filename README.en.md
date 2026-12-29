<div align="center">

# <img src="docs/remote-desktop.svg" alt="giantsRemote" width="100%" />

[简体中文](README.md) · **English**

**Take your desktop with you.**<br />Open each remote display in its own window, sync your clipboard, and transfer files.

[Quick start](#quick-start) · [Controls](#controls) · [FAQ](#faq) · [Developer docs](#developer-docs)

<table align="center">
<tr>
<td width="50%" align="center" valign="top">

[![Download the standalone Windows x64 EXE][windows-badge]][windows]

**Host or connect**<br />Standalone EXE

[EXE][windows] · [SHA-256][windows-sha]

</td>
<td width="50%" align="center" valign="top">

[![Download the unsigned IPA. Built-in sign-in requires iPadOS 17 or later][ipad-badge]][ipad]

**View or control**<br />Sign the IPA first

[IPA][ipad] · [SHA-256][ipad-sha]

</td>
</tr>
</table>

[Preview 5 notes][release] · [All releases][releases] · [Report an issue][issues]

</div>

## Quick start

Open giantsRemote on the computer you want to access. Two Windows PCs can control each other using the same EXE. You don’t need to install Java separately.

1. **Sign in on both devices.** Open giantsRemote, select **Sign in with Tailscale** (使用 Tailscale 登录) and use the same personal Tailscale account. You can skip the separate Tailscale installation. Built-in sign-in requires iPadOS 17 or later on iPad.
2. **Check access.** If your network requires approval, approve both new devices and check that they can reach each other. You may need to pair again after upgrading.
3. **Select the host.** Wait for **Ready for connections** (本机可被连接) in the Windows app. Select the computer on the other device and confirm the pairing. For manual setup, use the Tailscale IPv4 address shown in the host’s giantsRemote window.

Choose **View** (开始观看) to check progress without sending keyboard or mouse input. Choose **Control** (开始控制) to interact with the desktop.

> [!TIP]
> Closing the main window on Windows leaves giantsRemote running in the system tray. To stop accepting connections or install an update, right-click the tray icon and choose **Exit** (退出).

## Controls

| Action | Windows session window | iPad Control Center |
| --- | --- | --- |
| Switch modes | <kbd>F8</kbd> | Tap **View** or **Control** |
| Switch displays | Select a display tab | More → Switch display |
| Adjust bitrate | Control Center → Quality | Quality → Automatic bitrate |
| Request a privacy screen | <kbd>F7</kbd> to enable, <kbd>Shift</kbd> + <kbd>F7</kbd> to disable | Security → Host privacy screen |

**Use two displays.** On Windows, drag a display tab out of the session window. You can then put each display in full screen on a separate monitor. Close either window to bring the tabs back together.

**Type on iPad.** Tap the floating button to open Control Center. In Control mode, tap the screen with three fingers to show or hide the keyboard.

**Check the privacy screen.** Grant permission on the host first. After requesting a privacy screen, check Control Center to confirm that it’s active.

**Send files.** You can transfer entire folders between Windows PCs. Open **File transfer** (文件传输) in the main window or drag files onto the remote desktop in Control mode. You can pause and resume large transfers. [File transfer guide](integration/moonlight-workbench/FILE-TRANSFER.md)

## FAQ

<details>
<summary><strong>Why is a device online in Tailscale but missing from giantsRemote?</strong></summary>

Tailscale shows network connectivity. For the device to appear in giantsRemote, the app also needs to be running and signed in to the same account on both devices. Choose **Add device**, enter the other device’s Tailscale IPv4 address, and check its status in the main window.

</details>

<a name="built-in-sign-in"></a>

<details>
<summary><strong>How do I pair devices using “Sign in with Tailscale”?</strong></summary>

If both devices have built-in Tailscale support, sign in directly from giantsRemote. You can skip the separate Tailscale installation and system VPN setup. On iPad, this sign-in method requires iPadOS 17 or later.

1. Select **Sign in with Tailscale** (使用 Tailscale 登录) on both devices. In your browser, use the same personal Tailscale account to join the same network. Your old giantsRemote password won’t work here.
2. If your network requires device approval, approve both new devices and check that the access rules allow them to communicate. The list shows only your own devices and excludes shared and tagged devices.
3. Wait for the Windows app to show **Ready for connections** (本机可被连接). Select the computer on the other device and pair it. To add the host manually, use the Tailscale IPv4 address shown in **the host’s giantsRemote window**.

The app signs you back in while your authorization remains valid. To keep the host available after you sign in to Windows, enable **Start at Windows sign-in**.

</details>

<details>
<summary><strong>How can I get smoother video on an unstable connection?</strong></summary>

Open **Control Center → Quality** and enable **Automatic bitrate**. The app lowers the bitrate when the network is congested and gradually raises it as conditions improve. If video still stutters, try a lower resolution or frame rate. Hosts that support live changes apply them during the session.

</details>

<details>
<summary><strong>Why can I see the desktop but not type or paste?</strong></summary>

View mode disables keyboard and mouse input as well as clipboard sync. Switch to **Control** and check the clipboard settings under **Control Center → More**. On iPad, enable the option to automatically receive copied text. If both devices support it, you can also sync images and rich text.

</details>

<details>
<summary><strong>How do I retrieve a remote file or transfer files on iPad?</strong></summary>

- **Two-pane file transfer.** Choose the files in one pane and the destination folder in the other. Select **Send to remote** to upload from the local computer or **Retrieve locally** to copy files back.
- **iPad file inbox.** If the main window offers **Send file**, select one file at a time. Keep the app in the foreground during the transfer. To let a paired computer browse the inbox, share the inbox folder with that computer first.

See [two-way transfers on iPad](integration/moonlight-ipad/README.md#双向文件传输) and [choosing a download folder](integration/moonlight-workbench/FILE-TRANSFER.md#自定义接收目录).

</details>

<details>
<summary><strong>Can I see both displays on iPad or fit the desktop to my window?</strong></summary>

- If Control Center offers **Dual display overview** (双屏总览), select it to see both displays at once. They share one video stream and the same bitrate budget.
- If **Super Screen** (超级屏) is available, pair the devices and end the stream. Set the iPad orientation and window size, then choose **Super Screen → Match current window**. Approve the request on Windows and reconnect.

</details>

## Developer docs

The linked component guides are in Simplified Chinese.

| Area | Guides and source |
| --- | --- |
| Windows client | [Main window](integration/moonlight-workbench/README.md) · [Qt / QML interface](integration/moonlight-workbench/ui/) · [File transfers](integration/moonlight-workbench/FILE-TRANSFER.md) |
| iPad client | [User guide](integration/moonlight-ipad/README.md) · [Build an IPA](integration/moonlight-ipad/README.md#构建) · [Client integration](integration/moonlight-ipad/) |
| Host | [Sunshine integration](integration/sunshine-managed/README.md) · [Build environment](integration/sunshine-managed/build-env/README.md) · [Host interface](integration/sunshine-managed/docs/PROTOCOL.md) |
| Testing | [Test guide](TESTING.md) · [Two-computer transfer tests](integration/moonlight-workbench/FILE-TRANSFER.md#双机验收) |

<details>
<summary><strong>Build and test on Windows</strong></summary>

Install JDK 17, MSVC, and Qt. Prepare the project’s pinned Moonlight Qt source and dependencies, then follow the [host build instructions](integration/sunshine-managed/build-env/README.md) to prepare Sunshine. The tests also require Node.js and Python.

Run these commands in PowerShell from the repository root.

```powershell
.\build-release.ps1
.\test.ps1
python .\tests\http_smoke.py
```

The build produces `dist\giantsRemote-Windows-x64.exe`.

</details>

### Contributing

We’ve tested local loopback streaming and simulated network conditions. We still need feedback from extended sessions between two computers and tests on physical iPads.

- [Report an issue][issues] with the OS and app versions on both devices, steps to reproduce, and what you expected and observed. Hide account details and device addresses in screenshots.
- [Open a pull request][pulls] explaining the problem you solved and which devices you tested on. Examples and documentation improvements are welcome too.

## Credits and licenses

The streaming clients build on [Moonlight Qt](https://github.com/moonlight-stream/moonlight-qt), [Moonlight iOS](https://github.com/moonlight-stream/moonlight-ios), and [Moonlight Common C](https://github.com/moonlight-stream/moonlight-common-c). [Sunshine](https://github.com/SunshineStream/Sunshine) handles desktop capture and video encoding. [Tailscale](https://github.com/tailscale/tailscale) connects the devices, and [Lucide](https://github.com/lucide-icons/lucide) provides the interface icons.

<details>
<summary>Third-party licenses and copyright notices</summary>

- [Upstream versions and licenses](integration/upstream/upstream-lock.json)
- [Sunshine license](integration/sunshine-managed/docs/UPSTREAM-LICENSE) · [Copyright notice](integration/sunshine-managed/docs/UPSTREAM-NOTICE)
- [Network components](THIRD-PARTY-NOTICES.md) · [Native video components](NATIVE-VIDEO-NOTICES.md) · [Icon licenses](integration/moonlight-workbench/ui/icons/LICENSE)

</details>

[windows-badge]: https://img.shields.io/badge/Windows_x64-Download_EXE-0969da?style=for-the-badge&labelColor=102d5b
[ipad-badge]: https://img.shields.io/badge/iPadOS_17%2B-Download_IPA-008b87?style=for-the-badge&labelColor=103c4b

[releases]: https://github.com/EonLucian/giantsRemote/releases
[pulls]: https://github.com/EonLucian/giantsRemote/compare
[release]: https://github.com/EonLucian/giantsRemote/releases/tag/v0.2.0-preview.5
[windows]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.5/giantsRemote-Windows-x64.exe
[windows-sha]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.5/giantsRemote-Windows-x64.exe.sha256
[ipad]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.5/giantsRemote-iPad.ipa
[ipad-sha]: https://github.com/EonLucian/giantsRemote/releases/download/v0.2.0-preview.5/giantsRemote-iPad.ipa.sha256
[issues]: https://github.com/EonLucian/giantsRemote/issues
