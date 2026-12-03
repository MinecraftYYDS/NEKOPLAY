[CmdletBinding()]
param(
    [ValidateSet('x64', 'ARM64', 'Win32')]
    [string]$Architecture = 'x64',
    [switch]$Stage,
    [switch]$Test,
    [string]$CMake = 'cmake'
)

$ErrorActionPreference = 'Stop'
$buildDir = Join-Path $PSScriptRoot 'build'
$testing = if ($Test) { 'ON' } else { 'OFF' }

& $CMake -S $PSScriptRoot -B $buildDir -A $Architecture "-DBUILD_TESTING=$testing"
if ($LASTEXITCODE -ne 0) { throw "SMTC CMake configuration failed ($LASTEXITCODE)." }
& $CMake --build $buildDir --config Release
if ($LASTEXITCODE -ne 0) { throw "SMTC Release build failed ($LASTEXITCODE)." }

if ($Test) {
    $cmakePath = (Get-Command $CMake -CommandType Application | Select-Object -First 1).Source
    $ctest = Join-Path (Split-Path -Parent $cmakePath) 'ctest.exe'
    & $ctest --test-dir $buildDir -C Release --output-on-failure
    if ($LASTEXITCODE -ne 0) { throw "SMTC smoke test failed ($LASTEXITCODE)." }
}

$dll = Join-Path $buildDir 'Release/neko_smtc.dll'
if (-not (Test-Path -LiteralPath $dll -PathType Leaf)) { throw "DLL not found: $dll" }
if ($Stage) {
    $root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
    $destination = Join-Path $root 'desktop/resources/windows'
    New-Item -ItemType Directory -Force -Path $destination | Out-Null
    Copy-Item -LiteralPath $dll -Destination (Join-Path $destination 'neko_smtc.dll') -Force
    $dll = Join-Path $destination 'neko_smtc.dll'
}
Write-Host "SMTC DLL: $dll"
