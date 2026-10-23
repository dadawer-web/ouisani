[CmdletBinding()]
param(
    [int]$Port = 8080,
    [int]$HttpStubPort = 18181,
    [string]$DataRoot = "",
    [string]$FrontendUrl = "http://localhost:5173/",
    [switch]$NoHttpStub,
    [switch]$NoFrontendCheck,
    [switch]$Stop
)

$ErrorActionPreference = "Stop"
$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$UiRoot = (Resolve-Path (Join-Path $ProjectRoot "..\neuron-workflow-ui")).Path
$JarPath = Join-Path $ProjectRoot "target\aios.jar"

function Write-Result([hashtable]$Value) {
    $Value | ConvertTo-Json -Depth 8
}

function Fail-Startup([string]$Code, [string]$Message, [string]$Remediation, [int]$ExitCode = 1) {
    Write-Result @{ status = "BLOCKED"; code = $Code; message = $Message; remediation = $Remediation }
    exit $ExitCode
}

function Get-FirstCommand([string]$Name) {
    $command = Get-Command $Name -All -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandType -eq "Application" } |
        Select-Object -First 1
    if ($null -eq $command) { return $null }
    return $command.Source
}

function Invoke-ToolOutput([string]$Exe, [string[]]$ToolArgs) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        return (& $Exe @ToolArgs 2>&1 | Out-String)
    } finally {
        $ErrorActionPreference = $prev
    }
}

function Get-Version([string]$Text, [string]$Label) {
    $match = [regex]::Match($Text, '(?m)(?:version\s+"?|v)?(\d+)\.(\d+)(?:\.(\d+))?')
    if (-not $match.Success) { Fail-Startup "${Label}_VERSION_UNPARSEABLE" "无法解析 $Label 版本" "请修复 PATH 中的 $Label 后重试。" }
    return [pscustomobject]@{ major = [int]$match.Groups[1].Value; minor = [int]$match.Groups[2].Value; patch = [int]$match.Groups[3].Value }
}

function Test-SupportedNode($Version) {
    return (($Version.major -eq 20 -and $Version.minor -ge 19) -or
        ($Version.major -eq 22 -and $Version.minor -ge 13) -or $Version.major -ge 24)
}

function Test-PortFree([int]$CandidatePort) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $task = $client.ConnectAsync("127.0.0.1", $CandidatePort)
        if (-not $task.Wait(250)) { return $true }
        return -not $client.Connected
    } catch {
        return $true
    } finally {
        $client.Dispose()
    }
}

function New-LocalSecret {
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return ([System.BitConverter]::ToString($bytes) -replace "-", "").ToLowerInvariant()
}

function Stop-TrackedProcesses([string]$Root) {
    $pidFile = Join-Path $Root ".neuron-local\pids.json"
    if (-not (Test-Path -LiteralPath $pidFile)) {
        Write-Result @{ status = "NOT_FOUND"; code = "LOCAL_PID_FILE_NOT_FOUND"; dataRoot = $Root }
        return
    }
    $tracked = Get-Content -LiteralPath $pidFile -Raw | ConvertFrom-Json
    $stopped = @()
    foreach ($entry in @($tracked.processes)) {
        $trackedPid = [int]$entry.pid
        if ($trackedPid -le 0) { continue }
        $process = Get-Process -Id $trackedPid -ErrorAction SilentlyContinue
        if ($null -ne $process) {
            Stop-Process -Id $trackedPid
            $stopped += $trackedPid
        }
    }
    Write-Result @{ status = "PASS"; code = "LOCAL_PROCESSES_STOPPED"; stoppedPids = @($stopped); dataRoot = $Root }
}

if ([string]::IsNullOrWhiteSpace($DataRoot)) {
    $localAppData = if ($env:LOCALAPPDATA) { $env:LOCALAPPDATA } else { $env:TEMP }
    $DataRoot = Join-Path $localAppData "Neuron\data"
}
$DataRoot = [IO.Path]::GetFullPath($DataRoot)

if ($Stop) {
    Stop-TrackedProcesses $DataRoot
    exit 0
}

if ($Port -lt 1024 -or $Port -gt 65535) { Fail-Startup "INVALID_PORT" "端口必须在 1024-65535 之间" "使用 -Port 指定未占用的本地端口。" }
if (-not $NoHttpStub -and ($HttpStubPort -lt 1024 -or $HttpStubPort -gt 65535)) {
    Fail-Startup "INVALID_HTTP_STUB_PORT" "HTTP stub 端口无效" "使用 -HttpStubPort 指定 1024-65535 之间的端口。"
}
if (-not (Test-PortFree $Port)) { Fail-Startup "PORT_IN_USE" "后端端口已被占用: $Port" "停止对应的本项目进程或使用 -Port 指定其他端口；不要删除未知进程。" }
if (-not $NoHttpStub -and -not (Test-PortFree $HttpStubPort)) {
    Fail-Startup "HTTP_STUB_PORT_IN_USE" "HTTP stub 端口已被占用: $HttpStubPort" "停止对应的本地 stub 或使用 -HttpStubPort 指定其他端口。"
}

