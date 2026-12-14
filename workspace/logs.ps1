<#
.SYNOPSIS  Sigue los logs. Sin argumento: todos los servicios.
.EXAMPLE   .\logs.ps1 backend
#>
param([string]$Service)
Set-Location $PSScriptRoot
if ($Service) { docker compose logs -f --tail 200 $Service } else { docker compose logs -f --tail 100 }
