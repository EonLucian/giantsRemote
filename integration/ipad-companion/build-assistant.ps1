[CmdletBinding()]
param([string]$Python)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot\..\..").Path
if (!$Python) { $Python = Join-Path $root 'build\ipad-link-tools\Scripts\python.exe' }
$env:PYTHONDONTWRITEBYTECODE='1'
Push-Location -LiteralPath $root
try {
    $icon = (Resolve-Path 'packaging/assets/JavaRemote.ico').Path
    & $Python -B "$PSScriptRoot\test_companion.py"
    if ($LASTEXITCODE) {throw 'Companion QA failed'}
    $params = @('--noconfirm','--log-level','WARN','--onefile','--windowed','--disable-windowed-traceback',
        '--icon',$icon,'--name','giantsRemote-iPad-Assistant','--distpath','build/ipad-helper-bin',
        '--workpath','build/ipad-helper-obj','--specpath','build/ipad-helper-spec',
        '--collect-submodules','pmd_pytcp','--collect-binaries','pytun_pmd3','--collect-data','pytun_pmd3',
        '--collect-data','pymobiledevice3','--recursive-copy-metadata','pymobiledevice3',
        '--copy-metadata','pyimg4')
    foreach($omit in @('IPython','pytest','av','matplotlib','PySide6','numpy','scipy','notebook','tkinter.test')) {
        $params += @('--exclude-module',$omit)
    }
    & $Python -B -m PyInstaller @params "$PSScriptRoot\assistant_app.py"
    if ($LASTEXITCODE) {throw 'Companion build failed'}
    $exe = (Resolve-Path 'build/ipad-helper-bin/giantsRemote-iPad-Assistant.exe').Path
    $test = Start-Process -FilePath $exe -ArgumentList '--self-test' -WindowStyle Hidden -PassThru
    if (-not $test.WaitForExit(90000) -or $test.ExitCode -ne 0) {throw 'Packaged helper failed its startup check'}
    $target=Join-Path $root 'dist'
    New-Item -ItemType Directory -Path $target -Force | Out-Null
    $dest=Join-Path $target 'giantsRemote-iPad-Assistant.exe'
    Copy-Item -LiteralPath $exe -Destination $dest -Force
    $hash=(Get-FileHash -LiteralPath $dest).Hash.ToLowerInvariant()
    Set-Content -LiteralPath "$dest.sha256" -Value "$hash  giantsRemote-iPad-Assistant.exe" -Encoding ascii
    Write-Host "PASS packaged helper and embedded USB dependencies. $dest"
} finally { Pop-Location }