$java = Get-FirstCommand "java"
$mvn = Get-FirstCommand "mvn"
$node = Get-FirstCommand "node"
$npm = Get-FirstCommand "npm"
$javaPathOrder = @(Get-Command java -All -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandType -eq "Application" } | ForEach-Object { $_.Source })
if ($java) {
    $initialJavaText = Invoke-ToolOutput $java @("-version")
    $initialJavaMatch = [regex]::Match($initialJavaText, '(?m)(?:version\s+"?|v)?(\d+)\.')
    if (-not $initialJavaMatch.Success -or [int]$initialJavaMatch.Groups[1].Value -ne 21) {
        $candidates = @($javaPathOrder) + @("D:\JDKS\bin\java.exe")
        if ($env:JAVA_HOME) { $candidates = @((Join-Path $env:JAVA_HOME "bin\java.exe")) + $candidates }
        foreach ($candidateJava in ($candidates | Select-Object -Unique)) {
            if ($candidateJava -and (Test-Path -LiteralPath $candidateJava)) {
                $candText = Invoke-ToolOutput $candidateJava @("-version")
                $candMatch = [regex]::Match($candText, '(?m)(?:version\s+"?|v)?(\d+)\.')
                if ($candMatch.Success -and [int]$candMatch.Groups[1].Value -eq 21) {
                    $javaBinDir = Split-Path -Parent $candidateJava
                    $env:JAVA_HOME = Split-Path -Parent $javaBinDir
                    $env:Path = "$javaBinDir;$env:Path"
                    $java = Get-FirstCommand "java"
                    $javaPathOrder = @(Get-Command java -All -ErrorAction SilentlyContinue |
                        Where-Object { $_.CommandType -eq "Application" } | ForEach-Object { $_.Source })
                    break
                }
            }
        }
    }
}
if (-not $java) { Fail-Startup "JAVA_NOT_FOUND" "PATH 中没有 java" "将 Java 21 的 bin 目录置于 PATH 首位后重试。" }
if (-not $mvn) { Fail-Startup "MAVEN_NOT_FOUND" "PATH 中没有 Maven" "安装 Maven 3.9+ 或将其加入 PATH。" }
if (-not $node -or -not $npm) { Fail-Startup "NODE_TOOLCHAIN_NOT_FOUND" "PATH 中缺少 node 或 npm" "将受支持 Node 20.19+、22.13+ 或 24+ 的目录置于 PATH 首位。" }

$javaVersionText = Invoke-ToolOutput $java @("-version")
$javaVersion = Get-Version $javaVersionText "Java"
if ($javaVersion.major -ne 21) { Fail-Startup "JAVA_VERSION_UNSUPPORTED" "直接 java 不是 Java 21: $($javaVersion.major).$($javaVersion.minor)" "调整 PATH，使 where.exe java 的首项为 Java 21。" }
$mvnVersionText = Invoke-ToolOutput $mvn @("-version")
$mvnJava = [regex]::Match($mvnVersionText, "Java version:\s*([0-9]+)")
if (-not $mvnJava.Success -or [int]$mvnJava.Groups[1].Value -ne 21) {
    Fail-Startup "MAVEN_JVM_UNSUPPORTED" "Maven 未使用 Java 21" "设置当前进程的 JAVA_HOME/PATH 到 Java 21 后重试；不要修改全局环境。"
}
$nodeVersionText = (Invoke-ToolOutput $node @("--version")).Trim()
$nodeVersion = Get-Version $nodeVersionText "Node"
if (-not (Test-SupportedNode $nodeVersion)) {
    Fail-Startup "NODE_VERSION_UNSUPPORTED" "Node 不满足 lockfile engine: $nodeVersionText" "使用 Node 20.19+、22.13+ 或 24+；禁止 --force、--ignore-engines 或降级依赖。"
}
$npmVersionText = (Invoke-ToolOutput $npm @("--version")).Trim()
$npmVersion = Get-Version $npmVersionText "npm"
if ($npmVersion.major -lt 10) { Fail-Startup "NPM_VERSION_UNSUPPORTED" "npm 低于 10: $npmVersionText" "使用与 lockfile 匹配的 npm 10+。" }

