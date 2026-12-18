#Requires -Version 7.4
[CmdletBinding()]
param(
    [ValidateSet('Start', 'Stop', 'Status', 'CopyPassword', 'Restart', 'Workers')]
    [string]$Action = 'Status',
    [string]$ApiRoot = "$PSScriptRoot/..",
    [string]$WebRoot = "$PSScriptRoot/..",
    [string]$OcrRoot = "$PSScriptRoot/..",
    [string]$AgentRoot = "$PSScriptRoot/..",
    [switch]$Llm,
    [switch]$NoWorkers
)
$ErrorActionPreference = 'Stop'
if (-not $IsWindows) { throw 'Local OCR requires Windows.' }
$homeDir = [IO.Path]::GetFullPath("$PSScriptRoot/../data/local")
$state = "$homeDir/stack"
$mysql = "$homeDir/mysql-8.4.8-winx64/bin"
$port = 18027
$dbPort = 13327
$storagePort = 19027
$url = "http://127.0.0.1:$port"
$storageUrl = "http://127.0.0.1:$storagePort"
$tenant = 'local-investigation'
$credentialPath = "$state/credentials.clixml"
$null = New-Item -ItemType Directory -Force -Path $state

function Get-LocalSecrets {
    if (-not (Test-Path -LiteralPath $credentialPath)) {
        if ($Action -ne 'Start' -or (Test-Path -LiteralPath "$state/db")) {
            throw 'Missing local credentials. Do not reuse an existing database with new credentials.'
        }
        $protected = @{}
        foreach ($name in 'root','database','object','worker','admin','reviewer') {
            $value = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
            $protected[$name] = ConvertTo-SecureString $value -AsPlainText -Force
        }
        $protected | Export-Clixml -LiteralPath $credentialPath -NoClobber
    }
    $values = @{}
    foreach ($entry in (Import-Clixml -LiteralPath $credentialPath).GetEnumerator()) {
        $values[$entry.Key] = [Net.NetworkCredential]::new('', $entry.Value).Password
    }
    return $values
}

function Get-OwnedService([string]$Name) {
    $file = "$state/$Name.json"
    if (-not (Test-Path -LiteralPath $file)) { return }
    $record = Get-Content -Raw -LiteralPath $file | ConvertFrom-Json
    $process = Get-Process -Id $record.id -ErrorAction SilentlyContinue
    if ($process -and $process.StartTime.ToFileTimeUtc().ToString() -eq $record.started) {
        return $process
    }
}

function Start-LocalService($Name, $Executable, $Arguments, $Variables, $Directory = $state) {
    $running = Get-OwnedService $Name
    if ($running) { throw "$Name already running ($($running.Id))" }
    $settings = [Diagnostics.ProcessStartInfo]::new($Executable)
    $settings.WorkingDirectory = $Directory
    $settings.UseShellExecute = $false
    $settings.CreateNoWindow = $true
    foreach ($argument in $Arguments) { $settings.ArgumentList.Add($argument) }
    # Workers never inherit unrelated provider, database or admin credentials.
    $settings.Environment.Clear()
    foreach ($key in 'SystemRoot','WINDIR','PATH','TEMP','TMP','USERPROFILE','LOCALAPPDATA','APPDATA','ProgramData','SystemDrive','ComSpec','PATHEXT') {
        $settings.Environment[$key] = [Environment]::GetEnvironmentVariable($key)
    }
    foreach ($item in $Variables.GetEnumerator()) { $settings.Environment[$item.Key] = $item.Value }
    $child = [Diagnostics.Process]::Start($settings)
    @{ id = $child.Id; started = $child.StartTime.ToFileTimeUtc().ToString() } |
        ConvertTo-Json | Set-Content -LiteralPath "$state/$Name.json"
    return $child
}

function Wait-LocalService($Process, $Probe, $Name) {
    foreach ($attempt in 1..100) {
        if ($Process.HasExited) { throw "$Name stopped with exit code $($Process.ExitCode)" }
        try { if (& $Probe) { return } } catch { }
        Start-Sleep -Milliseconds 600
    }
    throw "$Name readiness timeout"
}

