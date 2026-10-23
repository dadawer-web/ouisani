[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$repositoryRoot = Split-Path -Parent $PSScriptRoot
$javaRoot = Join-Path $repositoryRoot "neuron-java"
$pythonRoot = Join-Path $repositoryRoot "aios-sdk-python"

$javaCommand = (Get-Command java -ErrorAction Stop).Source
$javaVersion = (& $javaCommand -version 2>&1 | Out-String)
if ($javaVersion -notmatch 'version "21\.') {
    throw "Java 21 is required. Prepend a supported Java 21 bin directory to PATH for this process only."
}
$mavenVersion = (& mvn -version 2>&1 | Out-String)
if ($mavenVersion -notmatch 'Java version: 21\.') {
    throw "Maven must run on Java 21. Review JAVA_HOME/PATH before retrying."
}

Write-Host "Building the real Neuron shaded Jar with Java 21"
Push-Location $repositoryRoot
try {
    & mvn -q -pl neuron-java -am "-DskipTests" package
    if ($LASTEXITCODE -ne 0) { throw "real Neuron Jar packaging failed" }
}
finally {
    Pop-Location
}

Write-Host "Running existing Java/Python workers against real Neuron localhost"
Push-Location $pythonRoot
try {
    $env:JAVA = $javaCommand
    $env:PYTHONPATH = $pythonRoot + [IO.Path]::PathSeparator + ($env:PYTHONPATH ?? "")
    & python -m unittest tests.real_neuron_conformance -v
    if ($LASTEXITCODE -ne 0) { throw "real Neuron SDK process conformance failed" }
}
finally {
    Pop-Location
}

Write-Host "PASS: Java/Python workers completed against the real Neuron local v1 operation boundary"
