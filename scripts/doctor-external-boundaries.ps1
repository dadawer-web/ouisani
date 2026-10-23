[CmdletBinding()]
param(
    [switch]$RequireExternal,
    [switch]$CheckDocker
)

$ErrorActionPreference = "Stop"

function First-Application([string]$Name) {
    $command = Get-Command $Name -All -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandType -eq "Application" } |
        Select-Object -First 1
    if ($null -eq $command) { return $null }
    return $command.Source
}

function Parse-Version([string]$Text) {
    $match = [regex]::Match($Text, '(?m)(?:version\s+"?|v)?(\d+)\.(\d+)(?:\.(\d+))?')
    if (-not $match.Success) { return $null }
    return [pscustomobject]@{
        major = [int]$match.Groups[1].Value
        minor = [int]$match.Groups[2].Value
        patch = if ($match.Groups[3].Success) { [int]$match.Groups[3].Value } else { 0 }
    }
}

function Is-SupportedNode($Version) {
    return $null -ne $Version -and (($Version.major -eq 20 -and $Version.minor -ge 19) -or
        ($Version.major -eq 22 -and $Version.minor -ge 13) -or $Version.major -ge 24)
}

function Status([string]$Name, [string]$State, [string]$Detail) {
    Write-Output ("{0,-12} {1,-13} {2}" -f $Name, $State, $Detail)
}

function Has-Value([string]$Name) {
    $value = [Environment]::GetEnvironmentVariable($Name, "Process")
    return -not [string]::IsNullOrWhiteSpace($value)
}

function SecretRef-Available([string]$Name) {
    $reference = [Environment]::GetEnvironmentVariable($Name, "Process")
    if ([string]::IsNullOrWhiteSpace($reference)) { return $false }
    $parts = $reference.Split(':', 3)
    if ($parts.Count -ne 3) { return $false }
    if ($parts[0] -eq "env") { return Has-Value $parts[2] }
    if ($parts[0] -eq "file") { return Test-Path -LiteralPath $parts[2] }
    if ($parts[0] -eq "handle") { return $true }
    return $false
}

Write-Output "Neuron external-boundary doctor (read-only; secret values are never printed)"
Write-Output ("workspace={0}" -f (Get-Location).Path)
Write-Output ""

$java = First-Application "java"
$mvn = First-Application "mvn"
$node = First-Application "node"
$npm = First-Application "npm"
$javaPaths = @(Get-Command java -All -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandType -eq "Application" } | ForEach-Object { $_.Source })

$toolchainIssues = 0
if ($null -eq $java) {
    Status "java" "BLOCKED" "not found; put Java 21\bin first in PATH"
    $toolchainIssues++
} else {
    $javaText = (& $java -version 2>&1 | Out-String)
    $javaVersion = Parse-Version $javaText
    $state = if ($null -ne $javaVersion -and $javaVersion.major -eq 21) { "PASS" } else { "BLOCKED" }
    $detail = if ($null -eq $javaVersion) { "version unparsable" } else { "major=$($javaVersion.major); first=$($javaPaths[0])" }
    Status "java" $state $detail
    if ($javaPaths.Count -gt 0) {
        $orderedPaths = for ($index = 0; $index -lt $javaPaths.Count; $index++) {
            "[$index]=$($javaPaths[$index])"
        }
        Write-Output ("java-path-order=" + ($orderedPaths -join ";"))
    }
    if ($state -ne "PASS") { $toolchainIssues++ }
}

if ($null -eq $mvn) {
    Status "maven" "BLOCKED" "not found"
    $toolchainIssues++
} else {
    $mvnText = (& $mvn -version 2>&1 | Out-String)
    $mvnJava = [regex]::Match($mvnText, 'Java version:\s*([0-9]+)')
    $state = if ($mvnJava.Success -and [int]$mvnJava.Groups[1].Value -eq 21) { "PASS" } else { "BLOCKED" }
    $detail = if ($mvnJava.Success) { "major=$($mvnJava.Groups[1].Value)" } else { "Java version not found" }
    Status "maven-jvm" $state $detail
    if ($state -ne "PASS") { $toolchainIssues++ }
}

if ($null -eq $node) {
    Status "node" "BLOCKED" "not found"
    $toolchainIssues++
} else {
    $nodeText = (& $node --version 2>&1 | Out-String).Trim()
    $nodeVersion = Parse-Version $nodeText
    $state = if (Is-SupportedNode $nodeVersion) { "PASS" } else { "BLOCKED" }
    Status "node" $state $nodeText
    if ($state -ne "PASS") { $toolchainIssues++ }
}

if ($null -eq $npm) {
    Status "npm" "BLOCKED" "not found"
    $toolchainIssues++
} else {
    $npmText = (& $npm --version 2>&1 | Out-String).Trim()
    $npmVersion = Parse-Version $npmText
    $state = if ($null -ne $npmVersion -and $npmVersion.major -ge 10) { "PASS" } else { "BLOCKED" }
    Status "npm" $state $npmText
    if ($state -ne "PASS") { $toolchainIssues++ }
}