function Invoke-LocalSql([string]$Sql) {
    $old = $env:MYSQL_PWD
    try {
        $env:MYSQL_PWD = $keys.root
        $Sql | & "$mysql/mysql.exe" --no-defaults --protocol=tcp -h 127.0.0.1 -P $dbPort -u root --default-character-set=utf8mb4 -N -B
        if ($LASTEXITCODE) { throw "MySQL operation failed ($LASTEXITCODE)" }
    } finally { $env:MYSQL_PWD = $old }
}

function Start-LocalDatabase {
    $dataDir = "$state/db"
    $new = -not (Test-Path -LiteralPath $dataDir)
    if ($new) {
        $null = New-Item -ItemType File -Path "$state/bootstrap" -Force
        & "$mysql/mysqld.exe" --no-defaults --initialize-insecure "--datadir=$dataDir" "--log-error=$state/init.log"
        if ($LASTEXITCODE) { throw 'Database initialization failed' }
    }
    # Keep TCP disabled until the local root password is set.
    if (Test-Path -LiteralPath "$state/bootstrap") {
        $channel = "ProofFlow-$([guid]::NewGuid().ToString('N'))"
        $setup = Start-LocalService mysql "$mysql/mysqld.exe" @(
            '--no-defaults', "--datadir=$dataDir", '--skip-networking', '--mysqlx=OFF',
            '--shared-memory', "--shared-memory-base-name=$channel", "--log-error=$state/mysql.log"
        ) @{}
        $connection = @('--no-defaults','--protocol=MEMORY',"--shared-memory-base-name=$channel",'-u','root','--skip-password')
        try {
            Wait-LocalService $setup {
                & "$mysql/mysqladmin.exe" @connection ping 2>$null | Out-Null
                return $LASTEXITCODE -eq 0
            } bootstrap
            "ALTER USER 'root'@'localhost' IDENTIFIED BY '$($keys.root)'; SHUTDOWN;" | & "$mysql/mysql.exe" @connection
            if ($LASTEXITCODE -or -not $setup.WaitForExit(20000)) { throw 'MySQL credential setup failed' }
            Write-Host (Resolve-Path -LiteralPath "$state/bootstrap").Path
            Rename-Item -LiteralPath "$state/bootstrap" -NewName 'initialized'
        } finally {
            if (-not $setup.HasExited) { $setup.Kill() }
        }
    }
    $db = Start-LocalService mysql "$mysql/mysqld.exe" @(
        '--no-defaults', "--datadir=$dataDir", "--port=$dbPort", '--bind-address=127.0.0.1',
        '--mysqlx=OFF', '--local-infile=OFF', "--log-error=$state/mysql.log"
    ) @{}
    Wait-LocalService $db {
        $tcp = [Net.Sockets.TcpClient]::new('127.0.0.1', $dbPort)
        $tcp.Dispose()
        return $true
    } mysql
    Invoke-LocalSql "CREATE DATABASE IF NOT EXISTS proof_flow CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
        CREATE USER IF NOT EXISTS 'proof_app'@'localhost' IDENTIFIED BY '$($keys.database)';
        GRANT SELECT,INSERT,UPDATE,DELETE ON proof_flow.* TO 'proof_app'@'localhost';
        CREATE TABLE IF NOT EXISTS proof_flow.local_migrations (name VARCHAR(190) PRIMARY KEY, digest CHAR(64) NOT NULL);"
    $migrations = Get-ChildItem -LiteralPath "$ApiRoot/infra/mysql/migrations" -Filter 'V*.sql' | Sort-Object Name
    if ($migrations.Count -lt 10) { throw 'Need V001-V010 for investigation progress.' }
    foreach ($file in $migrations) {
        $name = $file.Name
        if ($name -notmatch '^V[0-9]+__[a-z0-9_]+\.sql$') { throw 'Unexpected migration file' }
        $sql = (Get-Content -Raw -LiteralPath $file.FullName).Replace("`r`n", "`n")
        $digest = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($sql)))
        $previous = Invoke-LocalSql "SELECT digest FROM proof_flow.local_migrations WHERE name='$name';"
        if ($previous -eq $digest) { continue }
        if ($previous) { throw "Already applied migration changed: $name" }
        Invoke-LocalSql "USE proof_flow;`n$sql`nINSERT INTO local_migrations VALUES('$name','$digest');"
        Write-Host "Applied $name"
    }
}

