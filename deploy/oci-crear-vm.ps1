<#
.SYNOPSIS
  Crea la VM "stylemap-pre" (Ampere A1, ARM64) en Oracle Cloud y reintenta mientras no haya capacidad.

.DESCRIPTION
  Usa el OCI CLI con el perfil DEFAULT de $HOME\.oci\config. No contiene secretos.
  - Compartimento: el tenancy del config (o -CompartmentId).
  - Imagen: la más reciente "Canonical Ubuntu 24.04" aarch64 compatible con VM.Standard.A1.Flex (no Minimal).
  - Red: usa una subred pública existente; si no hay, crea stylemap-vcn (10.0.0.0/16) con internet gateway,
    ruta 0.0.0.0/0, security list con TCP 22, 80 y 443 y subred pública 10.0.0.0/24 (reutiliza lo que ya exista).
  - Si ya hay una instancia "stylemap-pre" activa, no crea otra.
  - Ante "Out of capacity", errores internos de capacidad o TooManyRequests espera y reintenta; cualquier otro
    error se muestra y el script se detiene.
  Log: C:\StyleMap\secretos\oci-crear-vm.log. IP pública: C:\StyleMap\secretos\ip-publica.txt.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\oci-crear-vm.ps1
  powershell -ExecutionPolicy Bypass -File .\oci-crear-vm.ps1 -Ocpus 2 -MemoryGb 12 -MaxHours 72
#>
[CmdletBinding()]
param(
  [string]$CompartmentId,
  [int]$Ocpus = 1,
  [int]$MemoryGb = 6,
  [int]$BootVolumeGb = 50,
  [int]$IntervalSeconds = 180,
  [double]$MaxHours = 48,
  [string]$InstanceName = 'stylemap-pre',
  [string]$SshPublicKey = (Join-Path $HOME '.ssh\stylemap_oci.pub'),
  [string]$OciConfig = (Join-Path $HOME '.oci\config'),
  [string]$OutDir = 'C:\StyleMap\secretos'
)

