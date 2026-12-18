# 死亡リプレイの自動書き出し・自動投稿を、この PC に入れる（やり直しても大丈夫）。
# 使い方: powershell -ExecutionPolicy Bypass -File renderer\install.ps1 [-WebhookUrl <URL>] [-SshKey <秘密鍵>]
param(
    # Discord のウェブフックの URL（省略すると、まだ設定がなければ聞く）
    [string]$WebhookUrl = "",
    # 本番サーバーに入る SSH の秘密鍵（読み取りにだけ使う）
    [string]$SshKey = "C:\work\oci-ssh\mc-server.key"
)
$ErrorActionPreference = "Stop"

# 置き場所
# AppData の下にはしない（ストア版のアプリから実行すると書き込み先が振り替えられ、タスクから見えなくなる）
$Home_ = Join-Path $env:USERPROFILE ".deathclip-renderer"
$GameMods = Join-Path $Home_ "game\mods"
$Minecraft = Join-Path $env:APPDATA ".minecraft"
$Version = "fabric-loader-0.20.1-26.4.1"
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$TaskName = "DeathClipRenderer"

function Fail($message) { Write-Host "[ERROR] $message" -ForegroundColor Red; exit 1 }

# ---- 必要なものがそろっているか ----
$node = (Get-Command node -ErrorAction SilentlyContinue).Source
if (-not $node) { Fail "Node.js が見つかりません（https://nodejs.org から入れてください）" }
if (-not (Get-Command ssh -ErrorAction SilentlyContinue)) { Fail "ssh が見つかりません（Windows の「OpenSSH クライアント」を有効にしてください）" }
$jdk = Get-ChildItem "C:\Program Files\Eclipse Adoptium" -Directory -Filter "jdk-25*" -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
if (-not $jdk) { Fail "Java 25（Eclipse Adoptium の JDK 25）が見つかりません" }
$javaw = Join-Path $jdk.FullName "bin\javaw.exe"
if (-not (Test-Path (Join-Path $Minecraft "versions\$Version\$Version.json"))) { Fail "公式ランチャーで Fabric（$Version）を一度起動してください" }
$flashback = Get-ChildItem (Join-Path $Minecraft "mods") -Filter "Flashback-*.jar" | Select-Object -First 1
$fabricApi = Get-ChildItem (Join-Path $Minecraft "mods") -Filter "fabric-api-*.jar" | Select-Object -First 1
if (-not $flashback -or -not $fabricApi) { Fail "$Minecraft\mods に Flashback と Fabric API を入れてください" }
if (-not (Test-Path $SshKey)) { Fail "SSH の秘密鍵 $SshKey が見つかりません（-SshKey で指定してください）" }

# ---- MOD をビルドする（Flashback はコンパイルにだけ使い、jar には入れない） ----
Write-Host "MOD をビルドしています..."
$env:JAVA_HOME = $jdk.FullName
Push-Location (Join-Path $Here "mod")
try {
    & .\gradlew.bat build --no-daemon -q "-Pflashback_jar=$($flashback.FullName)"
    if ($LASTEXITCODE -ne 0) { Fail "MOD のビルドに失敗しました" }
} finally { Pop-Location }
$modJar = Get-ChildItem (Join-Path $Here "mod\build\libs") -Filter "deathclip-renderer-*.jar" | Select-Object -First 1

# ---- 書き出し用のゲームフォルダ（普段の .minecraft とは別）に MOD を並べる ----
New-Item -ItemType Directory -Force $GameMods, (Join-Path $Home_ "work") | Out-Null
Get-ChildItem $GameMods -Filter "*.jar" | Remove-Item -Force
Copy-Item $flashback.FullName, $fabricApi.FullName, $modJar.FullName $GameMods

# ---- 常駐プログラムを置く ----
Copy-Item (Join-Path $Here "watcher\deathclip.js") $Home_ -Force
$vbs = Join-Path $Home_ "run-hidden.vbs"
# 黒い窓を出さずに Node を起動する
@"
CreateObject("WScript.Shell").Run """$node"" ""$Home_\deathclip.js""", 0, False
"@ | Set-Content -Encoding ASCII $vbs

# ---- 設定（ウェブフックの URL はこの PC のこのファイルにだけ置く） ----
$configFile = Join-Path $Home_ "config.json"
$config = @{}
if (Test-Path $configFile) {
    (Get-Content $configFile -Raw | ConvertFrom-Json).PSObject.Properties | ForEach-Object { $config[$_.Name] = $_.Value }
}
if ($WebhookUrl) { $config.webhookUrl = $WebhookUrl }
if (-not $config.webhookUrl) {
    $config.webhookUrl = Read-Host "Discord のウェブフックの URL（チャンネルの設定 → 連携サービス → ウェブフック → URLをコピー）"
}
if ($config.webhookUrl -notmatch '^https://(discord|discordapp)\.com/api/webhooks/') { Fail "ウェブフックの URL の形が違います" }
$config.javaPath = $javaw
# Windows の ssh は、他の人も読める鍵を使わないので、自分だけが読める写しを作って使う
$keyCopy = Join-Path $Home_ "server.key"
if (Test-Path $keyCopy) { & icacls $keyCopy /grant:r "$($env:USERNAME):(F)" | Out-Null }
Copy-Item $SshKey $keyCopy -Force
& icacls $keyCopy /inheritance:r /grant:r "$($env:USERNAME):(R)" | Out-Null
$config.sshKey = $keyCopy
$config.minecraftDir = $Minecraft
$config.version = $Version
# BOM なしの UTF-8 で書く（Node が読む）
[IO.File]::WriteAllText($configFile, ($config | ConvertTo-Json), (New-Object System.Text.UTF8Encoding $false))
# 自分だけが読めるようにする
& icacls $configFile /inheritance:r /grant:r "$($env:USERNAME):(F)" | Out-Null

# ---- ログオン時に自動で起動する ----
$existing = Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
if ($existing) {
    Stop-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
    Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false
}
# 前の常駐プロセスが残っていれば止める
$lock = Join-Path $Home_ "watcher.lock"
if (Test-Path $lock) {
    $oldPid = [int](Get-Content $lock)
    $old = Get-CimInstance Win32_Process -Filter "ProcessId=$oldPid" -ErrorAction SilentlyContinue
    if ($old -and $old.CommandLine -like "*deathclip.js*") { Stop-Process -Id $oldPid -Force }
}
$action = New-ScheduledTaskAction -Execute "wscript.exe" -Argument "`"$vbs`""
$trigger = New-ScheduledTaskTrigger -AtLogOn -User "$env:USERDOMAIN\$env:USERNAME"
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -StartWhenAvailable
Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $trigger -Settings $settings -Description "死亡リプレイを動画にして Discord に投稿する" | Out-Null
Start-ScheduledTask -TaskName $TaskName

Write-Host ""
Write-Host "入れました。5 分ごとにサーバーの死亡クリップを確認します。" -ForegroundColor Green
Write-Host "ログ: $Home_\watcher.log"
