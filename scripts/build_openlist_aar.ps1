param(
    [string]$CoreDir = (Join-Path $PSScriptRoot '../build/openlist-core-src'),
    [string]$Output = (Join-Path $PSScriptRoot '../app/libs/openlistlib.aar'),
    [string]$Upstream = 'https://github.com/OpenListTeam/OpenList.git',
    [switch]$Test
)

$ErrorActionPreference = 'Stop'
$upstreamCommit = '0497ee853853eff5fc0ada9f21684a990887de83'
$mobileVersion = 'v0.0.0-20261202152028-1141fba19917'
$patch = Join-Path $PSScriptRoot 'openlist-embedded.patch'
$CoreDir = [IO.Path]::GetFullPath($CoreDir)
$Output = [IO.Path]::GetFullPath($Output)

function Invoke-Checked {
    param([string]$Executable, [string[]]$ArgumentList)
    & $Executable @ArgumentList
    if ($LASTEXITCODE -ne 0) {
        throw "$Executable exited with code $LASTEXITCODE"
    }
}

if (Test-Path -LiteralPath $CoreDir) {
    throw "Core directory already exists: $CoreDir. Choose a new -CoreDir; no existing files are overwritten."
}
if (Test-Path -LiteralPath $Output) {
    throw "AAR already exists: $Output. Choose a new -Output; no existing AAR is overwritten."
}
if (-not $env:ANDROID_HOME -or -not $env:JAVA_HOME) {
    throw 'Set ANDROID_HOME and JAVA_HOME before building the core.'
}
$env:ANDROID_NDK_HOME = Join-Path $env:ANDROID_HOME 'ndk/30.0.16248370'
if (-not (Test-Path -LiteralPath $env:ANDROID_NDK_HOME -PathType Container)) {
    throw "Install NDK 30.0.16248370 under ANDROID_HOME: $env:ANDROID_NDK_HOME"
}
$env:Path = (Join-Path $env:JAVA_HOME 'bin') + [IO.Path]::PathSeparator + $env:Path
$env:GOFLAGS = '-trimpath -mod=readonly'

New-Item -ItemType Directory -Path $CoreDir -Force | Out-Null
New-Item -ItemType Directory -Path (Split-Path -Parent $Output) -Force | Out-Null
Invoke-Checked git @('-C', $CoreDir, 'init', '--quiet')
Invoke-Checked git @('-C', $CoreDir, 'config', 'core.autocrlf', 'false')
Invoke-Checked git @('-C', $CoreDir, 'fetch', '--no-tags', '--depth=1', $Upstream, $upstreamCommit)
Invoke-Checked git @('-C', $CoreDir, 'checkout', '--quiet', '--detach', $upstreamCommit)
Invoke-Checked git @('-C', $CoreDir, 'apply', '--check', $patch)
Invoke-Checked git @('-C', $CoreDir, 'apply', $patch)

Push-Location $CoreDir
try {
    $toolBin = Join-Path $CoreDir '.android-build-tools'
    $oldGoBin = $env:GOBIN
    $env:GOBIN = $toolBin
    try {
        Invoke-Checked go @('install', "golang.org/x/mobile/cmd/gomobile@$mobileVersion", "golang.org/x/mobile/cmd/gobind@$mobileVersion")
    } finally {
        $env:GOBIN = $oldGoBin
    }
    $env:Path = $toolBin + [IO.Path]::PathSeparator + $env:Path
    if ($Test) {
        Invoke-Checked go @('test', '-short', './openlistlib', './internal/bootstrap', './internal/net', './server/webdav', './drivers/aliyundrive_open')
    }
    Invoke-Checked gomobile @('bind', '-androidapi', '23', '-target=android/arm,android/arm64', '-ldflags=-s -w', '-o', $Output, './openlistlib')
    Get-FileHash -Algorithm SHA256 -LiteralPath $Output
} finally {
    Pop-Location
}
