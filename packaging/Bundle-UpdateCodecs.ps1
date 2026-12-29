# Optional, identical compression runtime on the builder and on Windows x64 clients.
# Never download or load a replacement codec from an update source.
param([Parameter(Mandatory)][string]$Application)
$ErrorActionPreference = 'Stop'
$zstd = $env:JRC_ZSTD_ROOT
if (!$zstd -and $env:JRC_TOOLS_DIR) { $zstd = Join-Path $env:JRC_TOOLS_DIR 'msys64/ucrt64' }
$dotnet = if ($env:JRC_DOTNET_CODECS) { $env:JRC_DOTNET_CODECS } else { $PSHOME }
$files = @(
    @("$zstd/bin/libzstd.dll", 'app/update-codecs/libzstd.dll', 'c9385b280b42360556b7f343be97615f02ab247a13131fbc5010940da1ed5f42'),
    @("$zstd/share/licenses/zstd/LICENSE", 'licenses/zstd-LICENSE.txt', '7055266497633c9025b777c78eb7235af13922117480ed5c674677adc381c9d8'),
    @("$dotnet/System.IO.Compression.Native.dll", 'app/update-codecs/System.IO.Compression.Native.dll', 'ffab5a7f154aba8a57fcc477a645f9a65f010cf305403bacdbbaa31c8665093b'),
    @("$dotnet/LICENSE.txt", 'licenses/PowerShell-LICENSE.txt', '296604f12546653ed97726dc5fc2f3945d4cca1f07abd2589f531647177b06fc'),
    @("$dotnet/ThirdPartyNotices.txt", 'licenses/PowerShell-ThirdPartyNotices.txt', '75e87b225c91d26c0ccb141c7895d9191cd5e8c376be3629b237d1b375372453')
)
foreach ($entry in $files) {
    if (!$zstd -or !(Test-Path -LiteralPath $entry[0] -PathType Leaf) -or
            (Get-FileHash -LiteralPath $entry[0] -Algorithm SHA256).Hash -ne $entry[2]) {
        Write-Warning 'Pinned update codecs or licenses unavailable. Using resumable block updates only.'
        return
    }
}
New-Item -ItemType Directory -Path (Join-Path $Application 'app/update-codecs') | Out-Null
foreach ($entry in $files) {
    $dest = Join-Path $Application $entry[1]
    Copy-Item -LiteralPath $entry[0] -Destination $dest
    if ((Get-FileHash -LiteralPath $dest -Algorithm SHA256).Hash -ne $entry[2]) { throw 'Codec staging mismatch.' }
}
Write-Host 'PASS bundled exact update codecs and notices'
