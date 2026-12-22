# Arranca Nexus IA Bridge en modo local seguro (127.0.0.1).
# Requiere la variable de entorno NEXUS_IA_API_TOKEN o NEXUS_IA_API_TOKEN_FILE.
param(
    [string]$ConfigPath = "server/config.local.json"
)

$ErrorActionPreference = "Stop"
$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
Set-Location $RepoRoot

if (-not $env:NEXUS_IA_API_TOKEN -and -not $env:NEXUS_IA_API_TOKEN_FILE) {
    Write-Error "Falta NEXUS_IA_API_TOKEN o NEXUS_IA_API_TOKEN_FILE. Genera uno con .\scripts\generate_token.ps1"
    exit 1
}

if (-not (Test-Path $ConfigPath)) {
    Write-Warning "No existe $ConfigPath; usando server/config.example.json (crea server/config.local.json para tus proyectos)."
    $ConfigPath = "server/config.example.json"
}

$env:PYTHONPATH = Join-Path $RepoRoot "server"
python -m nexus_bridge.main $ConfigPath
