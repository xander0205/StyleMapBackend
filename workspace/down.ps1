<#
.SYNOPSIS  Detiene StyleMap. Conserva los datos de PostgreSQL (volumen stylemap_pgdata).
#>
$ErrorActionPreference = 'Continue'  # PS 5.1: no tratar stderr de docker como error; se valida $LASTEXITCODE
Set-Location $PSScriptRoot
docker compose down
