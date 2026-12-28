param(
    [ValidateSet("debug", "release")]
    [string]$Profile = "debug",
    [string[]]$Abis = @("arm64-v8a", "x86_64")
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$env:ANDROID_HOME = "C:\Android\Sdk"
$env:ANDROID_NDK_HOME = "C:\Android\Sdk\ndk\28.2.13676358"
$jniDir = Join-Path $root "app\src\main\jniLibs"

$targets = @()
foreach ($abi in $Abis) { $targets += @("-t", $abi) }

$cargoArgs = @("ndk") + $targets + @("-P", "34", "-o", $jniDir, "build")
if ($Profile -eq "release") { $cargoArgs += "--release" }

Write-Host "cargo $($cargoArgs -join ' ')"
Push-Location (Join-Path $root "rust")
try {
    & cargo @cargoArgs
    if ($LASTEXITCODE -ne 0) { throw "cargo ndk failed with exit code $LASTEXITCODE" }
} finally {
    Pop-Location
}

Get-ChildItem $jniDir -Recurse -Filter "*.so" | ForEach-Object {
    "{0}  {1:N1} MB" -f $_.FullName, ($_.Length / 1MB)
}
