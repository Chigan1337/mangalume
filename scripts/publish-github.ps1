<#
.SYNOPSIS
Publishes a MangaLume release APK to GitHub Releases (Chigan1337/mangalume).

.DESCRIPTION
Usage (PowerShell 5.1+):
  powershell -ExecutionPolicy Bypass -File scripts\publish-github.ps1 -Version 0.2.0
  powershell -ExecutionPolicy Bypass -File scripts\publish-github.ps1 -Version 0.2.0 -SkipBuild
  powershell -ExecutionPolicy Bypass -File scripts\publish-github.ps1 -Version 0.2.0 -Notes "Highlights"

Steps:
  1. commits pending changes (if any) with message "MangaLume <version>",
  2. verifies dist/MangaLume-<version>-release.apk,
  3. creates and pushes tag v<version>,
  4. creates the GitHub release with the APK attached (or re-uploads it with --clobber),
  5. prints the release URL.

The script never runs Gradle or cargo. Build the APK first:
  powershell -ExecutionPolicy Bypass -File scripts\build-rust.ps1 -Profile release
  .\gradlew.bat :app:assembleRelease
  Copy-Item app\build\outputs\apk\release\app-release.apk dist\MangaLume-0.2.0-release.apk
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$Version,

    [string]$Notes = "",

    [switch]$SkipBuild
)

$ErrorActionPreference = "Stop"

$Repo = "Chigan1337/mangalume"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $Root

function Resolve-Gh {
    $cmd = Get-Command gh -ErrorAction SilentlyContinue
    if ($null -ne $cmd -and -not [string]::IsNullOrWhiteSpace($cmd.Source)) {
        return $cmd.Source
    }
    $fallback = "C:\Users\Administrator\tools\gh\bin\gh.exe"
    if (Test-Path -LiteralPath $fallback) {
        return $fallback
    }
    throw "GitHub CLI (gh) not found on PATH or at $fallback."
}

$script:Gh = Resolve-Gh

function Invoke-Gh {
    param(
        [string[]]$GhArgs,
        [switch]$AllowFail
    )
    # Native tools may write warnings to stderr; never let that abort the script.
    $previous = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $raw = & $script:Gh @GhArgs 2>&1
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    $lines = @()
    foreach ($item in @($raw)) {
        if ($null -ne $item) { $lines += [string]$item }
    }
    if ($code -ne 0 -and -not $AllowFail) {
        $joined = $lines -join [Environment]::NewLine
        throw ("gh " + ($GhArgs -join " ") + " failed (exit $code):" + [Environment]::NewLine + $joined)
    }
    return [pscustomobject]@{ Code = $code; Lines = $lines }
}

Write-Host "Using gh: $($script:Gh)"
Write-Host "Repository: $Repo"

# ------------------------------------------------------------------ arguments
$Version = $Version.Trim()
if ($Version.StartsWith("v") -or $Version.StartsWith("V")) {
    $Version = $Version.Substring(1)
}
if ($Version -notmatch '^\d+\.\d+\.\d+([-.+][0-9A-Za-z.+-]+)?$') {
    throw "Version must look like 0.2.0 (got '$Version')."
}
$Tag = "v$Version"
$Title = "MangaLume $Version"
$Apk = Join-Path $Root ("dist\MangaLume-" + $Version + "-release.apk")
if ([string]::IsNullOrWhiteSpace($Notes)) {
    $Notes = $Title
}

