<#
.SYNOPSIS  Respaldo de la base local (pg_dump) en la carpeta backups\. No borra ni modifica datos.
.EXAMPLE   .\backup.ps1
.NOTES     Restaurar reemplaza los datos actuales; ver StyleMapBackend\deploy\backup.sh.
#>
Set-Location $PSScriptRoot
New-Item -ItemType Directory -Force backups | Out-Null
$file = "backups\stylemap-$((Get-Date).ToUniversalTime().ToString('yyyyMMdd-HHmmss')).dump"
# cmd conserva los bytes del volcado binario (PowerShell 5.1 los convertiria a texto).
cmd /c "docker compose exec -T postgres sh -c ""pg_dump -U `$POSTGRES_USER -d `$POSTGRES_DB -Fc"" > $file"
if ($LASTEXITCODE -ne 0) { Write-Host "[ERROR] No se pudo crear el respaldo" -ForegroundColor Red; exit 1 }
Write-Host "[OK] Respaldo: $file ($([math]::Round((Get-Item $file).Length / 1KB)) KB)" -ForegroundColor Green
