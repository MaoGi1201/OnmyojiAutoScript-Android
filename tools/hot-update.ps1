<#
.SYNOPSIS
    一键发布脚本热更新：导出 runtime -> 打包 dist/update -> 发 Gitee Release -> 同步快照提交。

.DESCRIPTION
    把原本要手工串的四步合成一条命令：
      1. tools/export-runtime.py 从 OAS 源码重新导出 oas-runtime.zip + manifest.json
      2. tools/pack-update.ps1 生成 dist/update（update.json 先写本地直链）
      3. tools/publish_gitee.py 建/复用 tag，把 URL 改写成 Gitee 直链后上传并自检
      4. 把 manifest.json / source.json 的哈希同步提交（可选推送）

    只发脚本热更、不动 APK；要发 APK 走 CI 或 build.ps1。

.EXAMPLE
    .\tools\hot-update.ps1 -Notes "修复集体任务日服任务名识别"

.EXAMPLE
    .\tools\hot-update.ps1 -DryRun

.EXAMPLE
    .\tools\hot-update.ps1 -Tag v1.0.8-jp -NoPush
#>
param(
    [string]$OasSource = "D:\PythonProgram\OnmyojiAutoScript",
    [string]$Notes = "",
    [string]$Tag = "",
    [string]$Repo = "onikiri/OnmyojiAutoScript-Android",
    [string]$GithubRepo = "MaoGi1201/OnmyojiAutoScript-Android",
    [string]$TokenFile = "$env:USERPROFILE\Desktop\令牌.txt",
    [string]$TokenName = "oasahot-update",
    [string]$Python = "",
    [switch]$DryRun,
    [switch]$NoSnapshot,
    [switch]$NoPush,
    [switch]$Force,
    [switch]$AllowDirty
)

$ErrorActionPreference = 'Stop'
# PowerShell 5.1 用控制台代码页（这里常见 936）解码原生命令的输出，git log 里的中文
# 会变成乱码并顺着 update.json 发出去，所以先把输出解码固定成 UTF-8。
try { [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false) } catch { }
$root = Split-Path -Parent $PSScriptRoot
$script:lastExit = 0
$script:lastLines = @()

function Step([string]$text) {
    Write-Host ""
    Write-Host "==> $text" -ForegroundColor Cyan
}

function Note([string]$text) {
    Write-Host "    $text" -ForegroundColor DarkGray
}

function Fail([string]$text) {
    Write-Host ""
    Write-Host "错误：$text" -ForegroundColor Red
    exit 1
}

# 原生程序（python / git）的 stderr 在 Stop 下会变成 NativeCommandError 把流程掐断，
# 这里临时降到 Continue，只用退出码判成败。
function Invoke-Native {
    param([string]$Exe, [string[]]$Arguments, [switch]$Quiet)
    $saved = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $lines = & $Exe @Arguments 2>&1
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $saved
    }
    $script:lastLines = @($lines | ForEach-Object { "$_" })
    $script:lastExit = $code
    if (-not $Quiet) {
        foreach ($line in $script:lastLines) { Write-Host "    $line" }
    }
}

function Resolve-Python {
    $candidates = @()
    if ($Python) { $candidates += $Python }
    $candidates += (Join-Path $OasSource 'toolkit\python.exe')
    $command = Get-Command python -ErrorAction SilentlyContinue
    if ($command) { $candidates += $command.Source }
    foreach ($candidate in $candidates) {
        if (-not $candidate) { continue }
        if (-not (Test-Path -LiteralPath $candidate)) { continue }
        Invoke-Native $candidate @('-c', 'import requests, hashlib, json')
        if ($script:lastExit -eq 0) { return $candidate }
    }
    Fail "找不到带 requests 的 python。用 -Python 指定，或确认 $OasSource\toolkit\python.exe 存在。"
}

Step '检查环境'
if (-not (Test-Path -LiteralPath $OasSource)) { Fail "找不到 OAS 源码目录：$OasSource" }
$exportScript = Join-Path $PSScriptRoot 'export-runtime.py'
$packScript = Join-Path $PSScriptRoot 'pack-update.ps1'
$publishScript = Join-Path $PSScriptRoot 'publish_both.py'
foreach ($script in @($exportScript, $packScript, $publishScript)) {
    if (-not (Test-Path -LiteralPath $script)) { Fail "缺少脚本：$script" }
}

$pythonExe = Resolve-Python
Note "python      $pythonExe"

