# Windows 内置网络

工作台通过两条匿名管道启动随包提供的 `giantsRemoteNetwork.exe`。这是应用管理的 tsnet 子进程。首次登录前不启动，托盘常驻时保留，退出工作台进程后随管道关闭。该组件不安装系统服务、虚拟网卡或路由，不调用独立 Tailscale 的 CLI。Windows 子进程按目标地址选择已有网络路由。

## 登录与设备

- 第一次点击登录会向 Tailscale 请求设备授权。仅允许打开受信任的 HTTPS 登录地址。工作台不接收授权链接或 Tailscale 密码。
- 身份保存在当前用户受限的应用网络目录。用户选择退出登录时，应用停止转发并尝试注销该设备。离线时可在 Tailscale 管理台核对授权。关掉窗口只会收进托盘。
- 从 tsnet 的网络状态查询设备。只允许同一网络内属于本人、在线、未过期、未设置标签且没有被共享的对端。初次发现后仍需完成应用协议认证和串流配对。网络访问规则依然有效。
- 账号服务使用应用节点内的 TCP 17881。转发到本机时验证每次启动产生的凭证，由接收端确认源地址。远端只能访问固定的应用接口。媒体端口只转发受管主机的 TCP 和 UDP 端口，不转发管理接口。本机播放器通过每个目标各自的回环地址接入。远端显示和手动添加仍使用应用节点的地址。

## Windows 应用内更新

在仓库根目录运行 `.\build-release.ps1 -EnableDeviceUpdates`，生成内含版本号和更新验签公钥的单文件版。未含公钥的旧版需要手动更换一次。这个命令不会向其他设备发布更新。

以后在同一台发布电脑上使用原 Windows 用户和原签名密钥，运行 `.\build-release.ps1 -PublishToDevices`。构建通过后，脚本将签名清单和安装包保存在本机。发布电脑需运行启用更新的工作台并保持在线。同账号、已通过应用认证的 Windows 设备可以在「更新」中检查新版。提交代码到 GitHub 不会触发设备更新。

- 点击「下载更新」后，双方都支持增量传输时，工作台会复用本地 EXE 中内容相同的块，最多并行下载四块。旧协议仍支持完整传输。更新耗时取决于改动大小、带宽、延迟和磁盘速度。
- 工作台校验签名、文件长度和完整文件的 SHA-256 后再替换原 EXE。选择「稍后重启」可继续当前会话，下次打开时使用新版。只有点击「立即重启应用」才会主动重启，远控或文件传输期间需先结束会话。
- 两端可运行不同构建号。较早的账号密码版需先升级到使用 Tailscale 登录的版本。iPad 的签名和安装流程独立于 Windows 更新。

## 构建和检查

使用 Go 1.27.4 和 Python。从仓库根目录运行以下命令。

```powershell
.\test.ps1
.\integration\windows-network\build.ps1 -OutputDirectory build\network-local
.\integration\windows-network\test-transport.ps1
```

构建复用 iPad 工程锁定的 tsnet 依赖、设备归属判断及许可证清单。常规 Windows 构建已包含此步骤。集成测试在本机使用临时的协调服务和两个独立节点，验证同用户登录、拒绝错误凭证，以及带源地址校验的 TCP 和 UDP 往返。不会使用真实账号。

若要验证真实的 Windows 媒体路径，请在已解锁的测试桌面上使用启用了 -Verification 的工作台构建。以下检查会在主显示器短暂显示动态标记。测试播放器只读，使用临时桌面，不保存桌面帧，不采集系统声音。测试账号和主机使用独立的本机端口，测试结束后关闭。

```powershell
.\integration\moonlight-workbench\build-client.ps1 -Verification -OutputDirectory build\net-qa
.\integration\windows-network\test-transport.ps1 -VerificationClient build\net-qa
```
