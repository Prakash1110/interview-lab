[CmdletBinding()]
param(
    [switch]$SimulateGemini,
    [switch]$CheckProviderLimits,
    [ValidateRange(1,1000)][int]$Users=100,
    [ValidateRange(1,10)][int]$Workers=10,
    [ValidateRange(1,5000)][int]$PlanMs=1500,
    [ValidateRange(1,5000)][int]$FollowUpMs=1000,
    [ValidateRange(1,5000)][int]$FeedbackMs=2000,
    [string]$BackendJar,
    [string]$Project
)

$ErrorActionPreference='Stop'
# Windows PowerShell resolves $PSScriptRoot reliably after parameter binding.
if (!$Project) { $Project=Join-Path $PSScriptRoot '..\..' }
$root=(Resolve-Path -LiteralPath $Project).Path
$bin=Join-Path $root '.interview-lab\postgresql\bin'
$node=Join-Path $root '.interview-lab\node\node.exe'
$java=Join-Path $env:ProgramFiles 'Java\jdk-17\bin\java.exe'
$jar=if ($BackendJar) { (Resolve-Path -LiteralPath $BackendJar).Path } else { Join-Path $root 'backend\build\libs\interview-lab-0.1.0.jar' }
$client=Join-Path $PSScriptRoot 'load.mjs'
$prefix='load'
$expectedUsers=20
$expectedJobs=81
$expectedFollowUps=243
$provider='DEMO'
if ($CheckProviderLimits) {
    $overrides=@($PSBoundParameters.Keys | Where-Object { $_ -in 'Users','Workers','PlanMs','FollowUpMs','FeedbackMs' })
    if ($SimulateGemini -or $overrides.Count) {
        throw 'Use -CheckProviderLimits on its own. It sets the users, workers and delays.'
    }
    $SimulateGemini=$true
    $Users=2
    $Workers=10
    $PlanMs=1500
    $FollowUpMs=100
    $FeedbackMs=2000
}
if ($SimulateGemini) {
    $prefix="offline-gemini-${Users}u-${Workers}w"
    $client=Join-Path $PSScriptRoot 'timed.mjs'
    $expectedUsers=$Users
    $expectedJobs=$Users
    $expectedFollowUps=3*$Users
    $provider='IN_MEMORY_SIMULATION'
    # The throughput scenario expects every call to succeed. Only the offline simulator gets these overrides.
    $rpm=5*$Users
    $interactiveSlots=$Users
    $feedbackSlots=$Workers
    if ($CheckProviderLimits) {
        $prefix='provider-limits'
        $client=Join-Path $PSScriptRoot 'limits.mjs'
        $rpm=9
        $interactiveSlots=1
        $feedbackSlots=1
    }
} elseif ($PSBoundParameters.ContainsKey('Users') -or $PSBoundParameters.ContainsKey('Workers')) {
    throw 'Use -SimulateGemini to set user and worker counts'
}
foreach($item in @($jar,$node,$java,$client,(Join-Path $bin 'initdb.exe'),(Join-Path $bin 'pg_ctl.exe'))) {
    if (!(Test-Path -LiteralPath $item -PathType Leaf)) {throw "Missing $item"}
}
$jarHash=(Get-FileHash -LiteralPath $jar).Hash
$stamp=[guid]::NewGuid().ToString('N')
$base=(Resolve-Path -LiteralPath ([IO.Path]::GetTempPath())).Path
$dir=Join-Path $base "interview-load-$stamp"
if(Test-Path -LiteralPath $dir){throw 'Directory collision'}
[void][IO.Directory]::CreateDirectory($dir)
$pgdata=Join-Path $dir 'data'
$pg=$app=$null
function Invoke-CheckSql([string]$Sql){
    $result=& "$bin\psql.exe" -X -w -h 127.0.0.1 -p "$port" -U sampleuser -d postgres -v ON_ERROR_STOP=1 -Atq -c $Sql
    if($LASTEXITCODE -ne 0){throw 'Test query failed'}
    return $result
}