$gradleText = Get-Content -LiteralPath (Join-Path $root 'app\build.gradle.kts') -Raw
$codeMatch = [regex]::Match($gradleText, 'versionCode\s*=\s*(\d+)')
$nameMatch = [regex]::Match($gradleText, 'versionName\s*=\s*"([^"]+)"')
if (-not $codeMatch.Success -or -not $nameMatch.Success) { Fail 'app/build.gradle.kts 里解析不到 versionCode / versionName' }
$appVersionCode = [int]$codeMatch.Groups[1].Value
$appVersionName = $nameMatch.Groups[1].Value
Note "APK 基线    $appVersionName ($appVersionCode)"

Invoke-Native 'git' @('-C', $OasSource, 'rev-parse', '--short=7', 'HEAD') -Quiet
if ($script:lastExit -ne 0) { Fail "$OasSource 不是 git 仓库，导出的快照会缺少 sourceCommit" }
$oasHead = ($script:lastLines | Select-Object -First 1).Trim()

Invoke-Native 'git' @('-C', $OasSource, 'log', '-1', '--format=%s') -Quiet
$oasSubject = ($script:lastLines | Select-Object -First 1).Trim()
Note "OAS 快照    fix-jp@$oasHead  $oasSubject"

Invoke-Native 'git' @('-C', $OasSource, 'status', '--porcelain') -Quiet
if ($script:lastLines.Count -gt 0) {
    # 未提交的改动会一起打进快照，等于把半成品发给用户。默认拒绝，确认要带上再加 -AllowDirty。
    $dirtyList = @($script:lastLines | Select-Object -First 10)
    if (-not $AllowDirty) {
        $joined = $dirtyList -join "`n          "
        Fail ("OAS 工作区还有未提交改动，热更会把它们一起发出去：`n          $joined`n" +
              "先 commit / stash，或确认要带上它们时加 -AllowDirty。")
    }
    Write-Host "    警告：按 -AllowDirty 带着未提交改动发布：" -ForegroundColor Yellow
    foreach ($line in $dirtyList) { Write-Host "      $line" -ForegroundColor Yellow }
}

if (-not $Tag) {
    $Tag = "v$appVersionName-runtime-$((Get-Date).ToString('yyyyMMddHHmm'))"
}
if (-not $Notes) {
    $Notes = "$oasSubject（fix-jp@$oasHead）"
}
$runtimeVersion = (Get-Date).ToString('yyyy.MM.dd.HHmm')

Note "tag         $Tag"
Note "runtime     $runtimeVersion"
Note "repo        $Repo"
Note "notes       $Notes"

$updateDir = Join-Path $root 'dist\update'
$zipPath = Join-Path $updateDir 'oas-runtime.zip'
$updateJson = Join-Path $updateDir 'update.json'

# 记下上一版 zip 的哈希：内容没变就没必要发一版新的。
$previousSha = ''
if (Test-Path -LiteralPath $updateJson) {
    try { $previousSha = (Get-Content -LiteralPath $updateJson -Raw | ConvertFrom-Json).runtimeSha256 } catch { $previousSha = '' }
}

if ($DryRun) {
    Step 'DryRun：以下命令会被执行，本次不做任何改动'
    Note "powershell -File $packScript -OasSource $OasSource -RuntimeVersion $runtimeVersion -RuntimeNotes '$Notes' -Repo $GithubRepo -AppVersion $appVersionName -AppVersionCode $appVersionCode"
    Note "$pythonExe $publishScript --tag $Tag --gitee-repo $Repo --github-repo $GithubRepo --notes '$Notes' --token-file '$TokenFile' --token-name $TokenName"
    if (-not $NoSnapshot) { Note "git commit app/src/main/assets/runtime  →  chore(runtime): 同步 fix-jp@$oasHead 快照（$Tag）" }
    exit 0
}

if (-not (Test-Path -LiteralPath $TokenFile)) {
    Fail "找不到令牌文件：$TokenFile（用 -TokenFile 指定，或 -DryRun 先看计划）"
}

Step '导出并打包（export-runtime + pack-update）'
Invoke-Native 'powershell' @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $packScript,
    '-OasSource', $OasSource, '-RuntimeVersion', $runtimeVersion, '-RuntimeNotes', $Notes,
    '-Repo', $GithubRepo, '-AppVersion', $appVersionName, '-AppVersionCode', "$appVersionCode")
if ($script:lastExit -ne 0) { Fail '打包失败，dist/update 可能不完整' }

if (-not (Test-Path -LiteralPath $zipPath)) { Fail "打包后没有 $zipPath" }
$zipSize = (Get-Item -LiteralPath $zipPath).Length
if ($zipSize -lt 10MB) {
    Fail ("oas-runtime.zip 只有 $([math]::Round($zipSize / 1KB)) KB，像是导出被中断的残包。" +
          "先手动跑 tools/export-runtime.py 看看报错。")
}
$newSha = (Get-FileHash -LiteralPath $zipPath -Algorithm SHA256).Hash.ToLowerInvariant()
Note "zip         $([math]::Round($zipSize / 1MB, 1)) MB  sha256=$($newSha.Substring(0,12))…"
if ($previousSha -and $previousSha -eq $newSha -and -not $Force) {
    Fail "脚本内容和上一版一致（sha256 相同），没有可发的内容。确实要重发加 -Force。"
}

