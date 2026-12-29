# Sign files in a new, private staging directory after package-app has reviewed the EXE.
# No credentials, network access, GitHub publication or device staging are needed here.
function New-WebReleaseAssets($Signer, [string]$Version, [string]$Package, [string]$Application,
                             [string]$ReleaseTag, [string]$PreviousPackage, [string]$Stage) {
    $ErrorActionPreference = 'Stop'
    $work = (New-Item -ItemType Directory -Path (Join-Path $Stage 'update-assets')).FullName
    $assets = Split-Path -Parent $Package
    $jar = Join-Path $Application 'app/java-remote-desktop.jar'
    $javac = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/javac.exe' } else { 'javac.exe' }
    $java = Join-Path $Application 'runtime/bin/java.exe'
    & $javac --release 17 -encoding UTF-8 -cp $jar -d $work (Join-Path $PSScriptRoot 'UpdateAssets.java')
    if ($LASTEXITCODE) { throw 'Failed to compile release indexing tool.' }
    function Invoke-UpdateTool {
        & $java -cp "$jar;$work" localremote.UpdateAssets @args
        if ($LASTEXITCODE) { throw "Update tool failed: $($args[0])" }
    }
    function Get-UpdateIndex([string]$File, [string]$Name) {
        $index = Join-Path $work $Name
        Invoke-UpdateTool index $File $index
        return [IO.File]::ReadAllText($index)
    }
    $entry = New-DeviceReleaseRecord $Signer $Version $Package
    $entry.tag = $ReleaseTag
    $entry.blocks = Get-UpdateIndex $Package 'full.index'
    if ($PreviousPackage) {
        $zstdRoot = $env:JRC_ZSTD_ROOT
        if (!$zstdRoot -and $env:JRC_TOOLS_DIR) { $zstdRoot = Join-Path $env:JRC_TOOLS_DIR 'msys64/ucrt64' }
        if (!$zstdRoot -or !(Test-Path -LiteralPath "$zstdRoot/bin/zstd.exe" -PathType Leaf)) {
            throw 'Set JRC_ZSTD_ROOT to build a delta, or omit -PreviousPackage for block updates.'
        }
        $previousHash = (Get-FileHash -LiteralPath $PreviousPackage -Algorithm SHA256).Hash.ToLowerInvariant()
        Invoke-UpdateTool expand $PreviousPackage "$work/base"
        Invoke-UpdateTool expand $Package "$work/next"
        $patch = Join-Path $work 'giantsRemote-Windows-x64.zst'
        & "$zstdRoot/bin/zstd.exe" -q -10 -T2 "--patch-from=$work/base" "$work/next" -o $patch
        if ($LASTEXITCODE) { throw 'Delta creation failed.' }
        $size = (Get-Item -LiteralPath $patch).Length
        if ($size -lt $entry.length -and $size -le 64MB) {
            Invoke-UpdateTool restore $PreviousPackage "$work/restored.exe" $patch $Package
            if ((Get-FileHash -LiteralPath $PreviousPackage -Algorithm SHA256).Hash -ne $previousHash) {
                throw 'Previous release changed during build.'
            }
            $entry.patch = @{
                from=$previousHash; length=$size
                digest=(Get-FileHash -LiteralPath $patch -Algorithm SHA256).Hash.ToLowerInvariant()
                blocks=Get-UpdateIndex $patch 'patch.index'
            }
            Copy-Item -LiteralPath $patch -Destination $assets
            Write-Host "PASS exact patch $size bytes for $($entry.length) byte EXE"
        } else { Write-Warning 'Delta too large. Publishing signed block index only.' }
    }
    $utf8 = [Text.UTF8Encoding]::new($false)
    $body = $utf8.GetBytes(($entry | ConvertTo-Json -Depth 4 -Compress))
    $prefix = $utf8.GetBytes("giantsRemote-web-v1" + [char]10)
    $sig = $Signer.SignData([byte[]]($prefix + $body),
        [Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
    $envelope = @{data=[Convert]::ToBase64String($body); signature=[Convert]::ToBase64String($sig)}
    $file = Join-Path $assets 'giantsRemote-update.json'
    [IO.File]::WriteAllText($file,($envelope | ConvertTo-Json -Compress),$utf8)
    [IO.File]::WriteAllBytes("$work/public.der",$Signer.ExportSubjectPublicKeyInfo())
    Invoke-UpdateTool verify $file "$work/public.der"
    [IO.File]::WriteAllText("$Package.sha256",($entry.digest + '  giantsRemote-Windows-x64.exe' + [char]10),[Text.Encoding]::ASCII)
    Write-Host "PASS signed catalogue and block hashes for $ReleaseTag"
}
