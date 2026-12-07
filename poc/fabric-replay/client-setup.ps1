# Death replay PoC: install Fabric Loader 26.3 + Fabric API + Flashback into the Minecraft client.
# Run once after the official launcher has started vanilla 26.3 at least once.
#   powershell -ExecutionPolicy Bypass -File client-setup.ps1
$ErrorActionPreference = "Stop"
# Windows PowerShell 5.1 downloads very slowly while drawing its progress bar
$ProgressPreference = "SilentlyContinue"
$mc = "26.3"
$ua = @{ "User-Agent" = "multi-hardcore-poc" }
$game = Join-Path $env:APPDATA ".minecraft"
if (-not (Test-Path "$game\launcher_profiles.json")) { throw "Start Minecraft $mc once from the official launcher first ($game not set up)" }

# Java 25+ (same lookup as start.bat)
$java = "java"
Get-ChildItem "C:\Program Files\Eclipse Adoptium" -Directory -Filter "jdk-*" -ErrorAction SilentlyContinue |
  Where-Object { $_.Name -match '^jdk-(2[5-9]|3\d)' } | ForEach-Object { if (Test-Path "$($_.FullName)\bin\java.exe") { $java = "$($_.FullName)\bin\java.exe" } }

# Fabric installer (CLI) -> adds a "fabric-loader-26.3" profile to the launcher
$installers = @(Invoke-RestMethod -Headers $ua "https://meta.fabricmc.net/v2/versions/installer")
$inst = $installers | ForEach-Object { $_ } | Where-Object { $_.stable } | Select-Object -First 1
$jar = Join-Path $env:TEMP "fabric-installer-$($inst.version).jar"
Invoke-WebRequest -Headers $ua -OutFile $jar $inst.url
& $java -jar $jar client -dir $game -mcversion $mc
if ($LASTEXITCODE -ne 0) { throw "Fabric installer failed" }

# Mods
New-Item -ItemType Directory -Force "$game\mods", "$game\flashback\replays" | Out-Null
foreach ($slug in "fabric-api", "flashback") {
  $q = 'loaders=["fabric"]&game_versions=["' + $mc + '"]'
  $v = @(Invoke-RestMethod -Headers $ua "https://api.modrinth.com/v2/project/$slug/version?$q" | ForEach-Object { $_ })
  if (-not $v) { throw "$slug has no Fabric build for $mc" }
  $f = $v[0].files | ForEach-Object { $_ } | Where-Object { $_.primary } | Select-Object -First 1
  if (-not $f) { $f = $v[0].files[0] }
  Write-Host "$slug $($v[0].version_number)"
  Get-ChildItem "$game\mods" -Filter "$slug*" -ErrorAction SilentlyContinue | Remove-Item
  Invoke-WebRequest -Headers $ua -OutFile "$game\mods\$($f.filename)" $f.url
  $hash = (Get-FileHash -Algorithm SHA512 "$game\mods\$($f.filename)").Hash.ToLower()
  if ($hash -ne $f.hashes.sha512) { throw "checksum mismatch: $($f.filename)" }
}
Write-Host "Done. In the launcher, pick the 'fabric-loader-$mc' profile and start it."
Write-Host "Replays go in: $game\flashback\replays"
