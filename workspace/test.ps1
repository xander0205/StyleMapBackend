<#
.SYNOPSIS  Ejecuta las pruebas de backend (en Docker con Java 25), web (Vitest) y movil (typecheck + expo-doctor).
.EXAMPLE   .\test.ps1            # todo
           .\test.ps1 -Only backend
#>
param([ValidateSet('all', 'backend', 'web', 'mobile')][string]$Only = 'all')
$ErrorActionPreference = 'Continue'  # PS 5.1: no tratar stderr de docker como error; se valida $LASTEXITCODE
$root = $PSScriptRoot
$failed = @()

if ($Only -in 'all', 'backend') {
    Write-Host '== Backend (Maven verify con Testcontainers, Java 25 en contenedor)' -ForegroundColor Cyan
    docker volume create stylemap-m2 *> $null
    docker run --rm -v "${root}\StyleMapBackend:/app" -v stylemap-m2:/root/.m2 `
        -v //var/run/docker.sock:/var/run/docker.sock -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
        -w /app maven:3.9-eclipse-temurin-25 ./mvnw -B verify
    if ($LASTEXITCODE -ne 0) { $failed += 'backend' }
}
if ($Only -in 'all', 'web') {
    Write-Host '== Web (Angular: pruebas unitarias + build)' -ForegroundColor Cyan
    Push-Location "$root\StyleMapFrontend\web"
    if (-not (Test-Path node_modules)) { npm ci --no-audit --no-fund }
    npx ng test --watch=false; if ($LASTEXITCODE -ne 0) { $failed += 'web-test' }
    npx ng build; if ($LASTEXITCODE -ne 0) { $failed += 'web-build' }
    Pop-Location
}
if ($Only -in 'all', 'mobile') {
    Write-Host '== Movil (Expo: typecheck + expo-doctor)' -ForegroundColor Cyan
    Push-Location "$root\StyleMapFrontend\mobile"
    if (-not (Test-Path node_modules)) { npm ci --no-audit --no-fund }
    npx tsc --noEmit; if ($LASTEXITCODE -ne 0) { $failed += 'mobile-typecheck' }
    npx expo-doctor; if ($LASTEXITCODE -ne 0) { $failed += 'mobile-doctor' }
    Pop-Location
}
if ($failed) { Write-Host "FALLARON: $($failed -join ', ')" -ForegroundColor Red; exit 1 }
Write-Host 'Todas las pruebas pasaron.' -ForegroundColor Green
