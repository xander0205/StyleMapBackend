<#
.SYNOPSIS  Estado de contenedores y comprobacion HTTP de cada servicio.
#>
Set-Location $PSScriptRoot
$envFile = @{}
if (Test-Path .env) { Get-Content .env | Where-Object { $_ -match '^\s*([A-Z_]+)=(.*)$' } | ForEach-Object { $envFile[$Matches[1]] = $Matches[2] } }
$api  = if ($envFile.API_PORT) { $envFile.API_PORT } else { 8085 }
$web  = if ($envFile.WEB_PORT) { $envFile.WEB_PORT } else { 4280 }
$mail = if ($envFile.MAILPIT_UI_PORT) { $envFile.MAILPIT_UI_PORT } else { 8025 }

docker compose ps --format 'table {{.Service}}\t{{.Status}}\t{{.Ports}}'
Write-Host ''
$checks = [ordered]@{
    'API health'           = "http://localhost:$api/actuator/health"
    'API info'             = "http://localhost:$api/api/v1/system/info"
    'Web'                  = "http://localhost:$web/"
    'Web -> API (proxy)'   = "http://localhost:$web/api/v1/system/info"
    'Swagger UI'           = "http://localhost:$api/swagger-ui.html"
    'Mailpit'              = "http://localhost:$mail/"
}
foreach ($c in $checks.GetEnumerator()) {
    try {
        $r = Invoke-WebRequest -Uri $c.Value -UseBasicParsing -TimeoutSec 5
        Write-Host ("[OK]    {0,-20} {1}  ({2})" -f $c.Key, $c.Value, $r.StatusCode) -ForegroundColor Green
    } catch {
        Write-Host ("[FALLA] {0,-20} {1}" -f $c.Key, $c.Value) -ForegroundColor Red
    }
}
