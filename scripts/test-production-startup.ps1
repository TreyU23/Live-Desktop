param([string]$PackagePath)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$testParent = (Resolve-Path -LiteralPath (Join-Path $projectRoot 'backend\target')).Path
$testDirectory = Join-Path $testParent ('startup-test-' + [Guid]::NewGuid().ToString('N'))
$testRoot = Join-Path $testDirectory 'install'
$launcher = Join-Path $testRoot 'native\build\Release\live-desktop-launcher.exe'
$savedJava = $env:JAVA_HOME
$savedData = $env:DATA_DIR
$savedLocalAppData = $env:LOCALAPPDATA
$sentinel = $null
$nodePath = (Get-Command node).Source

. "$PSScriptRoot/local-session.ps1"
function Assert-True($condition, $message) { if (-not $condition) { throw $message } }
function Invoke-LocalApi([string]$Method, [string]$Path) {
    $headers = @{ 'X-Live-Desktop-Window' = Get-LiveDesktopProof }
    $health = Invoke-WebRequest -Headers $headers -UseBasicParsing http://127.0.0.1:4173/health -TimeoutSec 5
    $token = [string]@($health.Headers['X-Live-Desktop-Token'])[0]
    Assert-True (-not [string]::IsNullOrWhiteSpace($token)) 'Local access token was not issued.'
    $params = @{ Method = $Method; Uri = "http://127.0.0.1:4173$Path"; Headers = @{ 'X-Live-Desktop-Token' = $token; 'X-Live-Desktop-Window' = $headers['X-Live-Desktop-Window'] } }
    if ($Method -eq 'Post' -or $Method -eq 'Delete') { $params.ContentType = 'application/json' }
    return Invoke-RestMethod @params
}
function Invoke-Launcher([string]$action) {
    $testSavedPath = $env:PATH
    try {
        # Direct Java selection works while Node and build tools are absent from PATH.
        $env:PATH = Join-Path $env:SystemRoot 'System32'
        & $launcher $action --root $testRoot
        Assert-True ($LASTEXITCODE -eq 0) "Launcher $action failed."
    } finally { $env:PATH = $testSavedPath }
}
function Read-Children {
    $matches = [regex]::Matches((Get-Content -LiteralPath (Join-Path $testRoot '.launcher.log') -Raw), 'Backend PID (\d+), frontend PID (\d+)')
    $last = $matches[$matches.Count - 1]
    return @([int]$last.Groups[1].Value, [int]$last.Groups[2].Value)
}
function Wait-Stopped($ids) {
    $deadline = [DateTime]::UtcNow.AddSeconds(12)
    do {
        $remaining = @($ids | Where-Object { Get-Process -Id $_ -ErrorAction SilentlyContinue })
        if ($remaining.Count -eq 0) { return }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'Owned service processes survived cleanup.'
}
function Wait-SupervisorStopped {
    $deadline = [DateTime]::UtcNow.AddSeconds(12)
    do {
        & $launcher status --root $testRoot | Out-Null
        if ($LASTEXITCODE -eq 2) { return }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'Supervisor survived service failure.'
}
try {
    if (-not $PackagePath) {
        foreach ($folder in @('native\build\Release', 'backend\target', 'frontend\dist')) {
            New-Item -ItemType Directory -Path (Join-Path $testRoot $folder) -Force | Out-Null
        }
        foreach ($name in @('live-desktop-launcher.exe', 'live-desktop-host.exe', 'live-desktop-windows-bridge.exe', 'live-desktop-credentials.dll')) {
            Copy-Item -LiteralPath (Join-Path $projectRoot "native\build\Release\$name") -Destination (Join-Path $testRoot "native\build\Release\$name")
        }
        Copy-Item -LiteralPath (Join-Path $projectRoot 'backend\target\runtime') -Destination (Join-Path $testRoot 'backend\target') -Recurse
        Copy-Item -LiteralPath (Join-Path $projectRoot 'frontend\dist\client') -Destination (Join-Path $testRoot 'frontend\dist') -Recurse
    }
    if ($PackagePath) {
        $packageExtract = Join-Path $testRoot 'extracted'
        Expand-Archive -LiteralPath (Resolve-Path -LiteralPath $PackagePath).Path -DestinationPath $packageExtract
        $runtimePackage = Join-Path $packageExtract 'Live-Desktop'
        $manifest = Get-Content -LiteralPath (Join-Path $runtimePackage 'manifest.json') -Raw | ConvertFrom-Json
        foreach ($entry in $manifest.files) {
            $file = Join-Path $runtimePackage $entry.path
            Assert-True ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant() -eq $entry.sha256) "Package hash mismatch: $($entry.path)"
        }
        foreach ($entry in Get-ChildItem -LiteralPath $runtimePackage -Force) {
            Copy-Item -LiteralPath $entry.FullName -Destination $testRoot -Recurse -Force
        }
    }
    $env:JAVA_HOME = if ($PackagePath -and $manifest.includesJavaRuntime) { '' } else { (Resolve-Path -LiteralPath (Join-Path $projectRoot '.tools\jdk-21')).Path }
    $env:DATA_DIR = Join-Path $testRoot 'data'
    $env:LOCALAPPDATA = Join-Path $testDirectory 'local-app-data'
    Invoke-Launcher start
    Assert-True (Test-Path -LiteralPath (Join-Path $env:LOCALAPPDATA 'Live Desktop\Workspace') -PathType Container) 'Launcher did not create the dedicated assistant workspace.'
    $env:LIVE_DESKTOP_SMOKE_PROOF = Get-LiveDesktopProof
    try { & $nodePath (Join-Path $projectRoot 'frontend/tests/runtime-smoke.mjs') }
    finally { Remove-Item Env:LIVE_DESKTOP_SMOKE_PROOF }
    Assert-True ($LASTEXITCODE -eq 0) 'Built dashboard browser smoke failed.'
    $first = Read-Children
    Assert-True ((Get-Process -Id $first[1]).ProcessName -eq 'live-desktop-host') 'Production frontend is not native.'
    $measurements = @(Get-Content -LiteralPath (Join-Path $testRoot '.startup-metrics.jsonl') | ForEach-Object { $_ | ConvertFrom-Json })
    Assert-True (@($measurements | Where-Object { $_.event -eq 'services-ready' -and $_.host_ready_ms -gt 0 -and $_.proxy_ready_ms -gt 0 }).Count -gt 0) 'Readiness stage metrics missing.'
    Assert-True (@($measurements | Where-Object { $_.event -eq 'launch-ready' -and $_.launch_to_ready_ms -gt 0 }).Count -gt 0) 'Launch timing missing.'
    Invoke-Launcher start
    $duplicate = Read-Children
    Assert-True (($duplicate -join ',') -eq ($first -join ',')) 'Duplicate start created new services.'
    $health = Invoke-RestMethod http://127.0.0.1:4173/health -Headers @{ 'X-Live-Desktop-Window' = Get-LiveDesktopProof }
    Assert-True ($null -ne $health) 'Frontend health proxy failed.'
    Invoke-Launcher restart
    $second = Read-Children
    Assert-True (($second -join ',') -ne ($first -join ',')) 'Restart did not replace services.'
    Wait-Stopped $first
    Invoke-Launcher shutdown
    Wait-Stopped $second
    Invoke-Launcher shutdown

    $requests = @()
    1..2 | ForEach-Object {
        $requests += Start-Process -FilePath $launcher -ArgumentList @('start', '--root', ('"' + $testRoot + '"')) -WindowStyle Hidden -PassThru
    }
    foreach ($request in $requests) { Assert-True ($request.WaitForExit(70000)) 'Concurrent start timed out.'; Assert-True ($request.ExitCode -eq 0) 'Concurrent start failed.' }
    $apiBefore = Read-Children
    $apiRestart = Invoke-LocalApi Post /api/runtime/restart
    Assert-True ($apiRestart.status -eq 'accepted') 'Dashboard restart was not accepted.'
    # The launcher waits for readiness again after the request cleared its readiness event.
    Invoke-Launcher start
    $apiAfter = Read-Children
    Assert-True (($apiBefore -join ',') -ne ($apiAfter -join ',')) 'Dashboard restart did not replace services.'
    Wait-Stopped $apiBefore
    $apiShutdown = Invoke-LocalApi Post /api/runtime/shutdown
    Assert-True ($apiShutdown.status -eq 'accepted') 'Dashboard shutdown was not accepted.'
    Wait-Stopped $apiAfter
    Invoke-Launcher shutdown

    # Sentinel listener is created by this test and must survive a failed start.
    $sentinelScript = Join-Path $testRoot 'sentinel.cjs'
    Set-Content -LiteralPath $sentinelScript -Value "require('node:http').createServer((q,s)=>{s.setHeader('content-type','text/plain');s.end('sentinel')}).listen(4173,'127.0.0.1');"
    $sentinel = Start-Process -FilePath $nodePath -ArgumentList @(('"' + $sentinelScript + '"')) -WindowStyle Hidden -PassThru -RedirectStandardError (Join-Path $testRoot 'sentinel.err.log')
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    do {
        try { $body = (Invoke-WebRequest -UseBasicParsing http://127.0.0.1:4173 -TimeoutSec 1).Content } catch { $body = '' }
        if ($body -eq 'sentinel') { break }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $deadline)
    if ($body -ne 'sentinel') { Get-Content -LiteralPath (Join-Path $testRoot 'sentinel.err.log'); throw 'Sentinel did not start.' }
    & $launcher start --root $testRoot
    Assert-True ($LASTEXITCODE -ne 0) 'Occupied port was accepted.'
    Assert-True ((Invoke-WebRequest -UseBasicParsing http://127.0.0.1:4173).Content -eq 'sentinel') 'Unrelated listener was killed.'
    Stop-Process -InputObject $sentinel -Force; $sentinel.WaitForExit(); $sentinel = $null

    Invoke-Launcher start
    $third = Read-Children
    # Terminate only the frontend this test launched; the supervisor must clean up its backend.
    Stop-Process -Id $third[1] -Force
    Wait-Stopped $third
    Wait-SupervisorStopped

    Invoke-Launcher start
    $fourth = Read-Children
    Invoke-LocalApi Get /api/system | Out-Null
    $bridges = @(Get-CimInstance Win32_Process -Filter "Name = 'live-desktop-windows-bridge.exe'" | Where-Object ParentProcessId -eq $fourth[0] | ForEach-Object { [int]$_.ProcessId })
    Assert-True ($bridges.Count -gt 0) 'Backend bridge descendant was not observed.'
    $supervisorMatches = [regex]::Matches((Get-Content -LiteralPath (Join-Path $testRoot '.launcher.log') -Raw), 'Supervisor PID (\d+)')
    $supervisorId = [int]$supervisorMatches[$supervisorMatches.Count - 1].Groups[1].Value
    Stop-Process -Id $supervisorId -Force
    Wait-Stopped ($fourth + $bridges)
    $hostExe = Join-Path $testRoot 'native\build\Release\live-desktop-host.exe'
    Move-Item -LiteralPath $hostExe -Destination ($hostExe + '.missing')
    # These launches are expected to fail. Windows PowerShell 5.1 turns captured native stderr into
    # terminating errors under 'Stop', so capture them with 'Continue' and assert on exit code and text.
    $ErrorActionPreference = 'Continue'
    $missingOutput = (& $launcher start --root $testRoot 2>&1 | Out-String)
    $missingExit = $LASTEXITCODE
    Copy-Item -LiteralPath $launcher -Destination $hostExe
    $failureOutput = (& $launcher start --root $testRoot 2>&1 | Out-String)
    $failureExit = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    Assert-True ($missingExit -ne 0 -and $missingOutput.Contains('live-desktop-host.exe')) 'Missing native host diagnostic failed.'
    Assert-True ($failureExit -ne 0 -and $failureOutput.Contains('Native frontend host exited with code')) 'Native child failure diagnostic failed.'
    Move-Item -LiteralPath ($hostExe + '.missing') -Destination $hostExe -Force
    # CDS is optional: missing and corrupt archives must fall back safely.
    $cds = Join-Path $testRoot 'backend\target\runtime\application.jsa'
    if (Test-Path -LiteralPath $cds) {
        Move-Item -LiteralPath $cds -Destination ($cds + '.saved')
        Invoke-Launcher start
        Invoke-Launcher shutdown
        Set-Content -LiteralPath $cds -Value 'synthetic-invalid-CDS-archive'
        Invoke-Launcher start
        Invoke-Launcher shutdown
        Move-Item -LiteralPath ($cds + '.saved') -Destination $cds -Force
    }
    $jar = Join-Path $testRoot 'backend\target\runtime\live-desktop-backend.jar'
    Move-Item -LiteralPath $jar -Destination ($jar + '.missing')
    & $launcher start --root $testRoot
    Assert-True ($LASTEXITCODE -ne 0) 'Missing packaged backend was accepted.'
    $metrics = @(Get-Content -LiteralPath (Join-Path $testRoot '.startup-metrics.jsonl') | ForEach-Object { $_ | ConvertFrom-Json })
    $times = @($metrics | Where-Object { $_.event -eq 'launch-ready' -and -not $_.reused } | ForEach-Object { $_.launch_to_ready_ms } | Sort-Object)
    Write-Output ("Fresh launch/restart measurements (ms): " + ($times -join ', '))
    Write-Output ("Native host readiness from supervisor entry (ms): " + (($metrics | Where-Object event -eq 'services-ready' | ForEach-Object host_ready_ms) -join ', '))
    Write-Output 'PASS: duplicate/concurrent start, HTTP proxy, CLI/API restart/shutdown, occupied-port isolation, service failure, supervisor termination with bridge cleanup, missing artifact.'
} finally {
    if ($sentinel -and -not $sentinel.HasExited) { Stop-Process -InputObject $sentinel -Force }
    if (Test-Path -LiteralPath $launcher) { & $launcher shutdown --root $testRoot }
    if (Test-Path -LiteralPath (Join-Path $testRoot '.launcher.log')) { Get-Content -LiteralPath (Join-Path $testRoot '.launcher.log') }
    $env:JAVA_HOME = $savedJava; $env:DATA_DIR = $savedData
    $env:LOCALAPPDATA = $savedLocalAppData
    # Verify the absolute deletion target stays within the designated test parent.
    $resolvedTestRoot = [IO.Path]::GetFullPath($testDirectory)
    if ($resolvedTestRoot.StartsWith($testParent + '\', [StringComparison]::OrdinalIgnoreCase)) {
        Remove-Item -LiteralPath $resolvedTestRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