Push-Location -LiteralPath $dir
try {
    # Run in a separate PowerShell process. Never use the project's keys or database.
    $env:GEMINI_API_KEY=$null
    $env:OPENAI_API_KEY=$null
    foreach ($var in (Get-ChildItem Env:INTERVIEW_*)) {
        [Environment]::SetEnvironmentVariable($var.Name,$null,'Process')
    }
    $env:PGPASSWORD=[guid]::NewGuid().ToString('N')
    $tcp=[net.sockets.tcplistener]::new([net.ipaddress]::Loopback,0)
    $tcp.Start()
    $port=$tcp.LocalEndpoint.Port
    $tcp.Stop()
    $pw=Join-Path $dir 'temp.pw'
    [IO.File]::WriteAllText($pw,$env:PGPASSWORD+[Environment]::NewLine)
    try {
        & "$bin\initdb.exe" -D $pgdata -U sampleuser --auth=scram-sha-256 --encoding=UTF8 --locale=C "--pwfile=$pw" | Out-Null
        if($LASTEXITCODE -ne 0){throw 'Initialization failed'}
    } finally { [IO.File]::WriteAllText($pw,'') }

    $pg=Start-Process -FilePath "$bin\postgres.exe" -ArgumentList @('-D','data','-h','127.0.0.1','-p',"$port") -WindowStyle Hidden -WorkingDirectory $dir -PassThru -RedirectStandardOutput (Join-Path $dir 'pg.out') -RedirectStandardError (Join-Path $dir 'pg.err')
    for ($i=0;$i -lt 20;$i++){
        if ($pg.HasExited){throw 'Temporary server failed'}
        & "$bin\pg_isready.exe" -q -h 127.0.0.1 -p "$port" -U sampleuser -d postgres -t 1
        if(!$LASTEXITCODE){break}
        Start-Sleep -Milliseconds 500
    }
    if ((Invoke-CheckSql 'SELECT current_user') -ne 'sampleuser'){throw 'Unexpected instance'}
    $env:INTERVIEW_DB_USER='sampleuser'
    $env:INTERVIEW_DB_PASSWORD=$env:PGPASSWORD
    $env:INTERVIEW_DB_URL="jdbc:postgresql://127.0.0.1:$port/postgres"
    $log=Join-Path $dir 'app.log'
    $appArgs=@('-Xmx512m','-jar',('"'+$jar+'"'),'--server.address=127.0.0.1','--server.port=0','--interview.gemini.key=','--interview.openai.key=')
    if ($SimulateGemini) {
        # The simulation class exists only in this temporary, exploded copy.
        $jdk=Split-Path -Parent $java
        & "$jdk\jar.exe" xf $jar BOOT-INF/classes BOOT-INF/lib
        if ($LASTEXITCODE) {throw 'JAR extraction failed'}
        if ($Workers -gt 1 -and !(Select-String -LiteralPath 'BOOT-INF/classes/application.properties' -Quiet -Pattern '^interview\.evaluation\.workers=')) {
            throw 'This backend JAR predates parallel feedback. Rebuild it or use -Workers 1 for the original baseline.'
        }
        if ($CheckProviderLimits -and !(Test-Path -LiteralPath 'BOOT-INF/classes/com/example/interview/ProviderCapacity.class')) {
            throw 'Rebuild the backend JAR to check provider limits.'
        }
        $cp='BOOT-INF/classes;BOOT-INF/lib/*'
        & "$jdk\javac.exe" -proc:none -encoding UTF-8 -cp $cp -d BOOT-INF/classes (Join-Path $PSScriptRoot 'OfflineGemini.java')
        if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath 'BOOT-INF/classes/com/example/interview/OfflineGemini.class')) {
            throw 'Could not compile simulator'
        }
        [IO.File]::WriteAllText((Join-Path $dir 'test-cluster.marker'),$stamp)
        $appArgs=@('-Xmx512m',"-Dlab.users=$Users","-Dlab.planMs=$PlanMs","-Dlab.followUpMs=$FollowUpMs","-Dlab.feedbackMs=$FeedbackMs",
          '-cp',$cp,'com.example.interview.InterviewApplication',"--interview.evaluation.workers=$Workers",'--server.address=127.0.0.1','--server.port=0',
          "--interview.ai.gemini.requests-per-minute=$rpm","--interview.ai.gemini.interactive-concurrency=$interactiveSlots",
          "--interview.ai.gemini.feedback-concurrency=$feedbackSlots",'--interview.gemini.key=','--interview.openai.key=')
    }
    $app=Start-Process -FilePath $java -ArgumentList $appArgs -WorkingDirectory $dir -WindowStyle Hidden -PassThru -RedirectStandardOutput $log -RedirectStandardError (Join-Path $dir 'application.err')
    $appPort=$null
    # Allow slower local machines to finish class loading and database migrations before timing.
    for ($i=0;$i -lt 600 -and !$app.HasExited;$i++) {
        $start=Get-Content -LiteralPath $log -Raw -ErrorAction SilentlyContinue
        if($start -match 'Tomcat started on port (\d+)'){$appPort=[int]$Matches[1];break}
        Start-Sleep -Milliseconds 500
    }
    if ($app.HasExited) {throw "Isolated API exited during startup with code $($app.ExitCode)"}
    if ($pg.HasExited) {throw 'Test database exited during startup'}
    if (!$appPort) {throw 'Timed out waiting for the isolated API to start after five minutes'}
    if ($appPort -eq 8081) {throw 'Refusing to use the normal API port'}
    if ($SimulateGemini) {
        for ($i=0; $i -lt 450 -and !$app.HasExited; $i++) {
            if (Test-Path -LiteralPath 'sessions.ready') {break}
            Start-Sleep -Milliseconds 200
        }
        if ($app.HasExited -or !(Test-Path -LiteralPath 'sessions.ready') -or
                (Invoke-CheckSql 'SELECT count(*) FROM app_users') -ne $Users) {throw 'Simulator setup failed'}
    } elseif ((Invoke-CheckSql 'SELECT count(*) FROM app_users') -ne '0'){throw 'Expected empty test cluster'}
    $passwordForAudit=$env:PGPASSWORD
    $env:INTERVIEW_DB_PASSWORD=$null
    $env:PGPASSWORD=$null
    Write-Host "Isolated app on $appPort, PostgreSQL on $port."
    if ($SimulateGemini) {
        & $node $client $appPort $PlanMs $FollowUpMs $FeedbackMs $Users $Workers
    } else {
        & $node $client $appPort
    }
    if ($LASTEXITCODE -ne 0) {throw 'Load test failed'}
    $env:PGPASSWORD=$passwordForAudit
    $checks=Invoke-CheckSql @"