if (-not (Test-Path -LiteralPath $JarPath)) {
    Fail-Startup "JAR_NOT_BUILT" "找不到 $JarPath" "在 neuron-java 执行 mvn -DskipTests package 后重试。"
}
if (-not $NoFrontendCheck -and -not (Test-Path -LiteralPath (Join-Path $UiRoot "dist\index.html"))) {
    Fail-Startup "FRONTEND_NOT_BUILT" "找不到前端 dist/index.html" "在 neuron-workflow-ui 执行 npm run build 后重试，或使用 -NoFrontendCheck。"
}

$runtimeRoot = Join-Path $DataRoot ".neuron-local"
New-Item -ItemType Directory -Force -Path $runtimeRoot | Out-Null
$stdoutPath = Join-Path $runtimeRoot "server.stdout.log"
$stderrPath = Join-Path $runtimeRoot "server.stderr.log"
$stubStdoutPath = Join-Path $runtimeRoot "http-stub.stdout.log"
$stubStderrPath = Join-Path $runtimeRoot "http-stub.stderr.log"
$secret = if ($NoHttpStub) { $null } else { New-LocalSecret }
$processes = @()
$envKeys = @("AIOS_HTTP_STUB_SECRET", "AIOS_HTTP_STUB_PORT", "AIOS_HTTP_STUB_EXECUTOR_ID", "AIOS_HTTP_STUB_NODE_ID",
    "AIOS_LOCAL_HTTP_ADAPTER_ENDPOINT", "AIOS_LOCAL_HTTP_ADAPTER_SECRET_REF", "AIOS_LOCAL_HTTP_ADAPTER_NODE_ID")
$oldEnv = @{}
foreach ($key in $envKeys) { $oldEnv[$key] = [Environment]::GetEnvironmentVariable($key, "Process") }

