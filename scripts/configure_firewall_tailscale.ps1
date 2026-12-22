# Configura una regla de Firewall de Windows de mínimo privilegio para Nexus IA Bridge.
# REQUIERE ejecutarse desde una consola PowerShell como Administrador.
# Permite TCP en el puerto indicado ÚNICAMENTE sobre la interfaz Tailscale y SOLO desde
# la IP Tailscale del teléfono Android autorizado hacia la IP Tailscale de Windows 11.
param(
    [Parameter(Mandatory = $true)]
    [string]$WindowsTailscaleIp,

    [Parameter(Mandatory = $true)]
    [string]$AndroidTailscaleIp,

    [int]$Port = 8765
)

$ErrorActionPreference = "Stop"

$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole(
    [Security.Principal.WindowsBuiltInRole]::Administrator
)
if (-not $isAdmin) {
    Write-Error "Este script requiere permisos de Administrador para crear la regla de Firewall de Windows."
    exit 1
}

$ruleName = "Nexus IA Bridge (Tailscale Only)"
$existing = Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue
if ($existing) {
    Remove-NetFirewallRule -DisplayName $ruleName
}

New-NetFirewallRule `
    -DisplayName $ruleName `
    -Description "Permite acceso a Nexus IA Bridge exclusivamente desde el dispositivo Android autorizado dentro de la red privada Tailscale." `
    -Direction Inbound `
    -Action Allow `
    -Protocol TCP `
    -LocalPort $Port `
    -LocalAddress $WindowsTailscaleIp `
    -RemoteAddress $AndroidTailscaleIp `
    -InterfaceAlias "Tailscale" `
    -Profile Any | Out-Null

Write-Host "Regla de Firewall creada correctamente:"
Get-NetFirewallRule -DisplayName $ruleName | Select-Object DisplayName, Enabled, Direction, Action | Format-Table -AutoSize
Get-NetFirewallRule -DisplayName $ruleName | Get-NetFirewallAddressFilter | Format-List LocalAddress, RemoteAddress
Get-NetFirewallRule -DisplayName $ruleName | Get-NetFirewallPortFilter | Format-List Protocol, LocalPort
