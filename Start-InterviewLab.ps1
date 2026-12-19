[CmdletBinding()]
param(
    [string]$PostgresBin = $env:INTERVIEW_POSTGRES_BIN,
    [ValidateRange(1024, 65535)][int]$PostgresPort = 5434,
    [ValidateRange(1024, 65535)][int]$BackendPort = 8081,
    [ValidateRange(1024, 65535)][int]$FrontendPort = 3000,
    [switch]$Gemini
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
if ($PSVersionTable.PSEdition -eq 'Desktop') {
    # A launcher started by PowerShell 7 can inherit an incompatible security module.
    $securityManifest = Join-Path $PSHOME 'Modules\Microsoft.PowerShell.Security\Microsoft.PowerShell.Security.psd1'
    Import-Module -Name $securityManifest -ErrorAction Stop
}
$backendDir = Join-Path $PSScriptRoot 'backend'
$frontendDir = Join-Path $PSScriptRoot 'frontend'
$localDir = Join-Path $PSScriptRoot '.interview-lab'
$dataDir = Join-Path $localDir 'data'
$logDir = Join-Path $localDir 'logs'
$dbName = 'interview_lab'
$dbUser = 'interview'
$frontendUrl = "http://127.0.0.1:$FrontendPort"
$backendUrl = "http://127.0.0.1:$BackendPort"
$privateEnv = @{ GEMINI_API_KEY = $null; OPENAI_API_KEY = $null; INTERVIEW_DB_PASSWORD = $null; PGPASSWORD = $null; INTERVIEW_JWT_SIGNING_KEY = $null }

function Assert-PortAvailable([int]$Port, [string]$Service) {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, $Port)
    try {
        $listener.Start()
    } catch {
        throw "$Service needs port $Port. Close the process using it or specify a different port."
    } finally {
        $listener.Stop()
    }
}

function Find-Executable([string[]]$Candidates, [string]$Command) {
    foreach ($candidate in $Candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate -PathType Leaf)) {
            return (Get-Item -LiteralPath $candidate).FullName
        }
    }
    $installed = Get-Command $Command -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($installed) { return $installed.Source }
}

function Set-ProcessVariable([string]$Name, $Value) {
    if ($null -eq $Value) {
        Remove-Item -LiteralPath "Env:$Name" -ErrorAction SilentlyContinue
    } else {
        [Environment]::SetEnvironmentVariable($Name, $Value, 'Process')
    }
}

function Get-InterviewSigningKey {
    if ($env:INTERVIEW_JWT_SIGNING_KEY) { return $env:INTERVIEW_JWT_SIGNING_KEY }

    $path = Join-Path $localDir 'jwt-signing-key.dpapi'
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        $bytes = New-Object byte[] 32
        $random = [Security.Cryptography.RandomNumberGenerator]::Create()
        try {
            $random.GetBytes($bytes)
            $secret = ConvertTo-SecureString ([Convert]::ToBase64String($bytes)) -AsPlainText -Force
            try {
                [IO.File]::WriteAllText($path, (ConvertFrom-SecureString $secret))
            } finally {
                $secret.Dispose()
            }
        } finally {
            $random.Dispose()
            [Array]::Clear($bytes, 0, $bytes.Length)
        }
    }
    $saved = ConvertTo-SecureString ([IO.File]::ReadAllText($path))
    try {
        return [Net.NetworkCredential]::new('', $saved).Password
    } finally {
        $saved.Dispose()
    }
}

function Start-LoggedProcess {
    param([string]$Program, [string[]]$Arguments, [string]$Directory, [string]$Name, [hashtable]$Environment)
    $previous = @{}
    try {
        foreach ($key in $Environment.Keys) {
            $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
            Set-ProcessVariable $key $Environment[$key]
        }
        $processOptions = @{
            FilePath = $Program
            ArgumentList = $Arguments
            WorkingDirectory = $Directory
            PassThru = $true
            WindowStyle = 'Hidden'
            RedirectStandardOutput = Join-Path $logDir "$Name.out.log"
            RedirectStandardError = Join-Path $logDir "$Name.err.log"
        }
        $process = Start-Process @processOptions
        # Keep the process handle open so Windows PowerShell can read the exit code after WaitForExit.
        [void]$process.Handle
        return $process
    } finally {
        foreach ($key in $previous.Keys) {
            Set-ProcessVariable $key $previous[$key]
        }
    }
}