Step "发布到双通道 Release（Gitee 备源 + GitHub 主源）：$Tag"
$publishArgs = @($publishScript, '--tag', $Tag, '--gitee-repo', $Repo, '--github-repo', $GithubRepo,
    '--notes', $Notes, '--token-file', $TokenFile, '--token-name', $TokenName)
if ($AllowDirty) { $publishArgs += '--allow-dirty' }
Invoke-Native $pythonExe $publishArgs
if ($script:lastExit -ne 0) { Fail 'publish_both.py 失败，看上面的输出（常见是 Gitee token 过期或 GitHub 凭据失效）' }

Step '校验线上解析结果'
# PS 5.1 往原生程序传参会吃掉内嵌引号，python -c 的代码里不能带双引号，
# 所以把探针写成临时脚本再执行。
$probeFile = Join-Path ([System.IO.Path]::GetTempPath()) 'oasa-verify-latest.py'
$probeCode = @'
import sys, requests
repo = sys.argv[1]
r = requests.get('https://gitee.com/api/v5/repos/%s/releases/latest' % repo, timeout=30).json()
tag = r.get('tag_name', '')
u = 'https://gitee.com/%s/releases/download/%s/update.json' % (repo, tag)
d = requests.get(u, timeout=60).json()
print(tag, d.get('runtimeVersion', ''), d.get('runtimeSha256', '')[:12])
'@
Set-Content -LiteralPath $probeFile -Value $probeCode -Encoding UTF8
Invoke-Native $pythonExe @($probeFile, $Repo)
Remove-Item -LiteralPath $probeFile -ErrorAction SilentlyContinue
if ($script:lastExit -ne 0) {
    Write-Host "    警告：回读 Gitee 失败；publish 已逐个资产校验 200，先按已发布处理。" -ForegroundColor Yellow
} else {
    $served = ($script:lastLines | Select-Object -First 1).Trim()
    $servedTag = ($served -split '\s+')[0]
    $servedSha = ($served -split '\s+')[2]
    if ($servedTag -ne $Tag) {
        Write-Host "    警告：Gitee 的 latest release 是 $servedTag，不是刚发的 $Tag。" -ForegroundColor Yellow
        Write-Host "    App 走 latest-release 解析，会拉到那个 tag 的 update.json。" -ForegroundColor Yellow
    }
    if ($servedSha -ne $newSha.Substring(0, 12)) {
        Write-Host "    警告：线上 sha（$servedSha）与本次产物（$($newSha.Substring(0, 12))）不一致，可能命中 CDN 缓存。" -ForegroundColor Yellow
    }
}

if (-not $NoSnapshot) {
    Step '同步快照元数据'
    Invoke-Native 'git' @('-C', $root, 'status', '--porcelain', '--', 'app/src/main/assets/runtime') -Quiet
    if ($script:lastLines.Count -gt 0) {
        Invoke-Native 'git' @('-C', $root, 'add', 'app/src/main/assets/runtime/manifest.json', 'app/src/main/assets/runtime/source.json')
        if ($script:lastExit -ne 0) { Fail 'git add 失败' }
        Invoke-Native 'git' @('-C', $root, 'commit', '-m', "chore(runtime): 同步 fix-jp@$oasHead 快照（$Tag）")
        if ($script:lastExit -ne 0) { Fail 'git commit 失败' }
        if (-not $NoPush) {
            Invoke-Native 'git' @('-C', $root, 'push', 'origin', 'HEAD')
            if ($script:lastExit -ne 0) { Write-Host '    推送失败，提交已在本地，稍后手动 git push' -ForegroundColor Yellow }
        }
    } else {
        Note '快照元数据没有变化，跳过提交'
    }
}

Step '完成'
Write-Host "    release     https://github.com/$GithubRepo/releases/tag/$Tag （主源）" -ForegroundColor Green
Write-Host "    更新源      https://github.com/$GithubRepo/releases/latest/download/update.json" -ForegroundColor Green
Write-Host "    备源        https://gitee.com/$Repo/releases/tag/$Tag" -ForegroundColor Green
Write-Host "    手机        设置 -> 检查更新 -> 下载 -> 重启应用后生效" -ForegroundColor Green
Write-Host "    回滚        旧版本脚本在 App 里会保留上一份 runtime，出问题在设置里回退或装回上一版 APK" -ForegroundColor DarkGray