function Start-Storage {
    $minio = Start-LocalService minio "$homeDir/bin/minio.exe" @(
        'server', "$state/objects", '--address', "127.0.0.1:$storagePort"
    ) @{ MINIO_ROOT_USER='proof-local'; MINIO_ROOT_PASSWORD=$keys.object; MINIO_BROWSER='off' }
    Wait-LocalService $minio {
        (Invoke-WebRequest "$storageUrl/minio/health/ready" -TimeoutSec 2).StatusCode -eq 200
    } minio
}

function Start-Api {
    $web = (Resolve-Path -LiteralPath "$WebRoot/apps/frontend/dist").Path
    $jar = (Resolve-Path -LiteralPath "$ApiRoot/apps/business-api/target/business-api-0.1.0-SNAPSHOT.jar").Path
    $location = [uri]::new($web + [IO.Path]::DirectorySeparatorChar).AbsoluteUri
    $java = Start-LocalService api "$env:JAVA_HOME/bin/java.exe" @(
        '-jar', $jar, '--server.address=127.0.0.1', "--server.port=$port",
        "--spring.web.resources.static-locations=$location", "--logging.file.name=$state/api.log"
    ) @{
        PROOFFLOW_CASES_REPOSITORY='mysql'
        PROOFFLOW_CASES_MYSQL_URL="jdbc:mysql://127.0.0.1:$dbPort/proof_flow"
        PROOFFLOW_CASES_MYSQL_USER='proof_app'
        PROOFFLOW_CASES_MYSQL_PASSWORD=$keys.database
        PROOFFLOW_EVIDENCE_PERSISTENCE='true'
        PROOFFLOW_EVIDENCE_MINIO_ENDPOINT=$storageUrl
        PROOFFLOW_EVIDENCE_MINIO_ACCESS_KEY='proof-local'
        PROOFFLOW_EVIDENCE_MINIO_SECRET_KEY=$keys.object
        PROOFFLOW_WORKER_TENANT=$tenant
        PROOFFLOW_WORKER_TOKEN=$keys.worker
        PROOFFLOW_STAFF_ENABLED='true'
        PROOFFLOW_STAFF_ADMIN_TOKEN=$keys.admin
    }
    Wait-LocalService $java { (Invoke-RestMethod "$url/api/v1/health" -TimeoutSec 2).status -eq 'ok' } api
    $headers = @{ Authorization="Bearer $($keys.admin)" }
    $accounts = Invoke-RestMethod "$url/api/v1/admin/staff" -Headers $headers
    if (-not ($accounts | Where-Object username -eq 'reviewer')) {
        $body = @{username='reviewer'; password=$keys.reviewer; tenantId=$tenant; actorId='local-reviewer'} | ConvertTo-Json
        $null = Invoke-RestMethod "$url/api/v1/admin/staff" -Headers $headers -ContentType application/json -Method Post -Body $body
    }
    if ((Invoke-WebRequest "$url/").Content -notmatch 'id="app"') { throw 'Web entry point missing' }
}