function Wait-ForService {
    param([Diagnostics.Process]$Process, [string]$Name, [scriptblock]$Ready)
    $elapsed = [Diagnostics.Stopwatch]::StartNew()
    do {
        if ($Process.HasExited) { throw "$Name exited during startup. See $logDir." }
        if (& $Ready) { return }
        Start-Sleep -Milliseconds 350
    } while ($elapsed.Elapsed.TotalSeconds -lt 90)
    throw "$Name did not become ready. See $logDir."
}

function Test-HttpReady([string]$Url) {
    try {
        (Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 3).StatusCode -eq 200
    } catch {
        $false
    }
}

function Stop-OwnedProcess([Diagnostics.Process]$Process) {
    if (-not $Process -or $Process.HasExited) { return }
    try {
        if ($PSVersionTable.PSEdition -eq 'Core') {
            $Process.Kill($true)
        } else {
            & taskkill.exe /PID $Process.Id /T /F 2>$null | Out-Null
        }
    } catch {
        Write-Verbose "Could not stop the entire process tree for $($Process.Id)."
    }
    if (-not $Process.WaitForExit(3000)) {
        try {
            $Process.Kill()
            [void]$Process.WaitForExit(5000)
        } catch {
            Write-Warning "Could not stop Interview Lab process $($Process.Id)."
        }
    }
}

$ports = @($PostgresPort, $BackendPort, $FrontendPort)
if (@($ports | Select-Object -Unique).Count -ne 3) {
    throw 'PostgreSQL, backend, and frontend must use different ports.'
}
Assert-PortAvailable $PostgresPort 'PostgreSQL'
Assert-PortAvailable $BackendPort 'Spring Boot'
Assert-PortAvailable $FrontendPort 'Next.js'

if (-not $PostgresBin) {
    $postgresExe = Find-Executable @(
        (Join-Path $localDir 'postgresql\bin\postgres.exe'),
        (Join-Path $env:ProgramFiles 'PostgreSQL\17\bin\postgres.exe')
    ) 'postgres.exe'
    if ($postgresExe) { $PostgresBin = Split-Path -Parent $postgresExe }
}
if (-not $PostgresBin) {
    throw 'PostgreSQL 17 binaries are required. Install PostgreSQL or pass -PostgresBin with the path to its bin directory.'
}
$PostgresBin = (Get-Item -LiteralPath $PostgresBin).FullName
foreach ($program in @('postgres', 'initdb', 'pg_isready', 'pg_ctl', 'psql', 'createdb')) {
    if (-not (Test-Path -LiteralPath (Join-Path $PostgresBin "$program.exe") -PathType Leaf)) {
        throw "Could not find $program.exe under $PostgresBin."
    }
}

$customJava = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' }
$java = Find-Executable @((Join-Path $env:ProgramFiles 'Java\jdk-17\bin\java.exe'), $customJava) 'java.exe'
if (-not $java -or ((& $java --version 2>$null | Select-Object -First 1) -notmatch '^(openjdk|java) (17|1[89]|[2-9]\d)(\.|\s|$)')) {
    throw 'JDK 17 or later is required. Point JAVA_HOME to your JDK.'
}
$node = Find-Executable @((Join-Path $localDir 'node\node.exe'), (Join-Path $env:ProgramFiles 'nodejs\node.exe')) 'node.exe'
if (-not $node -or ([version]((& $node --version).TrimStart('v')) -lt [version]'20.9')) {
    throw 'Node.js 20.9 or later is required to start Next.js.'
}
$nextCli = 'node_modules/next/dist/bin/next'
if (-not (Test-Path -LiteralPath (Join-Path $frontendDir $nextCli) -PathType Leaf)) {
    throw 'Frontend dependencies are missing. Run pnpm install --frozen-lockfile once in frontend.'
}

