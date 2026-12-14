<#
.SYNOPSIS  Arranca la app movil (Expo) para probarla en un telefono con Expo Go en la misma red WiFi.
.EXAMPLE   .\movil.ps1                 # detecta la IP de la WiFi
.EXAMPLE   .\movil.ps1 -Ip 192.168.1.76
.EXAMPLE   .\movil.ps1 -Tunnel         # si el telefono no llega al PC por la WiFi (solo la app; la API sigue por la IP)
.NOTES     Requiere API_BIND=0.0.0.0 en .env (la API escuchando en la red). Al terminar: Ctrl+C y deja API_BIND=127.0.0.1.
#>
param([string]$Ip, [switch]$Tunnel)
Set-Location $PSScriptRoot

if (-not $Ip) {
    # Solo el adaptador Wi-Fi con puerta de enlace: ignora Tailscale, WSL, Hyper-V y Docker.
    $Ip = Get-NetIPConfiguration |
        Where-Object { $_.InterfaceAlias -match 'Wi-?Fi|Inal' -and $_.IPv4DefaultGateway -and $_.NetAdapter.Status -eq 'Up' } |
        ForEach-Object { $_.IPv4Address.IPAddress } | Select-Object -First 1
}
if (-not $Ip) { Write-Host "[ERROR] No encontre la IP de la WiFi. Usa: .\movil.ps1 -Ip 192.168.x.x" -ForegroundColor Red; exit 1 }
Write-Host "IP de la WiFi: $Ip"

# 1. La API debe escuchar en la red.
$bind = (Get-Content .env -ErrorAction SilentlyContinue | Where-Object { $_ -match '^API_BIND=' }) -replace '^API_BIND=', ''
if ($bind -ne '0.0.0.0') {
    Write-Host "[AVISO] En .env API_BIND no es 0.0.0.0: el telefono no podra llegar a la API." -ForegroundColor Yellow
    Write-Host "        Cambialo a API_BIND=0.0.0.0 y ejecuta .\up.ps1 -NoBuild" -ForegroundColor Yellow
}
try {
    $h = Invoke-RestMethod "http://${Ip}:8085/actuator/health" -TimeoutSec 5
    Write-Host "[OK]    API en http://${Ip}:8085 ($($h.status))" -ForegroundColor Green
} catch {
    Write-Host "[ERROR] La API no responde en http://${Ip}:8085. Revisa .\status.ps1 y API_BIND." -ForegroundColor Red; exit 1
}

# 2. La red WiFi como Publica bloquea a Metro (puerto 8081) en el firewall.
$netCat = (Get-NetConnectionProfile | Where-Object { $_.InterfaceAlias -match 'Wi-?Fi|Inal' }).NetworkCategory
if ($netCat -eq 'Public') {
    Write-Host "[AVISO] Windows tiene tu WiFi como red PUBLICA: el firewall puede bloquear la app (puerto 8081)." -ForegroundColor Yellow
    Write-Host "        Si es la red de tu casa: Configuracion > Red e Internet > Wi-Fi > (tu red) > Red privada." -ForegroundColor Yellow
}

# 3. Expo con la URL de la API y la IP correcta en el codigo QR.
$mobile = Join-Path $PSScriptRoot 'StyleMapFrontend\mobile'
Set-Content -Path (Join-Path $mobile '.env') -Value "EXPO_PUBLIC_API_URL=http://${Ip}:8085" -Encoding ascii
$env:REACT_NATIVE_PACKAGER_HOSTNAME = $Ip
Set-Location $mobile
if (-not (Test-Path node_modules)) { npm ci }
Write-Host "Escanea el codigo QR con la camara del iPhone (o con Expo Go en Android). Ctrl+C para detener."
if ($Tunnel) { npx expo start -c --tunnel } else { npx expo start -c --lan }
