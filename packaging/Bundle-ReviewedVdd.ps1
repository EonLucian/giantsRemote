[CmdletBinding()]
param([Parameter(Mandatory)][string]$Application,[string]$Archive,[switch]$CheckOnly)
$ErrorActionPreference = 'Stop'
$leaf = 'VirtualDisplayDriver-x64.Driver.Only.zip'
$sha = '9238068c6288e05445381e7bfb111d71e1a554d44f5f9293d5156d181c83c066'
$sourceNotice = Join-Path $PSScriptRoot 'MttVDD-LICENSE.txt'
$target = Join-Path $Application ("drivers\"+$leaf)
$notice = Join-Path $Application 'drivers\MttVDD-LICENSE.txt'
function Assert-ReviewedArchive([string]$path) {
    $f = Get-Item -LiteralPath $path
    if ($f.PSIsContainer -or ($f.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
        $f.Length -ne 189381 -or (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -ine $sha) {
        throw 'MttVDD archive is not the exact reviewed driver-only release.'
    }
}
if ($CheckOnly) {
    Assert-ReviewedArchive $target
    if ((Get-FileHash -LiteralPath $notice).Hash -ne (Get-FileHash -LiteralPath $sourceNotice).Hash) {
        throw 'MttVDD license is absent or changed.'
    }
    return
}
if (-not (Test-Path -LiteralPath $Application -PathType Container)) { throw 'Missing app image.' }
$folder = Join-Path $Application 'drivers'
if (Test-Path -LiteralPath $folder) { throw 'Refusing to overwrite an existing driver folder.' }
# The portable app is offline at runtime. CI may supply an offline build input.
$tmp = $null
try {
    if (-not $Archive) {
        $tmp = [IO.Path]::GetTempFileName()
        Invoke-WebRequest -UseBasicParsing -TimeoutSec 60 -Uri ('https://github.com/VirtualDrivers/Virtual-Display-Driver/releases/download/26.12.3/'+$leaf) -OutFile $tmp
        $Archive = $tmp
    }
    Assert-ReviewedArchive $Archive
    New-Item -ItemType Directory -Path $folder | Out-Null
    Copy-Item -LiteralPath $Archive -Destination $target -ErrorAction Stop
    Assert-ReviewedArchive $target
    Copy-Item -LiteralPath $sourceNotice -Destination $notice
} finally {
    if ($tmp) { Remove-Item -LiteralPath $tmp -ErrorAction SilentlyContinue }
}
