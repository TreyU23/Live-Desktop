$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
. "$PSScriptRoot/local-session.ps1"
$pathBefore = $env:Path
$proofBefore = $env:LIVE_DESKTOP_BRIDGE_SECRET
try {
    $pnpm = Get-Command pnpm.cmd -ErrorAction SilentlyContinue
    if ($pnpm) { $runner = $pnpm.Source } else {
        $bundled = Join-Path ([Environment]::GetFolderPath('UserProfile')) '.cache/codex-runtimes/codex-primary-runtime/dependencies'
        $runner = Join-Path $bundled 'bin/fallback/pnpm.cmd'
        if (-not (Test-Path -LiteralPath $runner)) { throw 'Install pnpm to build the frontend.' }
        $env:Path = (Join-Path $bundled 'node/bin') + ';' + $env:Path
    }
    & $runner --dir (Join-Path $projectRoot 'frontend') build
    if ($LASTEXITCODE -ne 0) { throw 'Frontend build failed.' }
    $env:LIVE_DESKTOP_BRIDGE_SECRET = Get-LiveDesktopProof
    & "$projectRoot/native/build/Release/live-desktop-host.exe" --root $projectRoot --window
    if ($LASTEXITCODE -ne 0) { throw 'Dashboard window exited with an error.' }
} finally {
    $env:Path = $pathBefore
    $env:LIVE_DESKTOP_BRIDGE_SECRET = $proofBefore
}
