# 死亡リプレイの自動書き出し・自動投稿を、この PC から外す。
# 使い方: powershell -ExecutionPolicy Bypass -File renderer\uninstall.ps1 [-Purge]
param(
    # 設定（ウェブフックの URL）・ログ・手元の録画と動画も消す
    [switch]$Purge
)
$ErrorActionPreference = "Stop"
# AppData の下にはしない（ストア版のアプリから実行すると書き込み先が振り替えられ、タスクから見えなくなる）
$Home_ = Join-Path $env:USERPROFILE ".deathclip-renderer"
$TaskName = "DeathClipRenderer"

# 自動起動をやめる
if (Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue) {
    Stop-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
    Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false
    Write-Host "自動起動を外しました"
}
# 動いている常駐プロセスを止める
$lock = Join-Path $Home_ "watcher.lock"
if (Test-Path $lock) {
    $oldPid = [int](Get-Content $lock)
    $old = Get-CimInstance Win32_Process -Filter "ProcessId=$oldPid" -ErrorAction SilentlyContinue
    if ($old -and $old.CommandLine -like "*deathclip.js*") { Stop-Process -Id $oldPid -Force; Write-Host "常駐プロセスを止めました" }
    Remove-Item $lock -Force
}
if ($Purge -and (Test-Path $Home_)) {
    Remove-Item $Home_ -Recurse -Force
    Write-Host "$Home_ を消しました"
} else {
    Write-Host "設定・ログ・動画は $Home_ に残しています（消すときは -Purge）"
}
