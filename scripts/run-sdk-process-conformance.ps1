[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$repositoryRoot = Split-Path -Parent $PSScriptRoot
$sdkRoot = Join-Path $repositoryRoot "neuron-java\executor-sdk"
$pythonRoot = Join-Path $repositoryRoot "aios-sdk-python"

Write-Host "Checking Java/Maven toolchain"
$javaVersion = (& java -version 2>&1 | Out-String)
if ($javaVersion -notmatch 'version "21\.') {
    throw "Java 21 is required for the SDK process conformance run. Set PATH/JAVA_HOME for this process only."
}
$mavenVersion = (& mvn -version 2>&1 | Out-String)
if ($mavenVersion -notmatch 'Java version: 21\.') {
    throw "Maven must run on Java 21. Review JAVA_HOME/PATH before retrying."
}
Write-Host $mavenVersion.Trim()

Push-Location $repositoryRoot
try {
    & mvn -q -pl neuron-java/executor-sdk -am "-DskipTests" test-compile
    if ($LASTEXITCODE -ne 0) { throw "Java SDK test worker compilation failed" }
    Push-Location $sdkRoot
    & mvn -q "-Dtest=HttpTransportContractTest,SdkArchitectureTest" test
    if ($LASTEXITCODE -ne 0) { throw "Java SDK transport contract tests failed" }
    Pop-Location
}
finally {
    if ((Get-Location).Path -ne $repositoryRoot) { Pop-Location }
    Pop-Location
}

Push-Location $pythonRoot
try {
    & python -m unittest tests.process_conformance -v
    if ($LASTEXITCODE -ne 0) { throw "Java/Python process conformance failed" }
}
finally {
    Pop-Location
}

Write-Host "SDK process conformance passed using loopback-only child processes"
