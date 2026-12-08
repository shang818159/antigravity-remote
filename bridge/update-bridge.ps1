param(
    [switch]$Check,
    [switch]$SkipInstall
)

$ErrorActionPreference = "Stop"

$BridgeDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$BridgeExe = Join-Path $BridgeDir ".venv\Scripts\agy-bridge.exe"

if (-not (Test-Path -LiteralPath $BridgeExe)) {
    Write-Error "Could not find '$BridgeExe'. Create the venv and run 'pip install -e .[dev]' in '$BridgeDir' first."
    exit 1
}

$CmdArgs = @("update")
if ($Check) {
    $CmdArgs += "--check"
}
if ($SkipInstall) {
    $CmdArgs += "--skip-install"
}

& $BridgeExe @CmdArgs
exit $LASTEXITCODE
