<#
.SYNOPSIS
    Build and verify the Windows app, then publish dist\giantsRemote-Windows-x64.exe.
.EXAMPLE
    .\build-release.ps1
.EXAMPLE
    .\build-release.ps1 -WorkbenchDirectory .\build\client -SunshineDirectory .\build\sunshine
.EXAMPLE
    .\build-release.ps1 -EnableDeviceUpdates
    Embed only the update verification key and version. No offer is published.
.EXAMPLE
    .\build-release.ps1 -PublishToDevices
    Sign and stage this build as an update on this PC for authorized devices.
.EXAMPLE
    .\build-release.ps1 -ReleaseTag v1.2.0 -PreviousPackage .\dist\v1.1.0\giantsRemote-Windows-x64.exe
    Create verified files in dist\v1.2.0 for manual upload. No network publication.
#>
[CmdletBinding()]
param(
    [string]$WorkbenchDirectory,
    [string]$SunshineDirectory,
    [string]$ReviewedVddArchive,
    [ValidatePattern('^v[0-9][a-zA-Z0-9._-]{0,62}$')][string]$ReleaseTag,
    [string]$PreviousPackage,
    [string[]]$UpdateMirrors,
    [switch]$EnableDeviceUpdates,
    [switch]$PublishToDevices
)

$ErrorActionPreference = 'Stop'
$build = [IO.Directory]::CreateDirectory((Join-Path $PSScriptRoot 'build'))
if ($build.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Expected a local build directory.' }
$withUpdates = $EnableDeviceUpdates -or $PublishToDevices -or $ReleaseTag
if ($PreviousPackage -and !$ReleaseTag) { throw 'Specify -ReleaseTag with -PreviousPackage.' }
if ($PreviousPackage) { $PreviousPackage = (Resolve-Path -LiteralPath $PreviousPackage).ProviderPath }
if ($UpdateMirrors) {
    if (!$withUpdates -or $UpdateMirrors.Count -gt 3) { throw 'Specify up to three HTTPS roots on an update-enabled build.' }
    foreach ($root in $UpdateMirrors) {
        if ($root -cnotmatch '^https://[a-zA-Z0-9.-]+(:[0-9]{1,5})?(/[a-zA-Z0-9._~-]+)*/?$' -or
                $root -match '/\.{1,2}(/|$)' -or ![uri]::IsWellFormedUriString($root, [UriKind]::Absolute)) {
            throw 'Expected an anonymous HTTPS mirror root without credentials or a query.'
        }
    }
}
if ($ReleaseTag) {
    $releaseDir = Join-Path $PSScriptRoot "dist/$ReleaseTag"
    if ($ReleaseTag -cnotmatch '^v[0-9]' -or $ReleaseTag.EndsWith('.') -or (Test-Path -LiteralPath $releaseDir)) {
        throw 'Choose a new release tag and output directory.'
    }
}
$oldInfo = $env:GIANTSREMOTE_RELEASE_INFO
$signer = $null
$stage = Join-Path $build.FullName ('release-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $stage | Out-Null
try {
    $buildArgs = @{} + $PSBoundParameters
    $buildArgs.Remove('PublishToDevices')
    $buildArgs.Remove('EnableDeviceUpdates')
    $buildArgs.Remove('ReleaseTag')
    $buildArgs.Remove('PreviousPackage')
    $buildArgs.Remove('UpdateMirrors')
    if ($withUpdates) {
        . (Join-Path $PSScriptRoot 'packaging/DeviceRelease.ps1')
        $signer = Open-DeviceReleaseSigner
        $version = [DateTime]::UtcNow.ToString('yyyyMMddHHmmss',[Globalization.CultureInfo]::InvariantCulture)
        $info = @{version=$version; key=[Convert]::ToBase64String($signer.ExportSubjectPublicKeyInfo())}
        if ($UpdateMirrors) { $info.mirrors = $UpdateMirrors }
        $env:GIANTSREMOTE_RELEASE_INFO = $info | ConvertTo-Json -Compress
    }
    & (Join-Path $PSScriptRoot 'build-app.ps1') -OutputDirectory $stage @buildArgs
    $app = Join-Path $stage 'giantsRemote'
    $verify = Start-Process -FilePath (Join-Path $app 'giantsRemote.exe') -ArgumentList '--verify-runtime' -WindowStyle Hidden -PassThru -Wait
    if ($verify.ExitCode -ne 0) { throw 'Windows runtime verification failed.' }
    if ($ReleaseTag) {
        . (Join-Path $PSScriptRoot 'packaging/WebRelease.ps1')
        $upload = (New-Item -ItemType Directory -Path (Join-Path $stage 'upload')).FullName
        $package = Join-Path $upload 'giantsRemote-Windows-x64.exe'
        & (Join-Path $PSScriptRoot 'package-app.ps1') -AppDirectory $app -OutputFile $package
        New-WebReleaseAssets $signer $version $package $app $ReleaseTag $PreviousPackage $stage
        $dist = [IO.Directory]::CreateDirectory((Join-Path $PSScriptRoot 'dist'))
        if ($dist.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Expected a local dist directory.' }
        [IO.Directory]::Move($upload, $releaseDir)
        $package = Join-Path $releaseDir 'giantsRemote-Windows-x64.exe'
        Write-Host "Verified release assets ready in $releaseDir"
    } else {
        & (Join-Path $PSScriptRoot 'package-app.ps1') -AppDirectory $app
        $package = Join-Path $PSScriptRoot 'dist/giantsRemote-Windows-x64.exe'
    }
    if ($PublishToDevices) {
        Publish-DeviceRelease $signer $version $package
    }
} finally {
    if ($withUpdates) {
        $env:GIANTSREMOTE_RELEASE_INFO = $oldInfo
        if ($signer) { $signer.Dispose() }
    }
    # Only remove this invocation's fresh app image, never an input or a release.
    try {
        $resolved = (Resolve-Path -LiteralPath $stage).ProviderPath
        if ($resolved -ne $stage -or [IO.Path]::GetDirectoryName($resolved) -ne $build.FullName -or
                ([IO.File]::GetAttributes($resolved) -band [IO.FileAttributes]::ReparsePoint) -or
                ([IO.File]::GetAttributes($build.FullName) -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Unexpected release staging path.'
        }
        Remove-Item -LiteralPath $resolved -Recurse -Force
    } catch {
        Write-Warning "Could not clean temporary release directory $stage. $_"
    }
}
