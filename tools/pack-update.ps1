param(
    [string]$OasSource = "D:\PythonProgram\OnmyojiAutoScript",
    [string]$RuntimeVersion = (Get-Date -Format "yyyy.MM.dd.HHmm"),
    [string]$RuntimeNotes = "同步上游 OAS 任务与资源更新",
    [string]$Repo = "onikiri/OnmyojiAutoScript-Android",
    [string]$AppVersion = "1.0.0",
    [int]$AppVersionCode = 10,
    [string]$ApkPath = ""
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
python (Join-Path $PSScriptRoot 'export-runtime.py') --source $OasSource
if ($LASTEXITCODE -ne 0) { throw '导出 oas-runtime.zip 失败' }

$assetDir = Join-Path $root 'app\src\main\assets\runtime'
$outDir = Join-Path $root 'dist\update'
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

$zipSrc = Join-Path $assetDir 'oas-runtime.zip'
$manifestSrc = Join-Path $assetDir 'manifest.json'
Copy-Item -Force $zipSrc (Join-Path $outDir 'oas-runtime.zip')
Copy-Item -Force $manifestSrc (Join-Path $outDir 'manifest.json')

$sha = (Get-FileHash -LiteralPath $zipSrc -Algorithm SHA256).Hash.ToLowerInvariant()
$base = "https://github.com/$Repo/releases/latest/download"
$apkUrl = ""
$apkSha = ""
$apkSize = 0
if ($ApkPath) {
    $apkFile = Get-Item -LiteralPath $ApkPath
    if (-not $apkFile) { throw "找不到 APK：$ApkPath" }
    $apkSha = (Get-FileHash -LiteralPath $apkFile.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    $apkSize = $apkFile.Length
    $apkName = [System.Uri]::EscapeDataString($apkFile.Name)
    $apkUrl = "$base/$apkName"
}
$payload = [ordered]@{
    runtimeVersion     = $RuntimeVersion
    runtimeArchiveUrl  = "$base/oas-runtime.zip"
    runtimeSha256      = $sha
    runtimeManifestUrl = "$base/manifest.json"
    runtimeNotes       = $RuntimeNotes
    appVersion         = $AppVersion
    appVersionCode     = $AppVersionCode
    apkUrl             = $apkUrl
    apkSha256          = $apkSha
    apkSize            = $apkSize
    appDownloadUrl     = if ($apkUrl) { $apkUrl } else { "https://github.com/$Repo/releases" }
    appNotes           = ""
}
$jsonText = $payload | ConvertTo-Json -Depth 4
[System.IO.File]::WriteAllText((Join-Path $outDir 'update.json'), $jsonText + "`n", (New-Object System.Text.UTF8Encoding $false))

Write-Host "Update bundle ready in: $outDir"
Write-Host "  - update.json"
Write-Host "  - oas-runtime.zip (sha256=$sha)"
Write-Host "  - manifest.json"
Write-Host "Upload these 3 files to GitHub Release: https://github.com/$Repo/releases"
