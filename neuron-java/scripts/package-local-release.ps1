[CmdletBinding()]
param(
    [string]$OutputDirectory = ""
)

$ErrorActionPreference = "Stop"
$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$UiRoot = (Resolve-Path (Join-Path $ProjectRoot "..\neuron-workflow-ui")).Path
$Jar = Join-Path $ProjectRoot "target\aios.jar"
$Web = Join-Path $UiRoot "dist"
if ([string]::IsNullOrWhiteSpace($OutputDirectory)) { $OutputDirectory = Join-Path $ProjectRoot "target\local-alpha-release" }
$OutputDirectory = [IO.Path]::GetFullPath($OutputDirectory)

function Stop-WithMessage([string]$Code, [string]$Message, [string]$Remediation) {
    @{ status = "BLOCKED"; code = $Code; message = $Message; remediation = $Remediation } | ConvertTo-Json
    exit 1
}

if (Test-Path -LiteralPath $OutputDirectory) {
    Stop-WithMessage "RELEASE_TARGET_EXISTS" "发行目录已存在: $OutputDirectory" "指定一个新的空路径；脚本不会覆盖或清理既有目录。"
}
if (-not (Test-Path -LiteralPath $Jar)) { Stop-WithMessage "JAR_NOT_BUILT" "找不到 target/aios.jar" "执行 mvn -DskipTests package 后重试。" }
if (-not (Test-Path -LiteralPath (Join-Path $Web "index.html"))) { Stop-WithMessage "FRONTEND_NOT_BUILT" "找不到 web dist/index.html" "执行 neuron-workflow-ui/npm run build 后重试。" }

New-Item -ItemType Directory -Path $OutputDirectory | Out-Null
$directories = @("server", "web", "config", "migrations", "examples", "notices")
foreach ($directory in $directories) { New-Item -ItemType Directory -Path (Join-Path $OutputDirectory $directory) | Out-Null }
Copy-Item -LiteralPath $Jar -Destination (Join-Path $OutputDirectory "server\aios.jar")
Copy-Item -Path (Join-Path $Web "*") -Destination (Join-Path $OutputDirectory "web") -Recurse
Copy-Item -LiteralPath (Join-Path $ProjectRoot "examples\config.template.properties") -Destination (Join-Path $OutputDirectory "config\config.template.properties")
Copy-Item -LiteralPath (Join-Path $ProjectRoot "examples\README.md") -Destination (Join-Path $OutputDirectory "examples\README.md")
Copy-Item -LiteralPath (Join-Path $ProjectRoot "scripts\local-http-adapter-stub.mjs") -Destination (Join-Path $OutputDirectory "examples\local-http-adapter-stub.mjs")
Copy-Item -LiteralPath (Join-Path $ProjectRoot "migrations\README.md") -Destination (Join-Path $OutputDirectory "migrations\README.md")
Get-ChildItem -LiteralPath (Join-Path $ProjectRoot "src\main\java\com\ouisani\aios\core\persistence\sqlite") -Filter "*Migrations.java" |
    Copy-Item -Destination (Join-Path $OutputDirectory "migrations")
Copy-Item -LiteralPath (Join-Path $ProjectRoot "notices\NOTICE.txt") -Destination (Join-Path $OutputDirectory "notices\NOTICE.txt")

$readme = @"
# Neuron Local Alpha

This directory is a clean local release. Start it with the launcher from the
source checkout, or run `java -jar server/aios.jar --profile=local` with an
explicit user data root. The shipped configuration is a template only.

The built-in adapter is GOVERNED for its fixed read-only tool path. The HTTP
reference adapter is MANAGED and must remain loopback-only; it is a local stub,
not a real provider. Checkpoint/Resume and automatic replacement are not part
of this release.

No database, runtime log, session, continuation, workspace, credential, paper,
research corpus, or user record is included.
"@
Set-Content -LiteralPath (Join-Path $OutputDirectory "README.md") -Value $readme -Encoding UTF8

$forbiddenName = '(?i)(^|[\\/])(?:\.env(?:\..*)?|\.aios|workspaces?|continuation(?:s)?|.*\.sqlite(?:3)?(?:-.*)?|.*\.db(?:-.*)?|.*\.log|.*\.wal|.*\.shm|.*paper.*|.*research.*)$'
$files = Get-ChildItem -LiteralPath $OutputDirectory -File -Recurse
$badNames = @($files | ForEach-Object {
    $relative = $_.FullName.Substring($OutputDirectory.Length).TrimStart([char]92, [char]47)
    if ($relative -match $forbiddenName) { $relative }
})
if ($badNames.Count -gt 0) {
    Stop-WithMessage "RELEASE_SCAN_FAILED" ("Forbidden release paths: " + ($badNames -join ", ")) "Remove the source of the forbidden data and choose a new output directory. No cleanup was performed."
}
$badContent = @()
foreach ($file in ($files | Where-Object { $_.Length -lt 50MB })) {
    $matches = Select-String -LiteralPath $file.FullName -Pattern 'AIOS-SUPER-SECRET-KEY|[?&]token=|Bearer\s+[A-Za-z0-9._~-]{20,}|OPENAI_API_KEY\s*=\s*[^<\s]' -AllMatches -ErrorAction SilentlyContinue
    if ($null -ne $matches) { $badContent += $matches }
}
if ($badContent.Count -gt 0) {
    Stop-WithMessage "RELEASE_SECRET_SCAN_FAILED" "发行物包含固定密钥、URL token 或疑似凭据" "移除凭据后重新生成一个新的发行目录。"
}

$manifestPath = Join-Path $OutputDirectory "SHA256SUMS.txt"
$manifestLines = Get-ChildItem -LiteralPath $OutputDirectory -File -Recurse |
    Where-Object { $_.FullName -ne $manifestPath } |
    Sort-Object FullName |
    ForEach-Object {
        $relative = $_.FullName.Substring($OutputDirectory.Length).TrimStart([char]92, [char]47) -replace '\\', '/'
        "$((Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant())  $relative"
    }
Set-Content -LiteralPath $manifestPath -Value $manifestLines -Encoding ASCII
$manifestHashCount = @($manifestLines).Count
@{ status = "PASS"; code = "LOCAL_ALPHA_RELEASE_CREATED"; directory = $OutputDirectory; files = $manifestHashCount; manifest = $manifestPath } | ConvertTo-Json
