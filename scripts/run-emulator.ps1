$ErrorActionPreference = "Continue"

# Android 16 emulator lives on drive D:
$sdk = "D:\Android\Sdk"
$avdHome = "D:\Android\avd"
$emulator = Join-Path $sdk "emulator\emulator.exe"
$adb = Join-Path $sdk "platform-tools\adb.exe"

$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:ANDROID_AVD_HOME = $avdHome

$running = & $adb devices 2>$null | Select-String -Pattern "emulator-\d+\s+device"
if (-not $running) {
    Start-Process -FilePath $emulator -ArgumentList @(
        "-avd", "MangaLume_API36",
        "-no-snapshot-save",
        "-no-boot-anim",
        "-no-audio",
        "-gpu", "auto",
        "-netdelay", "none",
        "-netspeed", "full"
    ) -WindowStyle Minimized
    Write-Host "Android 16 emulator (D:\Android\avd\MangaLume_API36.avd) started. Waiting for boot..."
    & $adb wait-for-device
    do {
        Start-Sleep -Seconds 2
        $boot = (& $adb shell getprop sys.boot_completed 2>$null).Trim()
    } while ($boot -ne "1")
}

& $adb devices -l
Write-Host ("Android " + (& $adb shell getprop ro.build.version.release).Trim() + " (API " + (& $adb shell getprop ro.build.version.sdk).Trim() + ")")