# ------------------------------------------------------------------ gh auth
$auth = Invoke-Gh -GhArgs @("auth", "status") -AllowFail
if ($auth.Code -ne 0) {
    $details = $auth.Lines -join [Environment]::NewLine
    throw ("gh is not authenticated. Run: `"$($script:Gh)`" auth login" + [Environment]::NewLine + $details)
}

# --------------------------------------------------------- version sanity check
$gradleFile = Join-Path $Root "app\build.gradle.kts"
if (Test-Path -LiteralPath $gradleFile) {
    $gradleText = [System.IO.File]::ReadAllText($gradleFile)
    $pattern = 'versionName\s*=\s*"' + [regex]::Escape($Version) + '"'
    if ($gradleText -notmatch $pattern) {
        Write-Warning "app/build.gradle.kts versionName does not match $Version; publishing the existing APK anyway."
    }
}

# ------------------------------------------------------------- 1. git worktree
$statusLines = @(& git status --porcelain)
if ($LASTEXITCODE -ne 0) { throw "git status failed." }
$dirty = $false
if ($statusLines.Count -gt 0 -and -not [string]::IsNullOrWhiteSpace(($statusLines -join ""))) {
    $dirty = $true
}
if ($dirty) {
    Write-Host "Working tree has pending changes - committing them..."
    & git add -A
    if ($LASTEXITCODE -ne 0) { throw "git add -A failed." }
    & git commit -m $Title
    if ($LASTEXITCODE -ne 0) { throw "git commit failed." }
} else {
    Write-Host "Working tree is clean."
}

# ------------------------------------------------------------------ 2. APK check
if (-not (Test-Path -LiteralPath $Apk -PathType Leaf)) {
    if ($SkipBuild) {
        throw "APK not found: $Apk. Build it first, then rerun without -SkipBuild (or copy the APK into dist\)."
    }
    $instructions = @(
        "APK not found: $Apk",
        "Build it first:",
        "  1. powershell -ExecutionPolicy Bypass -File scripts\build-rust.ps1 -Profile release",
        "  2. .\gradlew.bat :app:assembleRelease",
        "  3. Copy-Item app\build\outputs\apk\release\app-release.apk dist\MangaLume-$Version-release.apk",
        "Then rerun this script (add -SkipBuild if the APK is already built)."
    ) -join [Environment]::NewLine
    throw $instructions
}
$apkSize = (Get-Item -LiteralPath $Apk).Length
if ($apkSize -le 0L) {
    throw "APK is empty: $Apk"
}
Write-Host ("APK: {0} ({1:N1} MB)" -f $Apk, ($apkSize / 1MB))

# ------------------------------------------------------------ 3. tag and push
$existingTag = & git rev-parse -q --verify ("refs/tags/" + $Tag)
$tagCode = $LASTEXITCODE
if ($tagCode -eq 0 -and -not [string]::IsNullOrWhiteSpace(($existingTag -join ""))) {
    Write-Host "Tag $Tag already exists locally."
} else {
    & git tag -a $Tag -m $Title
    if ($LASTEXITCODE -ne 0) { throw "git tag $Tag failed." }
    Write-Host "Created tag $Tag."
}

$branchRaw = & git rev-parse --abbrev-ref HEAD
$branch = ""
if ($null -ne $branchRaw) { $branch = ([string]($branchRaw | Select-Object -First 1)).Trim() }
if ($branch -ne "" -and $branch -ne "HEAD") {
    Write-Host "Pushing branch $branch to origin..."
    & git push origin $branch
    if ($LASTEXITCODE -ne 0) { throw "git push origin $branch failed." }
} else {
    Write-Host "Detached HEAD - skipping branch push."
}
Write-Host "Pushing tag $Tag to origin..."
& git push origin $Tag
if ($LASTEXITCODE -ne 0) { throw "git push origin $Tag failed." }

# --------------------------------------------------------- 4. GitHub release
$existingRelease = Invoke-Gh -GhArgs @("release", "view", $Tag, "--repo", $Repo) -AllowFail
if ($existingRelease.Code -eq 0) {
    Write-Host "Release $Tag already exists - uploading APK with --clobber..."
    Invoke-Gh -GhArgs @("release", "upload", $Tag, $Apk, "--repo", $Repo, "--clobber") | Out-Null
} else {
    Write-Host "Creating GitHub release $Tag..."
    Invoke-Gh -GhArgs @("release", "create", $Tag, $Apk, "--repo", $Repo, "--title", $Title, "--notes", $Notes) | Out-Null
}

# ------------------------------------------------------------ 5. release URL
$published = Invoke-Gh -GhArgs @("release", "view", $Tag, "--repo", $Repo, "--json", "url")
$url = ""
$jsonText = ($published.Lines -join "`n").Trim()
if ($jsonText -ne "") {
    try {
        $info = $jsonText | ConvertFrom-Json
        if ($null -ne $info.url) { $url = [string]$info.url }
    } catch {
        $url = $jsonText
    }
}
if ($url -eq "") { $url = "https://github.com/$Repo/releases/tag/$Tag" }

Write-Host "Release published: $url"
Write-Host "APK asset: MangaLume-$Version-release.apk"
