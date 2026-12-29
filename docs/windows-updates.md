# Windows 便携版更新

只用 GitHub Releases 就能发布和安装更新。现有同账号电脑也可以提供已验证的安装包。镜像可留空，使用这些路径无需购买对象存储或新增公网服务器。

## 使用更新功能

在带更新公钥的新版 Windows 便携客户端中打开「更新」。应用检查本机、同账号发布设备和 GitHub 最近 5 个 Release（含预览版）。确认目标版本后才下载。更新完成后可稍后重启。更新只替换原来的便携 EXE，不会自动更新 iPad。

- 首次使用这个功能需要先安装一次支持它的客户端。旧客户端仍可用原有的同账号发布通道，或手动下载完整 EXE。公开版本要包含签名清单才能被新通道发现。
- 旧 EXE 的 SHA-256 和差分基准完全一致时，优先获取对应的 `.zst`。没有匹配的差分包、无法使用还原组件、服务器缺少差分文件或还原不一致时，使用完整包的分块索引，尽量复用本机已有的内容。差分大小随每次构建变化。
- 多个来源提供同一份数据时，客户端并行请求首个缺失块，以最先通过校验的响应选源。试取的胜出块直接保留，其他节点可能各多传一块。差分文件来自 GitHub 或镜像，同账号设备提供 EXE 分块。
- 断线后会自动重试并切换可用节点。仍失败时，恢复网络后再点「更新」，即使已重启也能复用校验通过的块。缓存位于 `%LOCALAPPDATA%\JavaRemote\updates\downloads`，按目标文件摘要隔离。成功替换后清理相应缓存。若站点忽略 Range，可能需要从头接收部分内容。
- 安装前验证发布签名、完整长度和 SHA-256，检查原 EXE 未改变，再在同目录原子替换。重启前再次校验。安装目录需要有写权限和足够的临时空间。

## 让同账号电脑提供更新

在愿意提供更新的电脑上，以 UTF-8 保存 `%LOCALAPPDATA%\JavaRemote\updates\mirrors.json`，重新启动应用。以下配置保持公网下载源只有 GitHub。

```json
{"mirrors": [], "shareInstalled": true}
```

共享默认关闭。开启后，只有经应用内更新并且有有效签名安装记录的当前 EXE 才能转供。提供方需要保持应用在线，双方必须是已认证、可互访的同账号设备。无需向其他电脑分发私钥。把 `shareInstalled` 改回 `false` 并重启可关闭转供。发布电脑已有的显式发布记录 `windows.json` 优先，仍由发布者单独管理。

## 可选的 HTTPS 镜像

有现成的静态站点或下载服务器时，可在同一个配置文件中填写最多 3 个匿名只读 HTTPS 根地址，或构建时通过 `-UpdateMirrors` 指定默认值。本机 `mirrors` 数组覆盖构建默认值，空数组关闭额外镜像，始终保留 GitHub。地址不含用户名、密码、查询参数或令牌。以下域名仅为示例。

```json
{"mirrors": ["https://downloads.example.org/giantsRemote/"], "shareInstalled": false}
```

站点需原样提供文件，建议启用 HTTP Range 并正确返回 206 和 Content-Range，关闭动态压缩。先把版本目录传完，再用同一份签名清单更新根目录的指针，根目录清单适合短时缓存。镜像清单和 GitHub 清单都要通过内置发布公钥校验。镜像不能借清单添加下载站点。

```text
giantsRemote/
  giantsRemote-update.json
  v1.2.0/
    giantsRemote-update.json
    giantsRemote-Windows-x64.exe
    giantsRemote-Windows-x64.exe.sha256
    giantsRemote-Windows-x64.zst
```

## 生成发布文件

在原发布机上使用现有 Windows CNG 发布密钥。更换密钥会使老客户端无法验证新签名。按项目常规方式准备构建环境，另用 `JRC_ZSTD_ROOT` 指向含 `bin/zstd.exe`、`bin/libzstd.dll` 和许可证的 MSYS2 UCRT64 根目录（默认从 `JRC_TOOLS_DIR` 推导）。`JRC_DOTNET_CODECS` 默认使用当前 PowerShell 安装目录。精确差分用到的原生组件及声明由 `packaging/Bundle-UpdateCodecs.ps1` 固定文件摘要，已验证的环境为 Windows x64 PowerShell 7.7.1 和 .NET 11.0.1。

```powershell
.\build-release.ps1 -ReleaseTag v1.2.0 -PreviousPackage .\dist\v1.1.0\giantsRemote-Windows-x64.exe
```

1. 示例标签需要替换为实际新版本，旧 EXE 必须是此前真实发布的原文件。没有旧包或缺少指定压缩组件时，去掉 `-PreviousPackage` 即可只发布可续传的分块更新。
2. 脚本生成 `dist\v1.2.0\`，验证差分能逐字节还原，校验清单签名和分块。若差分超过 64 MiB 或不比完整包小，将省略差分。指定差分但无法生成或精确还原时，构建会报错。
3. 将该目录中的全部文件上传到同标签的 GitHub Release。脚本只生成本地文件。需要同时让发布机通过原有同账号通道分发，可显式增加 `-PublishToDevices`。
4. 运行 `.\test.ps1` 可在本机测试快慢节点、损坏内容、掉线续传、共享和校验，无需外网或对象存储。构建好的应用 JAR 可通过 `-ApplicationJar` 指定。