$ErrorActionPreference = 'Stop'
$env:OCI_CLI_SUPPRESS_FILE_PERMISSIONS_WARNING = 'True'
$Shape = 'VM.Standard.A1.Flex'
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$LogFile = Join-Path $OutDir 'oci-crear-vm.log'
$IpFile = Join-Path $OutDir 'ip-publica.txt'
$Tmp = Join-Path ([IO.Path]::GetTempPath()) ('stylemap-oci-' + [Guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Force -Path $Tmp | Out-Null

function Write-Log([string]$Text) {
  $line = '{0}  {1}' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $Text
  Write-Host $line
  Add-Content -Path $LogFile -Value $line -Encoding UTF8
}

function Stop-WithError([string]$Text) {
  Write-Log "ERROR: $Text"
  exit 1
}

$OciExe = (Get-Command oci -ErrorAction SilentlyContinue).Source
if (-not $OciExe) { Stop-WithError 'No encuentro el OCI CLI (oci). Instálalo: winget install --id Oracle.OCI-CLI' }
if (-not (Test-Path $OciConfig)) { Stop-WithError "No existe $OciConfig. Crea la llave de API (guía, sección a.4b)." }
if (-not (Test-Path $SshPublicKey)) { Stop-WithError "No existe la llave SSH pública $SshPublicKey (guía, sección a.3)." }

# Ejecuta el OCI CLI y devuelve @{ Code; Out; Err }. Los JSON se pasan con file:// para evitar problemas de comillas.
function Invoke-Oci([string[]]$OciArgs) {
  $quoted = ($OciArgs | ForEach-Object { if ($_ -match '[\s"]') { '"' + ($_ -replace '"', '\"') + '"' } else { $_ } }) -join ' '
  $psi = New-Object System.Diagnostics.ProcessStartInfo
  if ($OciExe -match '\.(cmd|bat)$') {
    $psi.FileName = 'cmd.exe'
    $psi.Arguments = '/c "' + "`"$OciExe`" $quoted" + '"'
  } else {
    $psi.FileName = $OciExe
    $psi.Arguments = $quoted
  }
  $psi.UseShellExecute = $false
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardError = $true
  $psi.StandardOutputEncoding = [Text.Encoding]::UTF8
  $psi.StandardErrorEncoding = [Text.Encoding]::UTF8
  $p = [Diagnostics.Process]::Start($psi)
  $errTask = $p.StandardError.ReadToEndAsync()
  $out = $p.StandardOutput.ReadToEnd()
  $p.WaitForExit()
  return @{ Code = $p.ExitCode; Out = $out; Err = $errTask.Result }
}

# Igual que Invoke-Oci, pero se detiene si falla y devuelve el JSON ya convertido (o $null si no hay salida).
function Invoke-OciJson([string[]]$OciArgs) {
  $r = Invoke-Oci $OciArgs
  if ($r.Code -ne 0) { Stop-WithError ("oci {0} {1}`n{2}" -f $OciArgs[0], $OciArgs[1], $r.Err.Trim()) }
  if ([string]::IsNullOrWhiteSpace($r.Out)) { return $null }
  return ($r.Out | ConvertFrom-Json)
}

function Save-JsonFile([string]$Name, $Value) {
  $path = Join-Path $Tmp $Name
  $json = ConvertTo-Json -InputObject $Value -Depth 10 -Compress
  [IO.File]::WriteAllText($path, $json, (New-Object Text.UTF8Encoding($false)))
  return 'file://' + ($path -replace '\\', '/')
}

function Get-Data($Result) { if ($null -eq $Result) { return @() } else { return @($Result.data) } }

Write-Log "Inicio: $InstanceName, $Shape, $Ocpus OCPU, $MemoryGb GB, disco $BootVolumeGb GB, reintentos cada ~$IntervalSeconds s por $MaxHours h."

# --- Compartimento ------------------------------------------------------------------------------
if (-not $CompartmentId) {
  $inDefault = $false
  foreach ($line in Get-Content $OciConfig) {
    if ($line -match '^\s*\[(.+)\]\s*$') { $inDefault = ($Matches[1] -eq 'DEFAULT'); continue }
    if ($inDefault -and $line -match '^\s*tenancy\s*=\s*(\S+)') { $CompartmentId = $Matches[1] }
  }
  if (-not $CompartmentId) { Stop-WithError "No encontré 'tenancy' en el perfil DEFAULT de $OciConfig." }
}
Write-Log "Compartimento: $CompartmentId"

$auth = Invoke-Oci @('iam', 'region', 'list')
if ($auth.Code -ne 0) { Stop-WithError ("La autenticación con OCI falló. Revisa $OciConfig y la llave de API.`n" + $auth.Err.Trim()) }

# --- ¿Ya existe la instancia? -------------------------------------------------------------------
function Find-ActiveInstance {
  $list = Get-Data (Invoke-OciJson @('compute', 'instance', 'list', '--compartment-id', $CompartmentId, '--display-name', $InstanceName, '--all'))
  return @($list | Where-Object { $_.'lifecycle-state' -notin @('TERMINATED', 'TERMINATING') }) | Select-Object -First 1
}

function Save-PublicIp($InstanceId) {
  $vnics = Get-Data (Invoke-OciJson @('compute', 'instance', 'list-vnics', '--instance-id', $InstanceId))
  $ip = ($vnics | Where-Object { $_.'public-ip' } | Select-Object -First 1).'public-ip'
  if ($ip) {
    Set-Content -Path $IpFile -Value $ip -Encoding ASCII
    Write-Log "IP pública: $ip (guardada en $IpFile)"
  } else {
    Write-Log 'La instancia no tiene IP pública todavía. Revisa la consola de Oracle.'
  }
}

$existing = Find-ActiveInstance
if ($existing) {
  Write-Log ("Ya existe '$InstanceName' en estado {0}. No se crea otra." -f $existing.'lifecycle-state')
  Save-PublicIp $existing.id
  exit 0
}

# --- Dominio de disponibilidad e imagen ---------------------------------------------------------
$ads = @(Get-Data (Invoke-OciJson @('iam', 'availability-domain', 'list', '--compartment-id', $CompartmentId)) | ForEach-Object { $_.name })
if ($ads.Count -eq 0) { Stop-WithError 'No encontré dominios de disponibilidad en la región.' }
Write-Log ('Dominios de disponibilidad: ' + ($ads -join ', '))

$images = Get-Data (Invoke-OciJson @('compute', 'image', 'list', '--compartment-id', $CompartmentId,
    '--operating-system', 'Canonical Ubuntu', '--operating-system-version', '24.04', '--shape', $Shape,
    '--sort-by', 'TIMECREATED', '--sort-order', 'DESC', '--all'))
$image = $images | Where-Object { $_.'display-name' -match 'aarch64' -and $_.'display-name' -notmatch 'Minimal' } | Select-Object -First 1
if (-not $image) { Stop-WithError 'No encontré una imagen Canonical Ubuntu 24.04 aarch64 para VM.Standard.A1.Flex.' }
Write-Log ("Imagen: {0}" -f $image.'display-name')

# --- Red ----------------------------------------------------------------------------------------
$subnets = Get-Data (Invoke-OciJson @('network', 'subnet', 'list', '--compartment-id', $CompartmentId, '--lifecycle-state', 'AVAILABLE', '--all'))
$subnet = $subnets | Where-Object { -not $_.'prohibit-public-ip-on-vnic' } | Select-Object -First 1
if ($subnet) {
  Write-Log ("Uso la subred pública existente '{0}'. Verifica que su Security List permita TCP 80 y 443 (guía, a.5)." -f $subnet.'display-name')
} else {
  Write-Log 'No hay subred pública: creo la red stylemap-vcn.'
  $vcn = Get-Data (Invoke-OciJson @('network', 'vcn', 'list', '--compartment-id', $CompartmentId, '--display-name', 'stylemap-vcn', '--lifecycle-state', 'AVAILABLE')) | Select-Object -First 1
  if (-not $vcn) {
    $vcn = (Invoke-OciJson @('network', 'vcn', 'create', '--compartment-id', $CompartmentId, '--display-name', 'stylemap-vcn',
        '--cidr-blocks', (Save-JsonFile 'cidrs.json' @('10.0.0.0/16')), '--dns-label', 'stylemap', '--wait-for-state', 'AVAILABLE')).data
    Write-Log 'VCN stylemap-vcn creada.'
  }
  $igw = Get-Data (Invoke-OciJson @('network', 'internet-gateway', 'list', '--compartment-id', $CompartmentId, '--vcn-id', $vcn.id, '--display-name', 'stylemap-igw')) |
    Where-Object { $_.'lifecycle-state' -eq 'AVAILABLE' } | Select-Object -First 1
  if (-not $igw) {
    $igw = (Invoke-OciJson @('network', 'internet-gateway', 'create', '--compartment-id', $CompartmentId, '--vcn-id', $vcn.id,
        '--display-name', 'stylemap-igw', '--is-enabled', 'true', '--wait-for-state', 'AVAILABLE')).data
    Write-Log 'Internet gateway stylemap-igw creado.'
  }
  $routes = Save-JsonFile 'routes.json' @(@{ destination = '0.0.0.0/0'; destinationType = 'CIDR_BLOCK'; networkEntityId = $igw.id })
  Invoke-OciJson @('network', 'route-table', 'update', '--rt-id', $vcn.'default-route-table-id', '--route-rules', $routes, '--force') | Out-Null
  Write-Log 'Tabla de rutas: 0.0.0.0/0 → internet gateway.'
  $sl = Get-Data (Invoke-OciJson @('network', 'security-list', 'list', '--compartment-id', $CompartmentId, '--vcn-id', $vcn.id, '--display-name', 'stylemap-sl')) |
    Where-Object { $_.'lifecycle-state' -eq 'AVAILABLE' } | Select-Object -First 1
  if (-not $sl) {
    $ingress = @(22, 80, 443 | ForEach-Object {
        @{ source = '0.0.0.0/0'; protocol = '6'; isStateless = $false; tcpOptions = @{ destinationPortRange = @{ min = $_; max = $_ } } } })
    $egress = @(@{ destination = '0.0.0.0/0'; protocol = 'all'; isStateless = $false })
    $sl = (Invoke-OciJson @('network', 'security-list', 'create', '--compartment-id', $CompartmentId, '--vcn-id', $vcn.id,
        '--display-name', 'stylemap-sl', '--ingress-security-rules', (Save-JsonFile 'ingress.json' $ingress),
        '--egress-security-rules', (Save-JsonFile 'egress.json' $egress), '--wait-for-state', 'AVAILABLE')).data
    Write-Log 'Security list stylemap-sl creada (TCP 22, 80, 443).'
  }
  $subnet = (Invoke-OciJson @('network', 'subnet', 'create', '--compartment-id', $CompartmentId, '--vcn-id', $vcn.id,
      '--display-name', 'stylemap-subnet', '--cidr-block', '10.0.0.0/24', '--dns-label', 'publica',
      '--route-table-id', $vcn.'default-route-table-id', '--security-list-ids', (Save-JsonFile 'sls.json' @($sl.id)),
      '--prohibit-public-ip-on-vnic', 'false', '--wait-for-state', 'AVAILABLE')).data
  Write-Log 'Subred pública stylemap-subnet creada (10.0.0.0/24).'
}

# --- Lanzar con reintentos ----------------------------------------------------------------------
$shapeConfig = Save-JsonFile 'shape.json' @{ ocpus = $Ocpus; memoryInGBs = $MemoryGb }
$deadline = (Get-Date).AddHours($MaxHours)
$attempt = 0
$retryable = 'Out of (host )?capacity|OutOfCapacity|InternalError|TooManyRequests|"status": 429|"status": 500'

while ($true) {
  $attempt++
  foreach ($ad in $ads) {
    $existing = Find-ActiveInstance
    if ($existing) {
      Write-Log ("'$InstanceName' ya existe (estado {0})." -f $existing.'lifecycle-state')
      Save-PublicIp $existing.id
      exit 0
    }
    Write-Log "Intento $attempt en $ad..."
    $r = Invoke-Oci @('compute', 'instance', 'launch', '--compartment-id', $CompartmentId, '--availability-domain', $ad,
        '--display-name', $InstanceName, '--shape', $Shape, '--shape-config', $shapeConfig, '--image-id', $image.id,
        '--subnet-id', $subnet.id, '--assign-public-ip', 'true', '--boot-volume-size-in-gbs', "$BootVolumeGb",
        '--ssh-authorized-keys-file', $SshPublicKey, '--wait-for-state', 'RUNNING', '--max-wait-seconds', '1200')
    if ($r.Code -eq 0) {
      $inst = ($r.Out | ConvertFrom-Json).data
      Write-Log ("¡Instancia creada! {0} en estado {1}." -f $inst.id, $inst.'lifecycle-state')
      Save-PublicIp $inst.id
      Remove-Item -Recurse -Force $Tmp -ErrorAction SilentlyContinue
      exit 0
    }
    $err = $r.Err.Trim()
    if ($err -notmatch $retryable) { Stop-WithError "La creación falló con un error que no es de capacidad:`n$err" }
    $first = ($err -split "`n" | Where-Object { $_ -match 'message|Out of' } | Select-Object -First 1)
    if (-not $first) { $first = 'sin capacidad' }
    Write-Log ("Sin capacidad en ${ad}: " + $first.Trim())
  }
  if ((Get-Date) -ge $deadline) { Stop-WithError "Se cumplieron $MaxHours horas sin capacidad. Vuelve a ejecutar el script más tarde." }
  $wait = $IntervalSeconds + (Get-Random -Minimum 0 -Maximum ([Math]::Max(1, [int]($IntervalSeconds / 3))))
  Write-Log "Espero $wait s antes del siguiente intento."
  Start-Sleep -Seconds $wait
}