$promptedGeminiKey = $null
if ($Gemini -and [string]::IsNullOrWhiteSpace($env:GEMINI_API_KEY)) {
    $secureGeminiKey = Read-Host 'Gemini API key' -AsSecureString
    if (-not $secureGeminiKey -or $secureGeminiKey.Length -eq 0) {
        throw 'Enter a Gemini API key to start in Gemini mode.'
    }
    try {
        $promptedGeminiKey = [Net.NetworkCredential]::new('', $secureGeminiKey).Password
    } finally {
        $secureGeminiKey.Dispose()
    }
    if ([string]::IsNullOrWhiteSpace($promptedGeminiKey)) {
        throw 'Enter a Gemini API key to start in Gemini mode.'
    }
}

[void](New-Item -ItemType Directory -Path $logDir -Force)
$lock = $build = $postgres = $backend = $frontend = $null
$pgCtl = Join-Path $PostgresBin 'pg_ctl.exe'
$pgIsReady = Join-Path $PostgresBin 'pg_isready.exe'

try {
    $lock = [IO.File]::Open((Join-Path $localDir 'launcher.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
    $jarRelative = 'build/libs/interview-lab-0.1.0.jar'
    $jar = Get-Item -LiteralPath (Join-Path $backendDir $jarRelative) -ErrorAction SilentlyContinue
    $buildInputs = @('src', 'build.gradle', 'settings.gradle') | ForEach-Object { Join-Path $backendDir $_ }
    if (-not $jar -or (Get-ChildItem -LiteralPath $buildInputs -Recurse -File | Where-Object LastWriteTimeUtc -GT $jar.LastWriteTimeUtc | Select-Object -First 1)) {
        Write-Host 'Building the Spring Boot backend.'
        $gradleEnv = $privateEnv.Clone()
        $gradleEnv.JAVA_HOME = Split-Path -Parent (Split-Path -Parent $java)
        $build = Start-LoggedProcess -Program $env:ComSpec -Arguments @('/d', '/c', 'gradlew.bat --console=plain --no-problems-report bootJar') -Directory $backendDir -Name 'build' -Environment $gradleEnv
        $build.WaitForExit()
        if ($build.ExitCode -ne 0) { throw "Gradle could not build Interview Lab. See $logDir." }
    }

    $passwordPath = Join-Path $localDir 'postgres-password.dpapi'
    $clusterVersion = Join-Path $dataDir 'PG_VERSION'
    if (-not (Test-Path -LiteralPath $passwordPath -PathType Leaf)) {
        if (Test-Path -LiteralPath $clusterVersion) { throw 'The local PostgreSQL data exists, but its saved credentials are missing.' }
        $newPassword = [Guid]::NewGuid().ToString('N') + [Guid]::NewGuid().ToString('N')
        $secure = ConvertTo-SecureString $newPassword -AsPlainText -Force
        [IO.File]::WriteAllText($passwordPath, (ConvertFrom-SecureString $secure))
    }
    $password = [Net.NetworkCredential]::new('', (ConvertTo-SecureString ([IO.File]::ReadAllText($passwordPath)))).Password
    if (-not (Test-Path -LiteralPath $clusterVersion -PathType Leaf)) {
        Write-Host 'Initializing the local PostgreSQL database.'
        $passwordTemp = [IO.Path]::GetTempFileName()
        try {
            [IO.File]::WriteAllText($passwordTemp, $password + [Environment]::NewLine)
            & (Join-Path $PostgresBin 'initdb.exe') -D $dataDir -U $dbUser --auth=scram-sha-256 --encoding=UTF8 --locale=C "--pwfile=$passwordTemp"
            if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL could not initialize its local data directory.' }
        } finally {
            Remove-Item -LiteralPath $passwordTemp -Force
        }
    }

    Write-Host "Starting PostgreSQL on port $PostgresPort."
    $postgres = Start-LoggedProcess -Program (Join-Path $PostgresBin 'postgres.exe') -Arguments @('-D', 'data', '-h', '127.0.0.1', '-p', "$PostgresPort") -Directory $localDir -Name 'postgres' -Environment $privateEnv
    Wait-ForService -Process $postgres -Name 'PostgreSQL' -Ready {
        & $pgIsReady -q -h 127.0.0.1 -p $PostgresPort -U $dbUser -d postgres -t 1
        $LASTEXITCODE -eq 0
    }

    $previousPgPassword = [Environment]::GetEnvironmentVariable('PGPASSWORD', 'Process')
    try {
        [Environment]::SetEnvironmentVariable('PGPASSWORD', $password, 'Process')
        $connection = @('-h', '127.0.0.1', '-p', "$PostgresPort", '-U', $dbUser, '-w')
        $exists = & (Join-Path $PostgresBin 'psql.exe') @connection -X -d postgres -Atc "SELECT 1 FROM pg_database WHERE datname = '$dbName'"
        if ($LASTEXITCODE -ne 0) { throw 'Could not connect to the local PostgreSQL instance.' }
        if ($exists -ne '1') {
            & (Join-Path $PostgresBin 'createdb.exe') @connection $dbName
            if ($LASTEXITCODE -ne 0) { throw 'Could not create the Interview Lab database.' }
        }
    } finally {
        Set-ProcessVariable 'PGPASSWORD' $previousPgPassword
    }

    Write-Host "Starting Spring Boot on port $BackendPort."
    $backendEnv = @{
        INTERVIEW_PORT = "$BackendPort"
        INTERVIEW_DB_URL = "jdbc:postgresql://127.0.0.1:$PostgresPort/$dbName"
        INTERVIEW_DB_USER = $dbUser
        INTERVIEW_DB_PASSWORD = $password
        INTERVIEW_JWT_SIGNING_KEY = Get-InterviewSigningKey
    }
    if ($promptedGeminiKey) { $backendEnv.GEMINI_API_KEY = $promptedGeminiKey }
    $backend = Start-LoggedProcess -Program $java -Arguments @('-jar', $jarRelative) -Directory $backendDir -Name 'backend' -Environment $backendEnv
    Wait-ForService -Process $backend -Name 'Spring Boot' -Ready { Test-HttpReady "$backendUrl/api/status" }

    Write-Host "Starting Next.js on port $FrontendPort."
    $frontendEnv = $privateEnv.Clone()
    $frontendEnv.INTERVIEW_BACKEND_URL = $backendUrl
    $frontend = Start-LoggedProcess -Program $node -Arguments @($nextCli, 'dev', '--hostname', '127.0.0.1', '--port', "$FrontendPort") -Directory $frontendDir -Name 'frontend' -Environment $frontendEnv
    Wait-ForService -Process $frontend -Name 'Next.js' -Ready {
        (Test-HttpReady "$frontendUrl/api/status") -and (Test-HttpReady "$frontendUrl/")
    }

    Write-Host "Interview Lab is ready at $frontendUrl"
    Write-Host "Press Ctrl+C in this window to stop the app. Logs are in $logDir."
    while (-not ($postgres.HasExited -or $backend.HasExited -or $frontend.HasExited)) {
        Start-Sleep -Seconds 1
    }
    throw "An Interview Lab process exited. See $logDir."
} finally {
    try {
        Stop-OwnedProcess $frontend
        Stop-OwnedProcess $backend
        Stop-OwnedProcess $build
        if ($postgres -and -not $postgres.HasExited) {
            & $pgCtl -D $dataDir -m fast -w -t 15 stop
        }
    } finally {
        if ($lock) { $lock.Dispose() }
    }
}
