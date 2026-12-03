# Exercise the real packager on disposable files, without building or starting the app.
$ErrorActionPreference = 'Stop'
$root = Join-Path ([IO.Path]::GetTempPath()) ('live-desktop-package-test-' + [Guid]::NewGuid().ToString('N'))
try {
    $artifacts = @(
        'start.cmd', '.env.example', 'README.md', 'PRODUCT.md', 'DESIGN.md',
        'backend/README.md', 'frontend/README.md', 'native/README.md',
        'scripts/bootstrap-java.ps1', 'scripts/local-session.ps1',
        'native/build/Release/live-desktop-launcher.exe', 'native/build/Release/live-desktop-host.exe',
        'native/build/Release/live-desktop-windows-bridge.exe', 'native/build/Release/live-desktop-credentials.dll',
        'backend/target/runtime/backend.jar', 'frontend/dist/client/index.html', 'docs/VALIDATION.md'
    )
    foreach ($relative in $artifacts) {
        $path = Join-Path $root $relative
        New-Item -ItemType Directory -Path (Split-Path -Parent $path) -Force | Out-Null
        Set-Content -LiteralPath $path -Value 'Fixture'
    }
    $packager = Join-Path $root 'scripts/package-production.ps1'
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'package-production.ps1') -Destination $packager
    $distribution = Join-Path $root 'dist'
    $archive = Join-Path $distribution 'Live-Desktop-windows-x64.zip'
    & $packager -SkipBuild | Out-Null
    $oldHash = (Get-FileHash -LiteralPath $archive).Hash
    Set-Content -LiteralPath (Join-Path $root 'start.cmd') -Value 'New fixture'
    try {
        # Simulate an error after the new ZIP has been written but before it may be published.
        & {
            function Get-FileHash {
                param([string]$LiteralPath, [string]$Algorithm)
                if ($LiteralPath -match '\.(tmp|zip)$') { throw 'Injected archive hash failure.' }
                Microsoft.PowerShell.Utility\Get-FileHash -LiteralPath $LiteralPath -Algorithm $Algorithm
            }
            & $packager -SkipBuild | Out-Null
        }
        throw 'Expected the packaging attempt to fail.'
    } catch {
        if ($_.Exception.Message -ne 'Injected archive hash failure.') { throw }
    }
    if ((Get-FileHash -LiteralPath $archive).Hash -ne $oldHash) { throw 'The last good ZIP changed during a failed packaging attempt.' }
    if (@(Get-ChildItem -LiteralPath $distribution -Force).Count -ne 1) { throw 'A failed attempt left temporary packaging files.' }

    $output = & $packager -SkipBuild
    $newHash = (Get-FileHash -LiteralPath $archive).Hash.ToLowerInvariant()
    if ($newHash -eq $oldHash.ToLowerInvariant()) { throw 'A successful packaging attempt did not replace the old ZIP.' }
    if ($output -notcontains "Tag message line: Live-Desktop-windows-x64.zip SHA-256: $newHash") { throw 'The printed checksum does not match the published ZIP.' }
    if (@(Get-ChildItem -LiteralPath $distribution -Force).Count -ne 1) { throw 'A successful attempt left temporary packaging files.' }
    Write-Output 'Package publication preserves the last good archive on failure.'
} finally {
    Remove-Item -LiteralPath $root -Recurse -Force -ErrorAction SilentlyContinue
}
