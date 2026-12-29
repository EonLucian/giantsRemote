#Requires -Version 5.1
<#
.SYNOPSIS
    Exercise real desktop media over two disposable tsnet nodes on this PC.
.DESCRIPTION
    Run test.ps1 and build-client.ps1 -Verification first. The test uses
    a watch-only loopback connection and a small temporary animated marker
    on the primary display. It does not store frames or change the system VPN.
#>
[CmdletBinding()]
param([Parameter(Mandatory)][string]$ClientDirectory)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../../..')).ProviderPath
$dir = (Resolve-Path -LiteralPath $ClientDirectory).ProviderPath
$client = Join-Path $dir 'giantsRemoteClient.exe'
$metadata = Get-Content -LiteralPath (Join-Path $dir 'jrc-client-build.json') -Raw | ConvertFrom-Json
if ($metadata.verification -ne $true -or (Get-FileHash -LiteralPath $client -Algorithm SHA256).Hash -ine $metadata.clientSha256) {
    throw 'Expected a verified, local -Verification build.'
}
$oldMedia = $env:GR_PRIVATE_MEDIA
$oldClient = $env:GR_PRIVATE_MEDIA_CLIENT
Push-Location -LiteralPath $repo
try {
    if (!(Test-Path -LiteralPath 'build/classes/localremote/SunshineManagedProfile.class')) {
        throw 'Run test.ps1 first.'
    }
    & javac -encoding UTF-8 --release 17 -cp build/classes -d build/test-classes (Join-Path $PSScriptRoot LocalStreamFixture.java)
    if ($LASTEXITCODE) { throw 'Cannot build the local fixture.' }
    $env:GR_PRIVATE_MEDIA = '1'
    $env:GR_PRIVATE_MEDIA_CLIENT = $client
    Set-Location -LiteralPath 'integration/moonlight-ipad/tailnet'
    & go test -trimpath '-modfile=../verification/transport.mod' '-mod=readonly' -tags gr_integration '-count=1' '-timeout=245s' '-run=^TestPrivateTransport$' -v .
    if ($LASTEXITCODE) { throw 'Encrypted media test failed.' }
}
finally {
    $env:GR_PRIVATE_MEDIA = $oldMedia
    $env:GR_PRIVATE_MEDIA_CLIENT = $oldClient
    Pop-Location
}
