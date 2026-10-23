[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$repositoryRoot = Split-Path -Parent $PSScriptRoot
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
$pythonCommand = (Get-Command python -ErrorAction SilentlyContinue).Source
if (-not $pythonCommand) { $pythonCommand = (Get-Command python3 -ErrorAction SilentlyContinue).Source }
if (-not $pythonCommand) { throw "Python 3 is required for the optional LangGraph adapter conformance." }
if ((& $pythonCommand --version 2>&1 | Out-String) -notmatch '^Python 3\.') {
    throw "Python 3 is required for the optional LangGraph adapter conformance."
}
& $pythonCommand -c "import langgraph; print('LangGraph ' + getattr(langgraph, '__version__', 'installed'))"
if ($LASTEXITCODE -ne 0) {
    throw "Optional LangGraph is not installed. Install aios-sdk-python/examples/langgraph_adapter/requirements.txt in an isolated environment; do not change the default SDK dependencies."
}

Push-Location $repositoryRoot
try {
    Write-Host "Running offline LangGraph adapter unit tests"
    Push-Location $pythonRoot
    try {
        $env:PYTHONPATH = $pythonRoot + [IO.Path]::PathSeparator + ($env:PYTHONPATH ?? "")
        & $pythonCommand -m unittest tests.test_langgraph_adapter -v
        if ($LASTEXITCODE -ne 0) { throw "LangGraph adapter unit tests failed" }
    }
    finally { Pop-Location }

    Write-Host "Running the Java P4-04 Conformance Kit against an independent LangGraph process"
    & mvn -q -pl neuron-java -am "-Dtest=P4LangGraphAdapterConformanceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
    if ($LASTEXITCODE -ne 0) { throw "LangGraph process conformance failed" }

    Write-Host "Report: neuron-java/target/conformance/p4-06/langgraph-process.json"
    Write-Host "PASS: LangGraph adapter reached the certified MANAGED level; GOVERNED and RECOVERABLE remain intentionally unclaimed."
}
finally {
    Pop-Location
}