SELECT (SELECT COUNT(*) FROM app_users),
       (SELECT COUNT(*) FROM interviews),
       (SELECT COUNT(*) FROM evaluation_jobs),
       (SELECT COUNT(*) FROM evaluation_jobs WHERE attempts=1 AND state='COMPLETED'),
       (SELECT COUNT(*) FROM follow_up_jobs WHERE state='COMPLETED'),
       (SELECT COUNT(*) FROM follow_up_jobs);
"@
    $expected=@($expectedUsers,$expectedJobs,$expectedJobs,$expectedJobs,$expectedFollowUps,$expectedFollowUps) -join '|'
    if ($checks -ne $expected) {throw "Unexpected database counts $checks"}
    $app.Refresh()
    $sample=Get-Content -LiteralPath 'sample.json' -Raw | ConvertFrom-Json
    $results=[ordered]@{
        environment=[ordered]@{provider=$provider;storage='LOCAL';transport='DATABASE';postgres=(Invoke-CheckSql 'SHOW server_version');maxHeapMiB=512;logicalProcessors=[Environment]::ProcessorCount;jarSha256=$jarHash}
        verified=[ordered]@{users=$expectedUsers;interviews=$expectedJobs;scoredExactlyOnce=$expectedJobs;followUps=$expectedFollowUps}
        measurements=$sample
    }
    if ($SimulateGemini) {
        $results.environment.testLimits=[ordered]@{requestsPerMinute=$rpm;interactiveConcurrency=$interactiveSlots;feedbackConcurrency=$feedbackSlots}
    }
    $output=Join-Path $root 'backend\build\reports\load-test'
    [void][IO.Directory]::CreateDirectory($output)
    $file=Join-Path $output ("$prefix-"+[DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss')+'.json')
    [IO.File]::WriteAllText($file,($results|ConvertTo-Json -Depth 12),[Text.UTF8Encoding]::new($false))
    Write-Host "Checked $expectedJobs jobs and $expectedFollowUps follow-ups. Results saved to $file"
} finally {
    Pop-Location
    if ($SimulateGemini -and $app -and $app.HasExited -and (Test-Path -LiteralPath $log)) {
        Get-Content -LiteralPath $log | Select-String 'Caused by:|APPLICATION FAILED|^Parameter .*required' |
          Select-Object -First 4 | ForEach-Object {Write-Warning $_.Line}
    }
    if($app -and !$app.HasExited){$app.Kill();$app.WaitForExit()}
    if($pg -and !$pg.HasExited){
        & "$bin\pg_ctl.exe" -D $pgdata -m fast -w -t 15 stop |Out-Null
        [void]$pg.WaitForExit(3000)
    }
    $folder=Get-Item -LiteralPath $dir -Force
    if ($folder.FullName -ne (Join-Path $base "interview-load-$stamp") -or
        $folder.Parent.FullName.TrimEnd('\') -ne $base.TrimEnd('\') -or
        ($folder.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
        (Test-Path -LiteralPath (Join-Path $pgdata 'postmaster.pid')) -or
        @(Get-ChildItem -LiteralPath $dir -Recurse -Force -Attributes ReparsePoint).Count) {
        throw "Unexpected temporary directory or active server, keeping $dir"
    }
    Remove-Item -LiteralPath $folder.FullName -Recurse -Force
    Write-Host 'Stopped both test processes and removed the test cluster.'
}
