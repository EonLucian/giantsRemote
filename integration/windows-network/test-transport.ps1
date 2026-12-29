[CmdletBinding()]
param([string]$VerificationClient)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$source=Join-Path $root 'integration/moonlight-ipad'
$stage=Join-Path $root ('build/test-net-'+[guid]::NewGuid().ToString('N'))
$null=[IO.Directory]::CreateDirectory($stage)
Copy-Item -LiteralPath "$source/tailnet/owner.go" -Destination $stage
Copy-Item -LiteralPath "$source/verification/transport.mod" -Destination "$stage/go.mod"
Copy-Item -LiteralPath "$source/verification/transport.sum" -Destination "$stage/go.sum"
Copy-Item -Path (Join-Path $PSScriptRoot '*.go') -Destination $stage
if($VerificationClient){$VerificationClient=(Resolve-Path -LiteralPath $VerificationClient).Path}
$previous=$env:GR_BRIDGE_CLASSES
$oldMedia=$env:GR_WINDOWS_MEDIA
$oldClient=$env:GR_WINDOWS_MEDIA_CLIENT
Push-Location $stage
try {
    $classes=Join-Path $root 'build/classes'
    $tests=Join-Path $root 'build/test-classes'
    $env:GR_BRIDGE_CLASSES=$null
    if ((Test-Path "$classes/localremote/TailIdentity.class") -and (Test-Path "$tests/localremote/SunshineTestFixture.class")) {
        & javac -encoding UTF-8 --release 17 -cp "$classes;$tests" -d $stage (Join-Path $PSScriptRoot 'AccountBridgeFixture.java')
        if($LASTEXITCODE){throw 'Java fixture build failed.'}
        $env:GR_BRIDGE_CLASSES="$stage;$classes;$tests"
    } else {Write-Warning 'Run test.ps1 first to include Java pairing checks.'}
    $env:GR_WINDOWS_MEDIA=$null
    $env:GR_WINDOWS_MEDIA_CLIENT=$null
    $timeout='70s'
    if($VerificationClient) {
        if(!$env:GR_BRIDGE_CLASSES){throw 'Run test.ps1 before the media check.'}
        $dir=$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($VerificationClient)
        $client=Join-Path $dir 'giantsRemoteClient.exe'
        $metadata=Get-Content -LiteralPath (Join-Path $dir 'jrc-client-build.json') -Raw | ConvertFrom-Json
        if($metadata.verification -ne $true -or (Get-FileHash -LiteralPath $client).Hash -ine $metadata.clientSha256) {
            throw 'Expected a local -Verification player.'
        }
        $sourceFile=Join-Path $root 'integration/moonlight-workbench/verification/LocalStreamFixture.java'
        & javac -encoding UTF-8 --release 17 -cp $classes -d $tests $sourceFile
        if($LASTEXITCODE){throw 'Watch-only fixture compilation failed.'}
        $env:GR_WINDOWS_MEDIA='1'
        $env:GR_WINDOWS_MEDIA_CLIENT=$client
        $timeout='255s'
    }
    go test -trimpath -count=1 -tags gr_integration -timeout $timeout -v .
    if ($LASTEXITCODE -ne 0){throw 'App-scoped network integration failed.'}
} finally {
    Pop-Location
    $env:GR_BRIDGE_CLASSES=$previous
    $env:GR_WINDOWS_MEDIA=$oldMedia
    $env:GR_WINDOWS_MEDIA_CLIENT=$oldClient
}