function Start-Workers {
    $envs = @{ PROOFFLOW_WORKER_TOKEN=$keys.worker; PROOFFLOW_BUSINESS_URL=$url; PYTHONUTF8='1' }
    $agent = (Resolve-Path -LiteralPath "$AgentRoot/apps/agent-service").Path
    $ocr = (Resolve-Path -LiteralPath "$OcrRoot/apps/agent-service").Path
    $workerArgs = @('-m','proofflow_agent.runtime.worker')
    $agentEnv = $envs.Clone()
    $agentEnv.PROOFFLOW_CHECKPOINT_DIR = "$state/checkpoints"
    if ($Llm) {
        $workerArgs += '--llm'
        $agentEnv.PROOFFLOW_LLM_API_KEY = $env:PROOFFLOW_LLM_API_KEY
        $agentEnv.PROOFFLOW_LLM_MODEL = 'deepseek-flash'
    }
    $null = Start-LocalService agent "$agent/.venv/Scripts/python.exe" $workerArgs $agentEnv $agent
    $null = Start-LocalService ocr "$ocr/.venv/Scripts/python.exe" @('-m','proofflow_agent.ocr') $envs $ocr
    Start-Sleep -Seconds 3
    if (-not (Get-OwnedService agent) -or -not (Get-OwnedService ocr)) { throw 'Worker startup failed' }
}

$services = 'ocr','agent','api','minio','mysql'
function Stop-LocalStack {
    foreach ($name in $services) {
        $child = Get-OwnedService $name
        if (-not $child) { continue }
        if ($name -eq 'mysql') {
            Invoke-LocalSql 'SHUTDOWN;'
        } else {
            $child.Kill($true)
        }
        if (-not $child.WaitForExit(20000)) { throw "$name did not stop" }
    }
}

function Test-LocalInputs {
    if ($NoWorkers -and ($Llm -or $Action -eq 'Workers')) { throw 'Conflicting worker flags' }
    if ($Llm -and -not $env:PROOFFLOW_LLM_API_KEY) { throw 'Set PROOFFLOW_LLM_API_KEY to enable DeepSeek.' }
    $files = @()
    if ($Action -ne 'Workers') {
        $files += @(
            "$mysql/mysqladmin.exe", "$mysql/mysqld.exe", "$mysql/mysql.exe", "$homeDir/bin/minio.exe", "$env:JAVA_HOME/bin/java.exe",
            "$WebRoot/apps/frontend/dist/index.html", "$ApiRoot/apps/business-api/target/business-api-0.1.0-SNAPSHOT.jar",
            "$ApiRoot/infra/mysql/migrations/V010__investigation_progress.sql"
        )
    } else {
        foreach ($name in 'api','mysql','minio') {
            if (-not (Get-OwnedService $name)) { throw "Start the local stack before Workers ($name missing)" }
        }
    }
    if (-not $NoWorkers) {
        $files += @(
            "$AgentRoot/apps/agent-service/.venv/Scripts/python.exe", "$OcrRoot/apps/agent-service/.venv/Scripts/python.exe",
            "$AgentRoot/apps/agent-service/proofflow_agent/runtime/worker.py", "$OcrRoot/apps/agent-service/proofflow_agent/ocr.py"
        )
    }
    foreach ($file in $files) {
        if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing $file (see docs/local-stack.md)" }
    }
    if ($Action -ne 'Restart') {
        foreach ($name in $services) {
            if ($Action -eq 'Workers' -and $name -notin 'agent','ocr') { continue }
            if (Get-OwnedService $name) { throw "$name already running" }
        }
    }
}

if ($Action -eq 'Status') {
    foreach ($name in $services) {
        $process = Get-OwnedService $name
        [pscustomobject]@{ Service=$name; Running=[bool]$process; Id=$process.Id }
    }
    return
}
if ($Action -in 'Start','Restart','Workers') { Test-LocalInputs }
$keys = Get-LocalSecrets
if ($Action -eq 'CopyPassword') {
    Set-Clipboard -Value $keys.reviewer
    Write-Host 'Local reviewer password copied. Clear clipboard after login.'
    return
}
if ($Action -in 'Stop','Restart') { Stop-LocalStack }
if ($Action -eq 'Stop') { return }
if ($Action -ne 'Workers') {
    foreach ($number in $port,$dbPort,$storagePort) {
        $probe = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,$number)
        try { $probe.Start() } finally { $probe.Stop() }
    }
    Start-LocalDatabase
    Start-Storage
    Start-Api
}
if (-not $NoWorkers) { Start-Workers }
Write-Host "ProofFlow $url (reviewer)"
