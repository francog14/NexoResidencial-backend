[CmdletBinding()]
param(
    [ValidateSet('Start','Stop','Database')][string]$Action = 'Start',
    [string]$MySQL = 'C:\Program Files\MySQL\MySQL Server 8.0\bin',
    [string]$Frontend = (Join-Path $PSScriptRoot '..\NexoResidencial-frontend')
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$state = Join-Path $root '.nexo-demo'
$data = Join-Path $state 'mysql'
$keys = Join-Path $state 'local.json'
$port = 33317
$server = Join-Path $MySQL 'mysqld.exe'
$client = Join-Path $MySQL 'mysqladmin.exe'
$pidFile = Join-Path $state 'backend.pid'
$jar = Join-Path $root 'target\nexoresidencial-backend-0.0.1-SNAPSHOT.jar'

function Test-NexoPort([int]$Number) {
    $socket = [System.Net.Sockets.TcpClient]::new()
    try {
        $socket.Connect('127.0.0.1',$Number)
        return $socket.Connected
    } catch { return $false } finally { $socket.Dispose() }
}
if (-not (Test-Path -LiteralPath $server)) { throw 'Indica la ruta de MySQL 8 con -MySQL.' }
if ($Action -eq 'Stop') {
    if (Test-Path -LiteralPath $pidFile) {
        $app = Get-CimInstance Win32_Process -Filter ("ProcessId = " + [int](Get-Content -LiteralPath $pidFile))
        if ($app -and $app.Name -eq 'java.exe' -and $app.CommandLine.Contains($jar)) {
            Stop-Process -Id $app.ProcessId
        }
    }
    if ((Test-Path -LiteralPath $keys) -and (Test-NexoPort $port)) {
        $creds = Get-Content -Raw -LiteralPath $keys | ConvertFrom-Json
        $env:MYSQL_PWD = $creds.root
        try { & $client --no-defaults --protocol=tcp --host=127.0.0.1 --port=$port --user=root shutdown }
        finally { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
    }
    return
}

if (-not (Test-Path -LiteralPath $keys)) {
    if ((Test-Path -LiteralPath $data) -or (Test-NexoPort $port)) { throw 'El directorio de datos o el puerto 33317 ya están en uso.' }
    New-Item -ItemType Directory -Path $state -Force | Out-Null
    $credentials = @{ root = [guid]::NewGuid().ToString('N'); app = [guid]::NewGuid().ToString('N') }
    $credentials | ConvertTo-Json | Set-Content -LiteralPath $keys -Encoding ascii
}
$creds = Get-Content -Raw -LiteralPath $keys | ConvertFrom-Json
$init = Join-Path $state 'init.sql'
if (-not (Test-Path -LiteralPath $data)) {
    & $server --no-defaults --initialize-insecure "--datadir=$data" --console
    if ($LASTEXITCODE -ne 0) { throw 'No se pudo inicializar el MySQL de demostración.' }
    @(
        "ALTER USER 'root'@'localhost' IDENTIFIED BY '$($creds.root)';"
        "CREATE DATABASE nexo_demo CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
        "CREATE USER 'nexo_demo'@'127.0.0.1' IDENTIFIED BY '$($creds.app)';"
        "GRANT ALL PRIVILEGES ON nexo_demo.* TO 'nexo_demo'@'127.0.0.1';"
    ) | Set-Content -LiteralPath $init -Encoding ascii
}
if (-not (Test-NexoPort $port)) {
    $options = @('--no-defaults','--bind-address=127.0.0.1',"--port=$port",'--mysqlx=OFF','--local-infile=OFF',
        ('--datadir="{0}"' -f $data),('--log-error="{0}"' -f (Join-Path $state 'mysqld.log')))
    if (Test-Path -LiteralPath $init) { $options += ('--init-file="{0}"' -f $init) }
    $mysqlProc = Start-Process -FilePath $server -ArgumentList $options -WindowStyle Hidden -PassThru
    for ($i=0; $i -lt 45 -and -not (Test-NexoPort $port) -and -not $mysqlProc.HasExited; $i++) { Start-Sleep -Seconds 1 }
    if (-not (Test-NexoPort $port)) { throw 'Revisa .nexo-demo\mysqld.log.' }
    if (Test-Path -LiteralPath $init) { Remove-Item -LiteralPath $init }
}
Write-Output 'MySQL de demostración en 127.0.0.1:33317'
if ($Action -eq 'Database') { return }
if (Test-NexoPort 8080) { throw 'El puerto 8080 ya está en uso. Si es la demo, usa -Action Stop antes de reiniciar.' }
if (-not (Test-Path -LiteralPath $jar)) { throw 'Ejecuta .\mvnw.cmd package antes de iniciar.' }
$env:DB_URL = "jdbc:mysql://127.0.0.1:$port/nexo_demo?connectionTimeZone=America/Santiago&allowPublicKeyRetrieval=true&sslMode=DISABLED"
$env:DB_USER = 'nexo_demo'
$env:DB_PASSWORD = $creds.app
$env:SPRING_PROFILES_ACTIVE = 'demo'
$env:BIND_ADDRESS = '127.0.0.1'
$env:PORT = '8080'
$env:NEXO_URL = 'http://localhost:8080'
$env:NEXO_DEMO_PASSWORD = 'ParqueDemo!2026'
$env:MAIL_FROM = ''
$browser = Get-ChildItem -Path (Join-Path $Frontend 'dist') -Filter index.html -Recurse -ErrorAction SilentlyContinue |
    Where-Object { $_.Directory.Name -eq 'browser' } | Select-Object -First 1
if ($browser) { $env:SPRING_WEB_RESOURCES_STATIC_LOCATIONS = [uri]::new($browser.Directory.FullName+'\').AbsoluteUri }
$app = Start-Process -FilePath 'java.exe' -ArgumentList @('-jar',('"{0}"' -f $jar)) -WindowStyle Hidden -PassThru -WorkingDirectory $root -RedirectStandardOutput (Join-Path $state 'app.log') -RedirectStandardError (Join-Path $state 'err.log')
$app.Id | Set-Content -LiteralPath $pidFile
for ($i=0; $i -lt 75 -and -not $app.HasExited; $i++) {
    try {
        $status = Invoke-RestMethod -Uri 'http://127.0.0.1:8080/api/v1/salud' -TimeoutSec 2
        if ($status.estado -eq 'ok') { Write-Output 'NexoResidencial disponible en http://localhost:8080'; return }
    } catch { Start-Sleep -Seconds 1 }
}
throw 'Revisa .nexo-demo\app.log y .nexo-demo\err.log.'
