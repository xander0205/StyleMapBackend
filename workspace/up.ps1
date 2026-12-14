<#
.SYNOPSIS  Construye y levanta StyleMap (PostgreSQL, Mailpit, backend, web) y espera a que esten healthy.
.EXAMPLE   .\up.ps1            # construye imagenes si cambiaron y levanta
           .\up.ps1 -NoBuild   # levanta con las imagenes existentes
#>
param([switch]$NoBuild)
$ErrorActionPreference = 'Continue'  # PS 5.1: no tratar stderr de docker como error; se valida $LASTEXITCODE
Set-Location $PSScriptRoot

if (-not (Test-Path .env)) {
    $dbPass = -join ((48..57) + (65..90) + (97..122) | Get-Random -Count 24 | ForEach-Object { [char]$_ })
    (Get-Content .env.example) -replace '^DB_PASSWORD=.*', "DB_PASSWORD=$dbPass" | Set-Content .env -Encoding utf8
    Write-Host '.env creado desde .env.example con una clave local aleatoria.' -ForegroundColor Yellow
}

# Agrega a un .env antiguo las claves nuevas de .env.example que le falten.
$envText = Get-Content .env -Raw
foreach ($line in Get-Content .env.example) {
    if ($line -match '^([A-Z_]+)=') {
        $key = $Matches[1]
        if ($envText -notmatch "(?m)^$key=") { Add-Content .env $line -Encoding utf8 }
    }
}

# Genera un JWT_SECRET local aleatorio si esta vacio.
if ((Get-Content .env) -match '^JWT_SECRET=\s*$') {
    $bytes = New-Object byte[] 48
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $secret = [Convert]::ToBase64String($bytes)
    (Get-Content .env) | ForEach-Object { if ($_ -match '^JWT_SECRET=') { "JWT_SECRET=$secret" } else { $_ } } |
        Set-Content .env -Encoding utf8
    Write-Host 'JWT_SECRET local generado en .env.' -ForegroundColor Yellow
}

docker info *> $null
if ($LASTEXITCODE -ne 0) { throw 'Docker no responde. Abre Docker Desktop y vuelve a intentarlo.' }

$composeArgs = @('compose', 'up', '-d', '--wait', '--wait-timeout', '300')
if (-not $NoBuild) { $composeArgs += '--build' }
docker @composeArgs
if ($LASTEXITCODE -ne 0) { Write-Host 'Fallo el arranque. Revisa: .\logs.ps1' -ForegroundColor Red; exit 1 }

& "$PSScriptRoot\status.ps1"