try {
    if (-not $NoHttpStub) {
        $env:AIOS_HTTP_STUB_SECRET = $secret
        $env:AIOS_HTTP_STUB_PORT = "$HttpStubPort"
        $env:AIOS_HTTP_STUB_EXECUTOR_ID = "executor-local-http"
        $env:AIOS_HTTP_STUB_NODE_ID = "node-local-http"
        $env:AIOS_LOCAL_HTTP_ADAPTER_ENDPOINT = "http://127.0.0.1:$HttpStubPort/"
        $env:AIOS_LOCAL_HTTP_ADAPTER_SECRET_REF = "AIOS_HTTP_STUB_SECRET"
        $env:AIOS_LOCAL_HTTP_ADAPTER_NODE_ID = "node-local-http"
        $stub = Start-Process -FilePath $node -ArgumentList @("scripts/local-http-adapter-stub.mjs") -WorkingDirectory $ProjectRoot `
            -RedirectStandardOutput $stubStdoutPath -RedirectStandardError $stubStderrPath -WindowStyle Hidden -PassThru
        $processes += @{ name = "http-stub"; pid = $stub.Id }
    }

    $javaArgs = @(
        "-jar", $JarPath,
        "--profile=local",
        "--port=$Port",
        "--bind-address=127.0.0.1",
        "--data-root=$DataRoot"
    )
    if (-not $NoHttpStub) {
        $javaArgs += "--local-http-adapter-endpoint=http://127.0.0.1:$HttpStubPort/"
        $javaArgs += "--local-http-adapter-secret-ref=AIOS_HTTP_STUB_SECRET"
        $javaArgs += "--local-http-adapter-node-id=node-local-http"
    }
    $server = Start-Process -FilePath $java -ArgumentList $javaArgs -WorkingDirectory $ProjectRoot `
        -RedirectStandardOutput $stdoutPath -RedirectStandardError $stderrPath -WindowStyle Hidden -PassThru
    $processes += @{ name = "server"; pid = $server.Id }

    $baseUrl = "http://127.0.0.1:$Port"
    $session = New-Object Microsoft.PowerShell.Commands.WebRequestSession
    $health = $null
    $handshake = $null
    for ($attempt = 1; $attempt -le 60; $attempt++) {
        Start-Sleep -Milliseconds 500
        if ($server.HasExited) { Fail-Startup "SERVER_EXITED" "后端在健康检查前退出" "查看 $stderrPath 和 $stdoutPath；数据目录未删除。" }
        try {
            Invoke-WebRequest -UseBasicParsing -WebSession $session -Method Post -Uri "$baseUrl/api/auth/session" | Out-Null
            $health = Invoke-RestMethod -WebSession $session -Uri "$baseUrl/api/health"
            $handshake = Invoke-RestMethod -WebSession $session -Uri "$baseUrl/api/v1/system/adapter-handshake"
            break
        } catch {
            if ($attempt -eq 60) { Fail-Startup "HEALTHCHECK_TIMEOUT" "后端健康/Adapter handshake 超时" "查看 $stderrPath 和 $stdoutPath；确认端口与数据目录可写。" }
        }
    }
    if ($null -eq $health -or $health.status -ne "ok") { Fail-Startup "HEALTHCHECK_FAILED" "后端健康检查失败" "查看启动日志并修复配置后重试。" }
    $adapterCount = @($handshake.adapters.PSObject.Properties).Count
    $expectedAdapters = if ($NoHttpStub) { 1 } else { 2 }
    if ($adapterCount -ne $expectedAdapters) {
        Fail-Startup "ADAPTER_HANDSHAKE_FAILED" "期望 $expectedAdapters 个 Adapter，实际 $adapterCount" "确认 Builtin 组合与本地 HTTP stub 均使用同一 profile/data root。"
    }
    $frontend = @{ status = "NOT_CHECKED"; url = $FrontendUrl }
    if (-not $NoFrontendCheck) {
        $frontCandidates = @($FrontendUrl)
        if ($FrontendUrl -notmatch "localhost") { $frontCandidates += "http://localhost:5173/" }
        $viteBin = Join-Path $UiRoot "node_modules\vite\bin\vite.js"
        if ((Test-PortFree 5173) -and (Test-Path -LiteralPath $viteBin)) {
            $frontStdoutPath = Join-Path $runtimeRoot "frontend.stdout.log"
            $frontStderrPath = Join-Path $runtimeRoot "frontend.stderr.log"
            $frontProc = Start-Process -FilePath $node -ArgumentList @($viteBin, "preview", "--host", "127.0.0.1", "--port", "5173", "--strictPort") -WorkingDirectory $UiRoot `
                -RedirectStandardOutput $frontStdoutPath -RedirectStandardError $frontStderrPath -WindowStyle Hidden -PassThru
            $processes += @{ name = "frontend"; pid = $frontProc.Id }
            for ($fAttempt = 1; $fAttempt -le 20; $fAttempt++) {
                Start-Sleep -Milliseconds 250
                if (-not (Test-PortFree 5173)) { break }
            }
        }
        foreach ($candidate in (@("http://127.0.0.1:5173/") + $frontCandidates | Select-Object -Unique)) {
            try {
                $frontResponse = Invoke-WebRequest -UseBasicParsing -DisableKeepAlive -Uri $candidate -TimeoutSec 5
                if ($frontResponse.StatusCode -ne 200) { throw "HTTP $($frontResponse.StatusCode)" }
                $frontend.status = "PASS"
                $frontend.url = $FrontendUrl
                $frontend.Remove("message")
                break
            } catch {
                $frontend.status = "NOT_PROVEN"
                $frontend.message = "前端资源不可达；后端已启动，未自动启动未知前端进程。"
            }
        }
    }

    $record = @{ startedAt = [DateTime]::UtcNow.ToString("o"); dataRoot = $DataRoot; port = $Port; processes = $processes }
    $record | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $runtimeRoot "pids.json") -Encoding UTF8
    Write-Result @{
        status = "PASS"; code = "LOCAL_ALPHA_STARTED"; profile = $health.profile; port = $Port; dataRoot = $DataRoot
        databaseSchemaVersion = $health.databaseSchemaVersion; javaMajorVersion = $health.javaMajorVersion
        adapters = $handshake.adapters; frontend = $frontend; pids = $processes.pid
        toolchain = @{ javaPath = $java; javaPathOrder = $javaPathOrder; mavenJavaMajor = [int]$mvnJava.Groups[1].Value; node = $nodeVersionText; npm = $npmVersionText }
        stopCommand = ".\scripts\start-local.ps1 -Stop -DataRoot `"$DataRoot`""
    }
} catch {
    foreach ($entry in $processes) {
        $process = Get-Process -Id ([int]$entry.pid) -ErrorAction SilentlyContinue
        if ($null -ne $process) { Stop-Process -Id $process.Id }
    }
    if ($_.Exception.Message -notmatch 'BLOCKED') {
        Write-Result @{ status = "BLOCKED"; code = "LOCAL_STARTUP_EXCEPTION"; message = $_.Exception.Message; remediation = "查看运行数据根下的 server/http-stub 日志；脚本未删除任何数据。" }
        exit 1
    }
    throw
} finally {
    foreach ($key in $envKeys) {
        if ($null -eq $oldEnv[$key]) { Remove-Item "Env:$key" -ErrorAction SilentlyContinue }
        else { Set-Item "Env:$key" $oldEnv[$key] }
    }
}