Write-Output ""
Write-Output "Configured external boundaries (presence-only checks)"
$externalIssues = 0

$providerEnabled = [Environment]::GetEnvironmentVariable("AIOS_PROVIDER_ENABLED", "Process")
if ($providerEnabled -match '^(?i:true|1|yes)$') {
    $providerReady = (Has-Value "AIOS_PROVIDER_ID") -and (Has-Value "AIOS_PROVIDER_ENDPOINT") -and
        (Has-Value "AIOS_PROVIDER_MODEL") -and (SecretRef-Available "AIOS_PROVIDER_SECRET_REF")
    $providerState = if ($providerReady) { "CONFIGURED" } else { "NOT_PROVEN" }
    Status "provider" $providerState "endpoint/model/SecretRef presence only"
    if (-not $providerReady) { $externalIssues++ }
} else {
    Status "provider" "NOT_PROVEN" "not enabled; no outbound provider check performed"
}

$httpConfigured = Has-Value "AIOS_LOCAL_HTTP_ADAPTER_ENDPOINT"
if ($httpConfigured) {
    $httpReady = (SecretRef-Available "AIOS_LOCAL_HTTP_ADAPTER_SECRET_REF") -and
        (Has-Value "AIOS_LOCAL_HTTP_ADAPTER_NODE_ID")
    $httpState = if ($httpReady) { "CONFIGURED" } else { "NOT_PROVEN" }
    Status "http-worker" $httpState "endpoint/identity/SecretRef presence only"
    if (-not $httpReady) { $externalIssues++ }
} else {
    Status "http-worker" "NOT_PROVEN" "no endpoint configured"
}

$mcpConfigured = Has-Value "AIOS_MCP_ENDPOINT"
if ($mcpConfigured) {
    $mcpReady = (Has-Value "AIOS_MCP_SERVER_ID") -and
        (SecretRef-Available "AIOS_MCP_TRUST_ANCHOR_REF") -and
        (SecretRef-Available "AIOS_MCP_CREDENTIAL_REF")
    $mcpState = if ($mcpReady) { "CONFIGURED" } else { "NOT_PROVEN" }
    Status "mcp" $mcpState "server/trust-anchor/credential presence only"
    if (-not $mcpReady) { $externalIssues++ }
} else {
    Status "mcp" "NOT_PROVEN" "no endpoint configured"
}

$sshConfigured = Has-Value "AIOS_SSH_HOST"
if ($sshConfigured) {
    $knownHosts = [Environment]::GetEnvironmentVariable("AIOS_SSH_KNOWN_HOSTS", "Process")
    $sshReady = (Has-Value "AIOS_SSH_USER") -and (SecretRef-Available "AIOS_SSH_KEY_REF") -and
        (-not [string]::IsNullOrWhiteSpace($knownHosts)) -and (Test-Path -LiteralPath $knownHosts)
    $sshState = if ($sshReady) { "CONFIGURED" } else { "NOT_PROVEN" }
    Status "ssh/slurm" $sshState "host/user/key/known-hosts presence only"
    if (-not $sshReady) { $externalIssues++ }
} else {
    Status "ssh/slurm" "NOT_PROVEN" "no approved host configured"
}

Status "artifact" "LOCAL_ALPHA" "FileArtifactContentVerifier is composition-wired; external verifier not checked"
Status "memory" "LOCAL_ALPHA" "file content + SQLite metadata/index; external vector/index not checked"

if ($CheckDocker) {
    $docker = First-Application "docker"
    if ($null -eq $docker) {
        Status "docker" "NOT_PROVEN" "docker CLI not found"
        $externalIssues++
    } else {
        $dockerText = (& $docker info --format '{{.ServerVersion}}' 2>&1 | Out-String).Trim()
        if ($LASTEXITCODE -eq 0 -and $dockerText) {
            Status "docker" "PASS" "daemon reachable; server version is present"
        } else {
            Status "docker" "NOT_PROVEN" "daemon unavailable; no build or container was started"
            $externalIssues++
        }
    }
} else {
    Status "docker" "NOT_PROVEN" "not probed; rerun with -CheckDocker"
}

Status "24h-soak" "NOT_PROVEN" "intentionally not run"

Write-Output ""
if ($toolchainIssues -gt 0) {
    Write-Output "toolchain remediation: use a process-local Java 21 PATH/JAVA_HOME and supported Node 20.19+/22.13+/24+; do not use --force or --ignore-engines."
}
if ($RequireExternal -and $externalIssues -gt 0) {
    exit 2
}
if ($toolchainIssues -gt 0) {
    exit 3
}
exit 0
