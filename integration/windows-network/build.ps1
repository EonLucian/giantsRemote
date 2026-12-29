[CmdletBinding()]
param([Parameter(Mandatory)][string]$OutputDirectory, [switch]$TestOnly)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$source=Join-Path $root 'integration/moonlight-ipad/tailnet'
$stage=Join-Path $root ('build/network-'+[guid]::NewGuid().ToString('N'))
$dest=$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDirectory)
$null=[IO.Directory]::CreateDirectory($stage)
$null=[IO.Directory]::CreateDirectory($dest)
foreach($file in 'go.mod','go.sum','owner.go','notices.py'){Copy-Item -LiteralPath (Join-Path $source $file) -Destination $stage}
Copy-Item -Path (Join-Path $PSScriptRoot '*.go') -Destination $stage
$tool=Join-Path $root 'tools/go1.27.4/go'
$env:GOWORK='off';$env:GOTOOLCHAIN='local';$env:CGO_ENABLED='0'
$env:GOFLAGS='-mod=readonly -buildvcs=false'
if(Test-Path -LiteralPath "$tool/bin/go.exe"){
    $env:GOROOT=$tool
    $env:PATH="$tool\bin;$env:PATH"
    $env:GOCACHE=Join-Path $root 'tools/gocache'
    $env:GOMODCACHE=Join-Path $root 'tools/gomodcache'
    $env:GOPATH=Join-Path $root 'tools/gopath'
}
$notice = Join-Path $stage 'notices.py'
[IO.File]::WriteAllText($notice, [IO.File]::ReadAllText($notice).Replace('giantsRemote iPad network components','giantsRemote Windows network components'), [Text.UTF8Encoding]::new($false))
Push-Location $stage
try {
    if ((go env GOVERSION) -ne 'go1.27.4') { throw 'Go 1.27.4 required for the embedded network engine.' }
    go test -trimpath -count=1 .
    if($LASTEXITCODE -ne 0){throw 'Network checks failed.'}
    if(!$TestOnly){
        go build -trimpath -ldflags '-s -w -buildid= -H=windowsgui' -o (Join-Path $dest 'giantsRemoteNetwork.exe') .
        if($LASTEXITCODE -ne 0){throw 'Network build failed.'}
        python -X utf8 notices.py (Join-Path $dest 'Network-LICENSE.txt')
        if($LASTEXITCODE -ne 0){throw 'Network notices failed.'}
    }
} finally {Pop-Location}
