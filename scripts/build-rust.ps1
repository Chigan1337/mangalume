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
$log = Join-Path $root "rust-android-build.log"

$targets = @()
foreach ($abi in $Abis) { $targets += @("-t", $abi) }

$cargoArgs = @("ndk") + $targets + @("-P", "34", "-o", $jniDir, "build")
if ($Profile -eq "release") { $cargoArgs += "--release" }

Write-Host "cargo $($cargoArgs -join ' ')"
Push-Location (Join-Path $root "rust")
try {
    # cargo-ndk writes progress to stderr; route everything to a log so PowerShell 5.1
    # does not turn a harmless progress line into a terminating NativeCommandError.
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & cargo @cargoArgs *> $log
    $code = $LASTEXITCODE
    $ErrorActionPreference = $prev
    Get-Content $log -Tail 6 | ForEach-Object { Write-Host $_ }
    if ($code -ne 0) { throw "cargo ndk failed with exit code $code (see $log)" }
} finally {
    Pop-Location
}

Get-ChildItem $jniDir -Recurse -Filter "*.so" | ForEach-Object {
    "{0}  {1:N2} MB" -f $_.FullName, ($_.Length / 1MB)
}
