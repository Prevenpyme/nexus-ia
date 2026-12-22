# Ejecuta la batería de pruebas locales de Nexus IA Bridge.
param(
    [switch]$IncludeLiveAcp
)

$ErrorActionPreference = "Stop"
$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
Set-Location $RepoRoot
$env:PYTHONPATH = Join-Path $RepoRoot "server"

if ($IncludeLiveAcp) {
    $env:NEXUS_IA_RUN_LIVE_ACP_TESTS = "1"
}

python -m unittest discover -s tests -p "test_*.py" -v
exit $LASTEXITCODE
