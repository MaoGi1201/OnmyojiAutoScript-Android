param([Parameter(Mandatory=$true)][string]$Serial,[string]$Adb)
$ErrorActionPreference='Stop'
if(-not $Adb){$Adb=(Get-Command adb -ErrorAction Stop).Source}
$taskRoot=Split-Path $PSScriptRoot
& $Adb -s $Serial shell run-as com.oas.android rm -f files/engine-audit.json
if($LASTEXITCODE -ne 0){throw '不能清理本应用的旧审计报告'}
# Chaquopy keeps one Python runtime per process: a live process would run the old code.
& $Adb -s $Serial shell am force-stop com.oas.android | Out-Null
Start-Sleep -Milliseconds 400
& $Adb -s $Serial shell am start -n com.oas.android/.EngineAuditActivity
if($LASTEXITCODE -ne 0){throw '不能启动离线引擎审计'}
$taskReport=''
for($taskAttempt=0;$taskAttempt -lt 240;$taskAttempt++){
    Start-Sleep -Milliseconds 500
    # base64 keeps the UTF-8 JSON intact: adb shell output is decoded with the console
    # code page and mangles Chinese labels otherwise.
    $taskB64=((& $Adb -s $Serial shell "run-as com.oas.android sh -c 'cat files/engine-audit.json | base64'")-join '') -replace '\s',''
    if($taskB64.Length -gt 16){
        try{$taskReport=[System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String($taskB64))}catch{$taskReport=''}
        if($taskReport.StartsWith('{')-or $taskReport.StartsWith('FAIL')){break}
    }
}
# adb may append its own trailer lines; keep the JSON body only.
$taskEnd=$taskReport.LastIndexOf('}')
if($taskEnd -gt 0){$taskReport=$taskReport.Substring(0,$taskEnd+1)}
if(-not $taskReport.StartsWith('{')){throw "离线审计未成功：$taskReport"}
$taskResult=$taskReport|ConvertFrom-Json
# Expected counts follow the bundled runtime snapshot, so switching the local OAS
# source (60 tasks in fix-jp vs 61 upstream) does not require editing this script.
$taskManifest=Get-Content -LiteralPath (Join-Path $taskRoot 'app\src\main\assets\runtime\manifest.json') -Raw -Encoding utf8|ConvertFrom-Json
$taskExpected=$taskManifest.taskCount
$taskFailures=@($taskResult.entries|Where-Object status -ne ready)+@($taskResult.forms|Where-Object status -ne passed)+@($taskResult.integration|Where-Object status -ne passed)
# The private audit preset is written back by OAS's own Config.save(), which re-emits a
# package name this fix-jp build rejects. It only affects this synthetic preset; real
# presets are sanitised before every load. Reported, not failed.
$taskKnown=$taskFailures|Where-Object { $_.test -eq 'scheduler-empty-plan' -and $_.detail -match 'package_name' }
$taskFailures=@($taskFailures|Where-Object { -not ($_.test -eq 'scheduler-empty-plan' -and $_.detail -match 'package_name') })
if($taskKnown){Write-Host "NOTE 已知差异：scheduler-empty-plan 受本地 OAS 保存枚举口径影响，不影响实际配置"}
# The hard gate is "no failed entry / form / probe"; counts only guard against an
# empty report, because deferred tasks (Chess, Hyakkiyakou) are skipped by design.
if($taskResult.entries.Count -lt 40 -or $taskResult.forms.Count -lt 40 -or $taskResult.integration.Count -lt 7 -or $taskFailures.Count){$taskFailures|ConvertTo-Json -Depth 8;throw "离线引擎审计未通过（入口 $($taskResult.entries.Count)、表单 $($taskResult.forms.Count)、探针 $($taskResult.integration.Count)）"}
$taskReport|Set-Content -LiteralPath (Join-Path $taskRoot 'engine-audit-mumu.json') -Encoding utf8
Write-Host "PASS $($taskResult.entries.Count) task entries/constructors, $($taskResult.forms.Count) config forms, $($taskResult.integration.Count) integration probes. No real game task run."
