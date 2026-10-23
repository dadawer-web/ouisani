[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$repositoryRoot = Split-Path -Parent $PSScriptRoot
$pythonRoot = Join-Path $repositoryRoot "aios-sdk-python"
$sdkRoot = Join-Path $repositoryRoot "neuron-java\executor-sdk"

$javaCommand = (Get-Command java -ErrorAction Stop).Source
$javaVersion = (& $javaCommand -version 2>&1 | Out-String)
if ($javaVersion -notmatch 'version "21\.') {
    throw "Java 21 is required. Prepend a supported Java 21 bin directory to PATH for this process only."
}
$mavenVersion = (& mvn -version 2>&1 | Out-String)
if ($mavenVersion -notmatch 'Java version: 21\.') {
    throw "Maven must run on Java 21. Review JAVA_HOME/PATH before retrying."
}
$pythonCommand = (Get-Command python -ErrorAction SilentlyContinue).Source
if (-not $pythonCommand) {
    $pythonCommand = (Get-Command python3 -ErrorAction SilentlyContinue).Source
}
if (-not $pythonCommand) {
    throw "Python 3 is required for the independent MCP and Python Executor process conformance."
}
$pythonVersion = (& $pythonCommand --version 2>&1 | Out-String)
if ($pythonVersion -notmatch 'Python 3\.') {
    throw "Python 3 is required for the independent process conformance."
}

Write-Host "Toolchain: Java 21, Maven JVM 21, $($pythonVersion.Trim())"

Push-Location $repositoryRoot
try {
    Write-Host "Compiling the independent Java SDK worker"
    & mvn -q -pl neuron-java/executor-sdk -am "-DskipTests" test-compile
    if ($LASTEXITCODE -ne 0) { throw "Java SDK worker compilation failed" }

    Write-Host "Running Java production MCP client against an independent Python MCP process"
    & mvn -q -pl neuron-java -am "-Dtest=McpPythonProcessConformanceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
    if ($LASTEXITCODE -ne 0) { throw "independent MCP process conformance failed" }

    Write-Host "Packaging the real Neuron local control plane"
    & mvn -q -pl neuron-java -am "-DskipTests" package
    if ($LASTEXITCODE -ne 0) { throw "real Neuron Jar packaging failed" }
}
finally {
    Pop-Location
}

Push-Location $pythonRoot
try {
    $env:JAVA = $javaCommand
    $env:PYTHONPATH = $pythonRoot + [IO.Path]::PathSeparator + ($env:PYTHONPATH ?? "")
    Write-Host "Running an independent Python Executor process against the real Neuron Jar"
    & $pythonCommand -m unittest tests.real_neuron_conformance -v
    if ($LASTEXITCODE -ne 0) { throw "real Neuron/Python Executor process conformance failed" }
}
finally {
    Pop-Location
}

Write-Host "PASS: independent MCP and Python Executor processes completed against canonical v1 boundaries"
