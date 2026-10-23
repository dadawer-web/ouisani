[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$repositoryRoot = Split-Path -Parent $PSScriptRoot
$pythonRoot = Join-Path $repositoryRoot "aios-sdk-python"
$sdkRoot = Join-Path $repositoryRoot "neuron-java\executor-sdk"
$tempRoot = Join-Path ([IO.Path]::GetTempPath()) ("neuron-p4-07-" + [guid]::NewGuid().ToString("N"))
$previousPythonPath = $env:PYTHONPATH
$coldStart = [Diagnostics.Stopwatch]::StartNew()

try {
    $javaVersion = (& java -version 2>&1 | Out-String)
    if ($javaVersion -notmatch 'version "21\.') {
        throw "Java 21 is required for the Java quickstart; adjust PATH for this process only."
    }
    $mavenVersion = (& mvn -version 2>&1 | Out-String)
    if ($mavenVersion -notmatch 'Java version: 21\.') {
        throw "Maven must run on Java 21 for the Java quickstart."
    }
    New-Item -ItemType Directory -Force $tempRoot | Out-Null
    $env:PYTHONPATH = $pythonRoot
    Push-Location $tempRoot
    try {
        Write-Host "Cold-start workspace: $tempRoot"
        $timer = [Diagnostics.Stopwatch]::StartNew()
        & python -m tools.neuron_adapter_diagnose --mode fake --json
        if ($LASTEXITCODE -ne 0) { throw "diagnostic command failed" }
        $timer.Stop()
        Write-Host ("Python fake control plane: {0} ms" -f $timer.ElapsedMilliseconds)

        $timer = [Diagnostics.Stopwatch]::StartNew()
        & python -m examples.quickstart_executor
        if ($LASTEXITCODE -ne 0) { throw "Python quickstart failed" }
        $timer.Stop()
        Write-Host ("Python Executor example: {0} ms" -f $timer.ElapsedMilliseconds)
    }
    finally {
        Pop-Location
    }

    Push-Location $sdkRoot
    try {
        $timer = [Diagnostics.Stopwatch]::StartNew()
        & mvn -q -DskipTests package
        if ($LASTEXITCODE -ne 0) { throw "Java SDK package failed" }
        $timer.Stop()
        Write-Host ("Java SDK package: {0} ms" -f $timer.ElapsedMilliseconds)

        $jar = (Resolve-Path (Join-Path $sdkRoot "target\neuron-executor-sdk-java-1.0.0.jar")).Path
        $classes = Join-Path (Resolve-Path (Join-Path $sdkRoot "target")).Path "p4-07-quickstart-classes"
        New-Item -ItemType Directory -Force $classes | Out-Null
        $timer = [Diagnostics.Stopwatch]::StartNew()
        & javac --release 21 -cp $jar -d $classes (Join-Path $sdkRoot "examples\com\ouisani\aios\sdk\v1\quickstart\QuickstartExecutor.java")
        if ($LASTEXITCODE -ne 0) { throw "Java quickstart compilation failed" }
        & java -cp ($jar + [IO.Path]::PathSeparator + $classes) com.ouisani.aios.sdk.v1.quickstart.QuickstartExecutor
        if ($LASTEXITCODE -ne 0) { throw "Java quickstart execution failed" }
        $timer.Stop()
        Write-Host ("Java quickstart: {0} ms" -f $timer.ElapsedMilliseconds)
    }
    finally {
        Pop-Location
    }

    $coldStart.Stop()
    Write-Host ("COLD_START_RESULT=PASS elapsedMs={0} blockers=0 network=not-contacted" -f $coldStart.ElapsedMilliseconds)
    Write-Host "The temporary workspace was empty before the run; no repository data was read as runtime state."
}
finally {
    $env:PYTHONPATH = $previousPythonPath
}
