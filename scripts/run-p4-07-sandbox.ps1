[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$repositoryRoot = Split-Path -Parent $PSScriptRoot
$pythonRoot = Join-Path $repositoryRoot "aios-sdk-python"
$previousPythonPath = $env:PYTHONPATH
$env:PYTHONPATH = $pythonRoot

try {
    Push-Location $pythonRoot
    try {
        $pythonVersion = (& python --version 2>&1 | Out-String).Trim()
        Write-Host "Python: $pythonVersion"
        & python -m tools.neuron_adapter_diagnose --mode fake --json
        if ($LASTEXITCODE -ne 0) { throw "P4-07 fake control-plane diagnostics failed" }
        & python -m examples.quickstart_executor
        if ($LASTEXITCODE -ne 0) { throw "Python quickstart failed" }
    }
    finally {
        Pop-Location
    }
}
finally {
    $env:PYTHONPATH = $previousPythonPath
}

Write-Host "PASS: loopback-only P4-07 sandbox and Python quickstart"

