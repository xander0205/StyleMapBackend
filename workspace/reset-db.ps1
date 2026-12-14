<#
.SYNOPSIS  BORRA la base de datos local de StyleMap (volumen stylemap_pgdata) y la recrea vacia.
           Accion destructiva: pide confirmacion escribiendo BORRAR.
#>
$ErrorActionPreference = 'Continue'
Set-Location $PSScriptRoot
Write-Host 'Esto elimina TODOS los datos locales de PostgreSQL de StyleMap (volumen stylemap_pgdata).' -ForegroundColor Yellow
$answer = Read-Host 'Escribe BORRAR para continuar'
if ($answer -ne 'BORRAR') { Write-Host 'Cancelado.'; exit 0 }
docker compose stop backend postgres
docker compose rm -f postgres
docker volume rm stylemap_pgdata
docker compose up -d --wait postgres backend
Write-Host 'Base de datos recreada; Flyway aplico las migraciones al arrancar el backend.' -ForegroundColor Green
