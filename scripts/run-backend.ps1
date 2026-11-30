$ErrorActionPreference = "Stop"

$projectRoot = Split-Path -Parent $PSScriptRoot
$nativeRelease = Join-Path $projectRoot "native\build\Release"
foreach ($artifact in @('live-desktop-windows-bridge.exe', 'live-desktop-credentials.dll')) {
    if (-not (Test-Path -LiteralPath (Join-Path $nativeRelease $artifact) -PathType Leaf)) {
        throw "Native Windows integration is missing $artifact. Run scripts/build-windows-bridge.ps1 before starting the backend."
    }
}
$localJdk = Join-Path $projectRoot ".tools\jdk-21"

if (Test-Path (Join-Path $localJdk "bin\java.exe")) {
    $env:JAVA_HOME = $localJdk
}

if (-not $env:JAVA_HOME -and -not (Get-Command java -ErrorAction SilentlyContinue)) {
    throw "Java 21 is required. Install a JDK or run scripts/bootstrap-java.ps1."
}

$env:MAVEN_USER_HOME = Join-Path $projectRoot ".tools\maven-home"
if (-not $env:DATA_DIR) {
    $env:DATA_DIR = Join-Path $projectRoot "data"
}
# Native binaries (credential DLL, Windows bridge, launcher) load from this checkout, never from WORKSPACE_ROOT.
$env:LIVE_DESKTOP_ROOT = $projectRoot
if (-not $env:WORKSPACE_ROOT -and $env:LOCALAPPDATA) {
    $env:WORKSPACE_ROOT = Join-Path $env:LOCALAPPDATA "Live Desktop\Workspace-Dev"
    try {
        New-Item -ItemType Directory -Path $env:WORKSPACE_ROOT -Force | Out-Null
    } catch {
        Write-Warning "Could not create the development assistant workspace."
    }
}

. "$PSScriptRoot/local-session.ps1"
$proofBefore = $env:LIVE_DESKTOP_BRIDGE_SECRET
$session = New-LiveDesktopDevelopmentSession
Push-Location $projectRoot
try {
    $env:LIVE_DESKTOP_BRIDGE_SECRET = Get-LiveDesktopProof
    & ".\mvnw.cmd" -pl backend spring-boot:run
} finally {
    $env:LIVE_DESKTOP_BRIDGE_SECRET = $proofBefore
    $session.Dispose()
    Pop-Location
}
