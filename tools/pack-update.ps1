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
# 导出脚本的 SyntaxWarning 走 stderr，在 $ErrorActionPreference='Stop' 下会变成
# NativeCommandError 把流程掐断，留下一个只写了一半的 oas-runtime.zip。这里改成
# 合流输出、只用退出码判成败，导完还要确认包体大小，避免拿残包继续打包。
$exportErrorAction = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
$exportLog = & python (Join-Path $PSScriptRoot 'export-runtime.py') --source $OasSource 2>&1 | Out-String
$ErrorActionPreference = $exportErrorAction
if ($LASTEXITCODE -ne 0) { throw "导出 oas-runtime.zip 失败：$exportLog" }
$zipPath = Join-Path $root 'app\src\main\assets\runtime\oas-runtime.zip'
if (-not (Test-Path -LiteralPath $zipPath)) { throw "导出后找不到 $zipPath" }
$zipSize = (Get-Item -LiteralPath $zipPath).Length
if ($zipSize -lt 10MB) { throw "oas-runtime.zip 只有 $zipSize 字节，导出不完整：$exportLog" }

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
