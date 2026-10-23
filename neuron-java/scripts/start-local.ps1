[CmdletBinding()]
param(
    [int]$Port = 8080,
    [int]$HttpStubPort = 18181,
    [string]$DataRoot = "",
    [string]$FrontendUrl = "http://localhost:5173/",
    [switch]$NoHttpStub,
    [switch]$NoFrontendCheck,
    [switch]$SeedDemo,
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
                $statusCode = (& curl.exe -s -o NUL -w "%{http_code}" --max-time 3 $candidate 2>$null)
                if ($statusCode -ne "200") {
                    $frontResponse = Invoke-WebRequest -UseBasicParsing -DisableKeepAlive -Uri $candidate -TimeoutSec 3
                    if ($frontResponse.StatusCode -ne 200) { throw "HTTP $($frontResponse.StatusCode)" }
                }
                $frontend = @{ status = "PASS"; url = $FrontendUrl }
                break
            } catch {
                $frontend = @{
                    status = "NOT_PROVEN"
                    url = $FrontendUrl
                    message = "前端资源不可达；后端已启动，未自动启动未知前端进程。"
                }
            }
        }
    }

    $demoSeed = $null
    if ($SeedDemo) {
        $existingOrgs = Invoke-RestMethod -WebSession $session -Uri "$baseUrl/api/v1/organizations"
        $hasDemoOrg = @($existingOrgs.items | Where-Object { $_.organizationId -eq "org-software-rd" }).Count -gt 0
        if (-not $hasDemoOrg) {
            function Invoke-SeedPost([string]$Path, [string]$Key, [hashtable]$BodyObj) {
                $jsonBytes = [System.Text.Encoding]::UTF8.GetBytes(($BodyObj | ConvertTo-Json -Depth 8 -Compress))
                return Invoke-RestMethod -WebSession $session -Method Post -Uri "$baseUrl$Path" `
                    -Headers @{ "Idempotency-Key" = $Key } -ContentType "application/json; charset=utf-8" -Body $jsonBytes
            }
            $nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() + 1000
            Invoke-SeedPost "/api/v1/organizations" "seed-org-rd" @{
                organizationId = "org-software-rd"; displayName = "Software R&D Security Governance"; status = "ACTIVE"
            } | Out-Null
            Invoke-SeedPost "/api/v1/executors" "seed-exec-analyst" @{
                executorId = "executor-demo-analyst"; adapterType = "builtin-query"; protocolVersion = "1.0"
                governanceLevel = "GOVERNED"; capabilities = @(@{
                    capabilityId = "cap-code-read"; name = "read"; schemaVersion = "1.0"
                    operations = @("read"); minimumGovernance = "GOVERNED"
                })
            } | Out-Null
            Invoke-SeedPost "/api/v1/executors/executor-demo-analyst/health" "seed-health-analyst" @{
                status = "AVAILABLE"; observedAt = $nowMs
            } | Out-Null
            Invoke-SeedPost "/api/v1/organizations/org-software-rd/roles" "seed-role-analyst" @{
                organizationId = "org-software-rd"; roleId = "role-security-analyst"; name = "Security Analyst"
                description = "Analyze repository authentication module and audit side-effect boundaries"
                capabilityRequirements = @(@{
                    capabilityId = "cap-code-read"; schemaVersion = "1.0"
                    requiredOperations = @("read"); minimumGovernance = "GOVERNED"
                })
            } | Out-Null
            Invoke-SeedPost "/api/v1/organizations/org-software-rd/agent-profiles" "seed-profile-analyst" @{
                organizationId = "org-software-rd"; agentProfileId = "profile-security-analyst"
                roleId = "role-security-analyst"; displayName = "Auth Security Analyst"
            } | Out-Null
            Invoke-SeedPost "/api/v1/organizations/org-software-rd/executor-assignments" "seed-assign-analyst" @{
                organizationId = "org-software-rd"; assignmentId = "assignment-security-analyst"
                agentProfileId = "profile-security-analyst"; executorId = "executor-demo-analyst"; priority = 0
            } | Out-Null
            Invoke-SeedPost "/api/v1/organizations/org-software-rd/resource-spaces" "seed-space-auth" @{
                organizationId = "org-software-rd"; resourceSpaceId = "space-auth-repo"; connectorType = "file"
                rootLocator = "resource://auth-module"; readOnly = $true; writeAllowed = $false
                prohibitedRanges = @(); retentionPolicy = "audit-30d"
            } | Out-Null
            Invoke-SeedPost "/api/v1/organizations/org-software-rd/policies" "seed-policy-rd" @{
                organizationId = "org-software-rd"; policySetId = "policy-zero-trust-rd"; policyVersion = 1
                allowedOperations = @("read"); resourceSpaceIds = @("space-auth-repo")
            } | Out-Null
            Invoke-SeedPost "/api/v1/organizations/org-software-rd/policy-bindings" "seed-binding-rd" @{
                organizationId = "org-software-rd"; bindingId = "binding-security-analyst"
                policySetId = "policy-zero-trust-rd"; policyVersion = 1; agentProfileId = "profile-security-analyst"
            } | Out-Null
            Invoke-SeedPost "/api/v1/organizations/org-software-rd/missions" "seed-mission-login" @{
                missionId = "mission-login-audit"; organizationId = "org-software-rd"
                resourceSpaceId = "space-auth-repo"; policySetId = "policy-zero-trust-rd"; policyVersion = 1
                goal = "Audit login module exception handling, verify patch safety, and produce release evidence"
                artifactContract = @("application/json"); acceptanceConditions = @("All side effects governed", "Evidence digest verified")
            } | Out-Null
            Invoke-SeedPost "/api/v1/missions/mission-login-audit/plans" "seed-plan-pub" @{
                action = "PUBLISH"; planVersion = 1; source = "TEMPLATE"
                nodes = @(@{
                    nodeId = "node-analyze-login"; kind = "read"
                    description = "Inspect login error handling and generate patch verification report"; dependencies = @()
                })
            } | Out-Null
            Invoke-SeedPost "/api/v1/missions/mission-login-audit/plans" "seed-plan-confirm" @{
                action = "CONFIRM"; planVersion = 1
            } | Out-Null
            $createdRun = Invoke-SeedPost "/api/v1/missions/mission-login-audit/runs" "seed-run-start" @{
                planVersion = 1
            }
            $seedRunId = $createdRun.runId
            $digest = "sha256:" + ("a" * 64)
            Invoke-SeedPost "/api/v1/runs/$seedRunId/nodes/node-analyze-login/route" "seed-node-route" @{
                agentProfileId = "profile-security-analyst"; agentInstanceId = "instance-security-analyst-1"
                assignmentLeaseId = "lease-analyst-1"; policyLeaseId = "policy-lease-analyst-1"
                policyBindingId = "binding-security-analyst"; resourceSpaceId = "space-auth-repo"
                policySetId = "policy-zero-trust-rd"; resourceOperation = "read"
                actionDigest = $digest; leaseSeconds = 3600; budgetSeconds = 3600
            } | Out-Null
            Invoke-SeedPost "/api/v1/runs/$seedRunId/approvals" "seed-approval-1" @{
                decisionId = "decision-login-patch-write"; agentInstanceId = "instance-security-analyst-1"
                actionId = "action-login-patch-write"; actionDigest = $digest
                parameterSummary = "Apply exception handling patch to AuthController.java"; risk = "HIGH"
                delegationId = "delegation-analyst-1"; policySetId = "policy-zero-trust-rd"
                ruleId = "default-deny-write"; capability = "read"
                resourceSpaceId = "space-auth-repo"; ttlSeconds = 3600
            } | Out-Null
            Invoke-SeedPost "/api/v1/runs/$seedRunId/artifacts" "seed-artifact-1" @{
                artifactId = "artifact-login-audit-report"; producerAgentId = "instance-security-analyst-1"
                producerExecutorId = "executor-demo-analyst"; mediaType = "application/json"
                schemaVersion = "1.0"; locationRef = "resource://auth-module/login-audit-report.json"
                contentDigest = "sha256:" + ("b" * 64); size = 512
            } | Out-Null
            $demoSeed = @{ status = "SEEDED"; organizationId = "org-software-rd"; missionId = "mission-login-audit"; runId = $seedRunId; approvalId = "decision-login-patch-write"; artifactId = "artifact-login-audit-report" }
        } else {
            $demoSeed = @{ status = "ALREADY_PRESENT"; organizationId = "org-software-rd" }
        }
    }

    $record = @{ startedAt = [DateTime]::UtcNow.ToString("o"); dataRoot = $DataRoot; port = $Port; processes = $processes }
    $record | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $runtimeRoot "pids.json") -Encoding UTF8
    $resultPayload = @{
        status = "PASS"; code = "LOCAL_ALPHA_STARTED"; profile = $health.profile; port = $Port; dataRoot = $DataRoot
        databaseSchemaVersion = $health.databaseSchemaVersion; javaMajorVersion = $health.javaMajorVersion
        adapters = $handshake.adapters; frontend = $frontend; pids = $processes.pid
        toolchain = @{ javaPath = $java; javaPathOrder = $javaPathOrder; mavenJavaMajor = [int]$mvnJava.Groups[1].Value; node = $nodeVersionText; npm = $npmVersionText }
        stopCommand = ".\scripts\start-local.ps1 -Stop -DataRoot `"$DataRoot`""
    }
    if ($null -ne $demoSeed) { $resultPayload.demoSeed = $demoSeed }
    Write-Result $resultPayload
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
