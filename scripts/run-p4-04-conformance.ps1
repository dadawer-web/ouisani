[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$repositoryRoot = Split-Path -Parent $PSScriptRoot
$reportRoot = Join-Path $repositoryRoot "neuron-java\target\conformance\p4-04"

Push-Location $repositoryRoot
try {
    $javaVersion = (& java -version 2>&1 | Out-String)
    if ($javaVersion -notmatch 'version "21\.') {
        throw "Java 21 is required. Prepend a supported Java 21 bin directory to PATH for this process only."
    }
    $mavenVersion = (& mvn -version 2>&1 | Out-String)
    if ($mavenVersion -notmatch 'Java version: 21\.') {
        throw "Maven must run on Java 21. Review JAVA_HOME/PATH before retrying."
    }
    & mvn -q -pl neuron-java -am '-Dtest=P4ConformanceKitIntegrationTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
    if ($LASTEXITCODE -ne 0) { throw "P4-04 conformance kit failed" }
    foreach ($name in @("builtin-query-agent", "http-python-compatible", "java-reference-sdk")) {
        $report = Join-Path $reportRoot ($name + ".json")
        if (-not (Test-Path -LiteralPath $report)) { throw "missing machine-readable report: $report" }
    }
    Write-Host (Get-Content -Raw (Join-Path $reportRoot "summary.md"))
}
finally {
    Pop-Location
}
