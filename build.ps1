param([string]$JavaHome, [string]$SdkPath, [switch]$Install, [string]$Serial, [string]$PythonExecutable, [switch]$Release, [string]$OasSource, [switch]$SkipRuntime)
$ErrorActionPreference = 'Stop'
$taskRoot = $PSScriptRoot
if (-not $JavaHome) { $JavaHome = $env:JAVA_HOME }
if (-not $JavaHome) {
    $taskStudio = Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*','HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*' -ErrorAction SilentlyContinue |
        Where-Object { $_.DisplayName -eq 'Android Studio' } | Select-Object -First 1
    if ($taskStudio.UninstallString) { $JavaHome = Join-Path (Split-Path $taskStudio.UninstallString.Trim('"')) 'jbr' }
}
if (-not $JavaHome -or -not (Test-Path (Join-Path $JavaHome 'bin\java.exe'))) { throw '请通过 -JavaHome 指定 JDK 25（可使用 Android Studio 的 jbr 目录）' }
if (-not $SdkPath) { $SdkPath = $env:ANDROID_HOME }
if (-not $SdkPath) { $SdkPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (-not (Test-Path $SdkPath)) { throw '请通过 -SdkPath 指定 Android SDK' }
$env:JAVA_HOME = $JavaHome
$env:PYTHONDONTWRITEBYTECODE = '1'
# oas-runtime.zip is gitignored and rebuilt by tools/export-runtime.py. A stale
# snapshot silently ships an old OAS engine, so check freshness and re-export
# automatically before compiling (-SkipRuntime keeps the previous manual flow).
if (-not $SkipRuntime) {
    $taskPython = $PythonExecutable
    if (-not $taskPython) {
        $taskCandidate = Join-Path (Split-Path $taskRoot -Parent) 'OnmyojiAutoScript\toolkit\python.exe'
        $taskPython = if (Test-Path -LiteralPath $taskCandidate) { $taskCandidate } else { 'python' }
    }
    if (-not $OasSource) {
        $OasSource = if ($env:OASA_OAS_SOURCE) { $env:OASA_OAS_SOURCE } else { Join-Path (Split-Path $taskRoot -Parent) 'OnmyojiAutoScript' }
    }
    $taskRuntimeZip = Join-Path $taskRoot 'app\src\main\assets\runtime\oas-runtime.zip'
    if (Test-Path -LiteralPath (Join-Path $OasSource 'script.py')) {
        # check-runtime 用 stderr 报 stale，在 Stop 下会中断脚本，这里只按退出码判。
        $taskSavedEap = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        try {
            & $taskPython (Join-Path $taskRoot 'tools\check-runtime.py') --source $OasSource --quiet
            if ($LASTEXITCODE -ne 0) {
                Write-Host "运行时包缺失或过期，重新导出: $OasSource"
                & $taskPython (Join-Path $taskRoot 'tools\export-runtime.py') --source $OasSource
                if ($LASTEXITCODE -ne 0) { throw '运行时导出失败' }
            }
        } finally { $ErrorActionPreference = $taskSavedEap }
    } elseif (-not (Test-Path -LiteralPath $taskRuntimeZip)) {
        throw "未找到 OAS 源目录（$OasSource）且缺少运行时包，请通过 -OasSource 指定 OAS 仓库"
    } else {
        Write-Warning "未找到 OAS 源目录（$OasSource），跳过运行时新鲜度检查（使用现有 oas-runtime.zip）"
    }
}
& (Join-Path $taskRoot 'tools\build-frames.ps1') -NdkPath (Join-Path $taskRoot '.toolchains\android-ndk-r27d')
$taskSdkValue = $SdkPath.Replace('\', '/').Replace(':', '\:')
[System.IO.File]::WriteAllText((Join-Path $taskRoot 'local.properties'), "sdk.dir=$taskSdkValue`r`n", (New-Object System.Text.UTF8Encoding $false))
$taskCatalog = Get-Content -LiteralPath (Join-Path $taskRoot 'app\src\main\assets\oas\catalog.json') -Raw -Encoding utf8 | ConvertFrom-Json
foreach ($taskRule in $taskCatalog.rules) {
    $taskAsset = Join-Path $taskRoot ('app\src\main\assets\oas\' + $taskRule.file)
    if ((Get-FileHash -LiteralPath $taskAsset -Algorithm SHA256).Hash -ne $taskRule.sha256) { throw "OAS 素材校验失败: $($taskRule.id)" }
}
foreach ($taskModel in $taskCatalog.models) {
    $taskAsset = Join-Path $taskRoot ('app\src\main\assets\oas\' + $taskModel.file)
    if ((Get-FileHash -LiteralPath $taskAsset -Algorithm SHA256).Hash -ne $taskModel.sha256) { throw "OCR 模型校验失败: $($taskModel.file)" }
}
$taskVariant = if ($Release) { 'release' } else { 'debug' }
$taskAssemble = if ($Release) { ':app:assembleRelease' } else { ':app:assembleDebug' }
$taskGradleArgs=@('-p',$taskRoot,$taskAssemble,':app:testDebugUnitTest',':app:lintDebug','--console=plain','--no-daemon')
if($PythonExecutable){$taskGradleArgs+="-PpythonExecutable=$PythonExecutable"}
# gradlew 的 javac 警告走 stderr，在 Stop 下会变成 NativeCommandError 中断后续
# 复制 dist 的步骤；这里临时降为 Continue，只按退出码判成败。
$taskSavedEap = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
try { & (Join-Path $taskRoot 'gradlew.bat') @taskGradleArgs } finally { $ErrorActionPreference = $taskSavedEap }
if ($LASTEXITCODE -ne 0) { throw 'Android 构建或检查失败' }
$taskApk = Join-Path $taskRoot "app\build\outputs\apk\$taskVariant\app-$taskVariant.apk"
Write-Host "APK: $taskApk"
$taskMetadata = Get-Content -LiteralPath (Join-Path $taskRoot "app\build\outputs\apk\$taskVariant\output-metadata.json") -Raw -Encoding utf8 | ConvertFrom-Json
$taskVersion = $taskMetadata.elements[0].versionName
if ($taskVersion -notmatch '^[0-9]+\.[0-9]+\.[0-9]+(?:[-A-Za-z0-9.]*)$') { throw 'APK 版本号格式无效，未生成分发文件' }
$taskDist = Join-Path $taskRoot 'dist'
New-Item -ItemType Directory -Path $taskDist -Force | Out-Null
$taskDistribution = if ($Release) { Join-Path $taskDist "OASA-$taskVersion.apk" } else { Join-Path $taskDist "OASA-$taskVersion-debug.apk" }
Copy-Item -LiteralPath $taskApk -Destination $taskDistribution -Force
$taskDigest = (Get-FileHash -LiteralPath $taskDistribution -Algorithm SHA256).Hash.ToLowerInvariant()
Set-Content -LiteralPath "$taskDistribution.sha256" -Value "$taskDigest  $(Split-Path -Leaf $taskDistribution)" -Encoding ascii
Write-Host "Distribution: $taskDistribution"
if ($Install) {
    if (-not $Serial) { throw '-Install 需要显式指定 -Serial，以免安装到错误设备' }
    & (Join-Path $SdkPath 'platform-tools\adb.exe') -s $Serial install -r $taskApk
    if ($LASTEXITCODE -ne 0) { throw 'APK 安装失败' }
}
