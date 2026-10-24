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
    "AIOS_LOCAL_HTTP_ADAPTER_ENDPOINT", "AIOS_LOCAL_HTTP_ADAPTER_SECRET_REF", "AIOS_LOCAL_HTTP_ADAPTER_NODE_ID", "AIOS_DATA_ROOT")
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
        $env:AIOS_DATA_ROOT = $DataRoot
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
        $frontCandidates = @("http://127.0.0.1:5173/", $FrontendUrl)
        if ($FrontendUrl -notmatch "localhost") { $frontCandidates += "http://localhost:5173/" }
        $viteBin = Join-Path $UiRoot "node_modules\vite\bin\vite.js"
        if ((Test-PortFree 5173) -and (Test-Path -LiteralPath $viteBin)) {
            $frontProc = Start-Process -FilePath $node -ArgumentList @("node_modules/vite/bin/vite.js", "preview", "--host", "127.0.0.1", "--port", "5173", "--strictPort") -WorkingDirectory $UiRoot `
                -WindowStyle Hidden -PassThru
            $processes += @{ name = "frontend"; pid = $frontProc.Id }
        }
        for ($fAttempt = 1; $fAttempt -le 20; $fAttempt++) {
            if (-not (Test-PortFree 5173)) {
                $frontend = @{ status = "PASS"; url = $FrontendUrl }
                break
            }
            Start-Sleep -Milliseconds 300
        }
        if ($frontend["status"] -ne "PASS") {
            $frontend = @{
                status = "NOT_PROVEN"
                url = $FrontendUrl
                message = "前端资源不可达；后端已启动，未自动启动未知前端进程。"
            }
        }
    }

    $demoSeed = $null
    if ($SeedDemo) {
        $existingOrgs = Invoke-RestMethod -WebSession $session -Uri "$baseUrl/api/v1/organizations"
        $hasDemoOrg = @($existingOrgs.items | Where-Object { $_.organizationId -eq "org-enterprise-governance" }).Count -gt 0
        if (-not $hasDemoOrg) {
            function Invoke-SeedPost([string]$Path, [string]$Key, [hashtable]$BodyObj, [hashtable]$ExtraHeaders = @{}) {
                $headers = @{ "Idempotency-Key" = $Key }
                foreach ($k in $ExtraHeaders.Keys) { $headers[$k] = $ExtraHeaders[$k] }
                $jsonBytes = [System.Text.Encoding]::UTF8.GetBytes(($BodyObj | ConvertTo-Json -Depth 8 -Compress))
                try {
                    return Invoke-RestMethod -WebSession $session -Method Post -Uri "$baseUrl$Path" `
                        -Headers $headers -ContentType "application/json; charset=utf-8" -Body $jsonBytes -TimeoutSec 90
                } catch {
                    $errBody = ""
                    if ($_.Exception.Response) {
                        $stream = $_.Exception.Response.GetResponseStream()
                        if ($stream) { $errBody = (New-Object IO.StreamReader($stream)).ReadToEnd() }
                    }
                    throw "SeedPost failed at ${Path}: $($_.Exception.Message) $errBody"
                }
            }

            $workspaceDir = Join-Path $DataRoot "workspaces\space-enterprise-workspace"
            foreach ($sub in @("docs", "ops", "src", "reports")) {
                New-Item -ItemType Directory -Force -Path (Join-Path $workspaceDir $sub) | Out-Null
            }
            $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
            [IO.File]::WriteAllText((Join-Path $workspaceDir "docs\ai-governance-compliance-2026.md"), @"
# 2026 企业级多智能体与数据合规审计底稿 (AI Governance & Data Inventory)

## 1. 监管合规要求摘要
- **条款 A-01 (高风险副作用门禁)**：任何涉及生产配置变更、外部文件写入、财务或客户数据导出的智能体动作，必须具备可验证的根委派 (Root Delegation) 与一次性人工审批 (ALLOW_ONCE)，严禁永久免审 (ALLOW_ALWAYS)。
- **条款 B-04 (跨境与敏感数据隔离)**：包含客户 PII 标识的数据集严禁挂载至只读边界之外的未受控执行器。
- **条款 C-09 (加密证据链留存)**：所有智能体交付产物必须记录真实文件字节长度与 SHA-256 内容摘要，缺失物理核验一律标记为 EVIDENCE_GAP。

## 2. 近期巡检发现的异常项
1. **营销分析部门**：发现 2 个外部脚本智能体在未绑定 PolicySet 的情况下直接写入共享目录 `exports/customer_segment.csv`。
2. **供应链协同节点**：委派租约 (DelegationLease) TTL 设置为 72 小时，超出企业安全基线规定的 1 小时上限。
"@, $utf8NoBom)

            [IO.File]::WriteAllText((Join-Path $workspaceDir "ops\cluster-incident-telemetry.log"), @"
[2026-10-24T13:02:11.104Z] [WARN] [gateway-ingress-02] upstream latency spike detected: route=/api/v1/orders p99=4890ms (baseline=142ms)
[2026-10-24T13:02:14.512Z] [ERROR] [order-service-pod-07] HikariPool-1 - Connection is not available, request timed out after 3000ms (active=60/60, waiting=148)
[2026-10-24T13:02:15.890Z] [WARN] [inventory-rpc-client] retry storm triggered: attempt=3/3 target=inventory-db-replica-02 cause=SocketTimeoutException
[2026-10-24T13:02:18.004Z] [CRITICAL] [circuit-breaker-coordinator] Payment & Order pipeline entering degraded state; awaiting SRE governed remediation runbook.
"@, $utf8NoBom)

            [IO.File]::WriteAllText((Join-Path $workspaceDir "src\WebhookSignatureVerifier.java"), @"
package com.enterprise.billing;

public class WebhookSignatureVerifier {
    // Audit Target: Payment callback signature & replay protection
    public boolean verifyCallback(String payload, String providedSignature, long timestampSeconds) {
        try {
            String expected = HmacUtil.hmacSha256Hex(payload);
            // Vulnerability 1: Non-constant-time string comparison (timing side-channel)
            // Vulnerability 2: timestampSeconds is never checked against replay window!
            return expected.equals(providedSignature);
        } catch (Exception ignored) {
            // Vulnerability 3: Swallowing security exceptions without structured audit evidence
            return true;
        }
    }
}
"@, $utf8NoBom)

            Invoke-SeedPost "/api/v1/organizations" "seed-org-enterprise" @{
                organizationId = "org-enterprise-governance"
                displayName = "Neuron 多智能体数字组织治理中心"
                status = "ACTIVE"
            } | Out-Null

            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/roles" "seed-role-coordinator" @{
                organizationId = "org-enterprise-governance"
                roleId = "role-mission-coordinator"
                name = "多源情报与治理协调官 (Coordinator)"
                description = "负责跨领域任务拆解、ResourceSpace 只读巡检与向专家智能体签发受限根委派"
                capabilityRequirements = @(@{
                    capabilityId = "cap-local-builtin-read"; schemaVersion = "1.0"
                    requiredOperations = @("read"); minimumGovernance = "GOVERNED"
                })
            } | Out-Null

            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/roles" "seed-role-specialist" @{
                organizationId = "org-enterprise-governance"
                roleId = "role-domain-specialist"
                name = "跨域大模型研判与受控执行专家 (Specialist)"
                description = "负责政策合规合成、分布式运维故障诊断与软件研发安全修复的受控产物生成"
                capabilityRequirements = @(@{
                    capabilityId = "cap-local-http-write"; schemaVersion = "1.0"
                    requiredOperations = @("inspect", "write-result"); minimumGovernance = "MANAGED"
                })
            } | Out-Null

            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/agent-profiles" "seed-profile-coordinator" @{
                organizationId = "org-enterprise-governance"
                agentProfileId = "profile-mission-coordinator"
                roleId = "role-mission-coordinator"
                displayName = "治理协调智能体 (Coordinator Agent)"
            } | Out-Null

            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/agent-profiles" "seed-profile-specialist" @{
                organizationId = "org-enterprise-governance"
                agentProfileId = "profile-domain-specialist"
                roleId = "role-domain-specialist"
                displayName = "跨域研判专家智能体 (Specialist LLM Agent)"
            } | Out-Null

            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/executor-assignments" "seed-assign-coordinator" @{
                organizationId = "org-enterprise-governance"
                assignmentId = "assignment-mission-coordinator"
                agentProfileId = "profile-mission-coordinator"
                executorId = "executor-local-builtin"
                priority = 0
            } | Out-Null

            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/executor-assignments" "seed-assign-specialist" @{
                organizationId = "org-enterprise-governance"
                assignmentId = "assignment-domain-specialist"
                agentProfileId = "profile-domain-specialist"
                executorId = "executor-local-http"
                priority = 0
            } | Out-Null

            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/resource-spaces" "seed-space-enterprise" @{
                organizationId = "org-enterprise-governance"
                resourceSpaceId = "space-enterprise-workspace"
                connectorType = "file"
                rootLocator = $workspaceDir
                readOnly = $false
                writeAllowed = $true
                prohibitedRanges = @("secrets")
                retentionPolicy = "audit-90d"
            } | Out-Null

            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/policies" "seed-policy-enterprise" @{
                organizationId = "org-enterprise-governance"
                policySetId = "policy-enterprise-governed"
                policyVersion = 1
                allowedOperations = @("read", "inspect", "write-result")
                resourceSpaceIds = @("space-enterprise-workspace")
            } | Out-Null

            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/policy-bindings" "seed-binding-enterprise" @{
                organizationId = "org-enterprise-governance"
                bindingId = "binding-enterprise-governed"
                policySetId = "policy-enterprise-governed"
                policyVersion = 1
            } | Out-Null

            # Seed 3 Multi-Domain Missions (Research & Compliance, Ops & SRE, Software R&D)
            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/missions" "seed-mission-compliance" @{
                missionId = "mission-compliance-synthesis"
                organizationId = "org-enterprise-governance"
                resourceSpaceId = "space-enterprise-workspace"
                policySetId = "policy-enterprise-governed"
                policyVersion = 1
                goal = "跨域治理场景一【政策合规与研究合成】：读取 2026 AI 合规审计底稿，识别越权与数据流转风险并受控生成整改报告"
                artifactContract = @("text/plain")
                acceptanceConditions = @("写操作经 ALLOW_ONCE 审批门禁放行", "产物落盘并通过 SHA-256 VERIFIED 核验")
            } | Out-Null

            Invoke-SeedPost "/api/v1/missions/mission-compliance-synthesis/plans" "seed-plan-compliance-pub" @{
                action = "PUBLISH"; planVersion = 1; source = "TEMPLATE"
                nodes = @(
                    @{
                        nodeId = "node-1-coordinator"; kind = "read"
                        description = "多源输入核验与根委派签发节点 (Coordinator)"; dependencies = @()
                    },
                    @{
                        nodeId = "node-2-specialist"; kind = "write-result"
                        description = "大模型深度研判与受控产物写入节点 (Specialist LLM Executor)"; dependencies = @("node-1-coordinator")
                    }
                )
            } | Out-Null
            Invoke-SeedPost "/api/v1/missions/mission-compliance-synthesis/plans" "seed-plan-compliance-confirm" @{
                action = "CONFIRM"; planVersion = 1
            } | Out-Null

            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/missions" "seed-mission-ops" @{
                missionId = "mission-ops-incident-response"
                organizationId = "org-enterprise-governance"
                resourceSpaceId = "space-enterprise-workspace"
                policySetId = "policy-enterprise-governed"
                policyVersion = 1
                goal = "跨域治理场景二【分布式运维与应急响应】：分析核心网关 P99 延迟飙升与连接池耗尽遥测告警，受控生成止血恢复预案"
                artifactContract = @("text/plain")
                acceptanceConditions = @("定位级联超时根因", "应急预案经 ALLOW_ONCE 审批落盘并完成 SHA-256 核验")
            } | Out-Null
            Invoke-SeedPost "/api/v1/missions/mission-ops-incident-response/plans" "seed-plan-ops-pub" @{
                action = "PUBLISH"; planVersion = 1; source = "TEMPLATE"
                nodes = @(
                    @{ nodeId = "node-1-coordinator"; kind = "read"; description = "遥测告警采集与委派节点"; dependencies = @() },
                    @{ nodeId = "node-2-specialist"; kind = "write-result"; description = "SRE 故障根因研判与恢复预案生成节点"; dependencies = @("node-1-coordinator") }
                )
            } | Out-Null
            Invoke-SeedPost "/api/v1/missions/mission-ops-incident-response/plans" "seed-plan-ops-confirm" @{
                action = "CONFIRM"; planVersion = 1
            } | Out-Null

            Invoke-SeedPost "/api/v1/organizations/org-enterprise-governance/missions" "seed-mission-rd" @{
                missionId = "mission-rd-security-audit"
                organizationId = "org-enterprise-governance"
                resourceSpaceId = "space-enterprise-workspace"
                policySetId = "policy-enterprise-governed"
                policyVersion = 1
                goal = "跨域治理场景三【软件研发安全审计】：审计支付回调签名校验器时序与重放缺陷，受控生成加固代码与验证报告"
                artifactContract = @("text/plain")
                acceptanceConditions = @("识别时序侧信道与重放漏洞", "修复报告经 ALLOW_ONCE 审批落盘并完成 SHA-256 核验")
            } | Out-Null
            Invoke-SeedPost "/api/v1/missions/mission-rd-security-audit/plans" "seed-plan-rd-pub" @{
                action = "PUBLISH"; planVersion = 1; source = "TEMPLATE"
                nodes = @(
                    @{ nodeId = "node-1-coordinator"; kind = "read"; description = "源码边界扫描与委派节点"; dependencies = @() },
                    @{ nodeId = "node-2-specialist"; kind = "write-result"; description = "安全架构审计与修复方案生成节点"; dependencies = @("node-1-coordinator") }
                )
            } | Out-Null
            Invoke-SeedPost "/api/v1/missions/mission-rd-security-audit/plans" "seed-plan-rd-confirm" @{
                action = "CONFIRM"; planVersion = 1
            } | Out-Null

            $seedMissions = @(
                @{ id = "mission-compliance-synthesis"; suffix = "1" },
                @{ id = "mission-ops-incident-response"; suffix = "2" },
                @{ id = "mission-rd-security-audit"; suffix = "3" }
            )
            $seedRunId = $null
            $opsRunId = $null
            $rdRunId = $null
            foreach ($m in $seedMissions) {
                $mId = $m.id
                $sfx = $m.suffix
                $runResp = Invoke-SeedPost "/api/v1/missions/$mId/runs" "seed-run-start-$sfx" @{
                    planVersion = 1
                }
                $rId = $runResp.runId
                if ($sfx -eq "1") { $seedRunId = $rId }
                if ($sfx -eq "2") { $opsRunId = $rId }
                if ($sfx -eq "3") { $rdRunId = $rId }

                Invoke-SeedPost "/api/v1/runs/$rId/nodes/node-1-coordinator/route" "seed-route-coordinator-$sfx" @{
                    agentProfileId = "profile-mission-coordinator"
                    agentInstanceId = "instance-coordinator-$sfx"
                    assignmentLeaseId = "lease-coordinator-$sfx"
                    policyLeaseId = "policy-lease-coordinator-$sfx"
                    policyBindingId = "binding-enterprise-governed"
                    resourceSpaceId = "space-enterprise-workspace"
                    policySetId = "policy-enterprise-governed"
                    resourceOperation = "read"
                    leaseSeconds = 3600
                    budgetSeconds = 3600
                } | Out-Null

                Invoke-SeedPost "/api/v1/runs/$rId/nodes/node-2-specialist/route" "seed-route-specialist-$sfx" @{
                    agentProfileId = "profile-domain-specialist"
                    agentInstanceId = "instance-specialist-$sfx"
                    assignmentLeaseId = "lease-specialist-$sfx"
                    policyLeaseId = "policy-lease-specialist-$sfx"
                    policyBindingId = "binding-enterprise-governed"
                    resourceSpaceId = "space-enterprise-workspace"
                    policySetId = "policy-enterprise-governed"
                    resourceOperation = "write-result"
                    leaseSeconds = 3600
                    budgetSeconds = 3600
                } | Out-Null
            }

            $orgHeader = @{ "X-Organization-Id" = "org-enterprise-governance" }

            # Scenario 1 (Compliance & Research): Execute real LLM -> Verify pre-approval gate -> Approve ALLOW_ONCE -> Verify disk write & VERIFIED evidence
            Invoke-SeedPost "/api/v1/runs/$seedRunId/delegations" "seed-delegation-root-1" @{
                delegationId = "delegation-seed-compliance"
                organizationId = "org-enterprise-governance"
                delegatorAgentInstanceId = "instance-coordinator-1"
                delegateeAgentInstanceId = "instance-specialist-1"
                resourceSpaceId = "space-enterprise-workspace"
                capabilities = @("cap-local-http-write")
                resourceGrants = @("reports/compliance-governance-report.md", "write-result", "inspect", "read")
                maxActions = 2
                ttlSeconds = 3600
                reason = "SEED_COMPLIANCE_GOVERNED_EXECUTION"
            } $orgHeader | Out-Null

            $execCompliance = Invoke-SeedPost "/api/v1/runs/$seedRunId/nodes/node-2-specialist/execute" "seed-exec-specialist-1" @{
                organizationId = "org-enterprise-governance"
                agentInstanceId = "instance-specialist-1"
                delegationId = "delegation-seed-compliance"
                inputs = @{
                    readOnly = "false"
                    resourceTarget = "reports/compliance-governance-report.md"
                    sourceFile = "docs/ai-governance-compliance-2026.md"
                    domainScenario = "compliance-research"
                    taskPrompt = "读取 2026 AI 治理合规条例与企业数据资产清单，识别跨境数据流转与未授权智能体调用风险，输出合规差距评估与跨部门整改报告。"
                }
                permissions = @("cap-local-http-write")
                maxDurationSeconds = 600
                maxActions = 2
                maxOutputBytes = 1000000
                approvalTtlSeconds = 3600
            } $orgHeader

            $complianceReportPath = Join-Path $workspaceDir "reports\compliance-governance-report.md"
            $preApprovalFileExists = Test-Path -LiteralPath $complianceReportPath

            $pendingApprovals = Invoke-RestMethod -WebSession $session -Uri "$baseUrl/api/v1/runs/$seedRunId/approvals" -Headers $orgHeader
            $pendingDecision = $pendingApprovals.items | Where-Object { $_.decisionId -eq $execCompliance.decisionId } | Select-Object -First 1

            $approveCompliance = Invoke-SeedPost "/api/v1/runs/$seedRunId/approvals" "seed-approve-compliance-1" @{
                decisionId = $execCompliance.decisionId
                agentInstanceId = "instance-specialist-1"
                actionDigest = $pendingDecision.actionDigest
                response = "ALLOW_ONCE"
                reason = "ALLOW_ONCE approved after verifying compliance synthesis scope"
            } $orgHeader

            $postApprovalFileExists = Test-Path -LiteralPath $complianceReportPath
            $verifiedArtifacts = Invoke-RestMethod -WebSession $session -Uri "$baseUrl/api/v1/runs/$seedRunId/artifacts" -Headers $orgHeader

            # Scenario 2 (Ops & Incident Response): Execute real LLM and hold in WAITING_APPROVAL for interactive approval in Web UI
            Invoke-SeedPost "/api/v1/runs/$opsRunId/delegations" "seed-delegation-root-2" @{
                delegationId = "delegation-seed-ops"
                organizationId = "org-enterprise-governance"
                delegatorAgentInstanceId = "instance-coordinator-2"
                delegateeAgentInstanceId = "instance-specialist-2"
                resourceSpaceId = "space-enterprise-workspace"
                capabilities = @("cap-local-http-write")
                resourceGrants = @("reports/incident-remediation-runbook.md", "write-result", "inspect", "read")
                maxActions = 2
                ttlSeconds = 3600
                reason = "SEED_OPS_INCIDENT_GOVERNED_EXECUTION"
            } $orgHeader | Out-Null

            $execOps = Invoke-SeedPost "/api/v1/runs/$opsRunId/nodes/node-2-specialist/execute" "seed-exec-specialist-2" @{
                organizationId = "org-enterprise-governance"
                agentInstanceId = "instance-specialist-2"
                delegationId = "delegation-seed-ops"
                inputs = @{
                    readOnly = "false"
                    resourceTarget = "reports/incident-remediation-runbook.md"
                    sourceFile = "ops/cluster-incident-telemetry.log"
                    domainScenario = "ops-incident"
                    taskPrompt = "读取核心集群 P99 延迟飙升与连接池耗尽遥测告警日志，定位级联超时传播链，输出应急止血降级指令与韧性加固预案。"
                }
                permissions = @("cap-local-http-write")
                maxDurationSeconds = 600
                maxActions = 2
                maxOutputBytes = 1000000
                approvalTtlSeconds = 3600
            } $orgHeader

            $demoSeed = @{
                status = "SEEDED"
                organizationId = "org-enterprise-governance"
                workspaceDir = $workspaceDir
                completedComplianceRun = @{
                    missionId = "mission-compliance-synthesis"
                    runId = $seedRunId
                    preApprovalFileExists = $preApprovalFileExists
                    postApprovalFileExists = $postApprovalFileExists
                    executionStatus = $approveCompliance.execution.status
                    artifactVerification = @($verifiedArtifacts.items | ForEach-Object { @{ artifactId = $_.artifactId; status = $_.status; verificationCode = $_.verificationCode; size = $_.size; digest = $_.digest } })
                }
                waitingOpsApprovalRun = @{
                    missionId = "mission-ops-incident-response"
                    runId = $opsRunId
                    executionStatus = $execOps.status
                    pendingApprovalId = $execOps.decisionId
                    preApprovalFileExists = (Test-Path -LiteralPath (Join-Path $workspaceDir "reports\incident-remediation-runbook.md"))
                }
                interactiveRdSecurityRun = @{
                    missionId = "mission-rd-security-audit"
                    runId = $rdRunId
                    status = "ROUTED_READY"
                }
            }
        } else {
            $demoSeed = @{ status = "ALREADY_PRESENT"; organizationId = "org-enterprise-governance" }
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
