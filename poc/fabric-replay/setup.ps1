# Death replay PoC: Fabric 26.4 test server with ServerReplay (Flashback format).
# Builds a separate test server in the given folder (default: .\server). Does not touch the real server.
#   powershell -ExecutionPolicy Bypass -File setup.ps1 [-Dir <folder>]
param([string]$Dir = (Join-Path $PSScriptRoot "server"))
$ErrorActionPreference = "Stop"
# Windows PowerShell 5.1 downloads very slowly while drawing its progress bar
$ProgressPreference = "SilentlyContinue"
$mc = "26.4"
$ua = @{ "User-Agent" = "multi-hardcore-poc" }

New-Item -ItemType Directory -Force "$Dir\mods", "$Dir\config\server-replay" | Out-Null

# Fabric server launcher (latest loader and stable installer for this Minecraft version)
$loader = (Invoke-RestMethod -Headers $ua "https://meta.fabricmc.net/v2/versions/loader/$mc")[0].loader.version
# Windows PowerShell 5.1 passes a JSON array down the pipeline as one object, so unroll it with @() first
$installers = @(Invoke-RestMethod -Headers $ua "https://meta.fabricmc.net/v2/versions/installer")
$installer = ($installers | ForEach-Object { $_ } | Where-Object { $_.stable } | Select-Object -First 1).version
if (-not $installer) { throw "Fabric installer version not found" }
Write-Host "Fabric loader $loader / installer $installer"
Invoke-WebRequest -Headers $ua -OutFile "$Dir\fabric-server.jar" "https://meta.fabricmc.net/v2/versions/loader/$mc/$loader/$installer/server/jar"

# Mods from Modrinth: newest Fabric build for this Minecraft version
foreach ($slug in "fabric-api", "fabric-language-kotlin", "server-replay") {
  $q = 'loaders=["fabric"]&game_versions=["' + $mc + '"]'
  $v = @(Invoke-RestMethod -Headers $ua "https://api.modrinth.com/v2/project/$slug/version?$q" | ForEach-Object { $_ })
  if (-not $v) { throw "$slug has no Fabric build for $mc" }
  $f = $v[0].files | ForEach-Object { $_ } | Where-Object { $_.primary } | Select-Object -First 1
  if (-not $f) { $f = $v[0].files[0] }
  Write-Host "$slug $($v[0].version_number)"
  Get-ChildItem "$Dir\mods" -Filter "$slug*" -ErrorAction SilentlyContinue | Remove-Item
  Invoke-WebRequest -Headers $ua -OutFile "$Dir\mods\$($f.filename)" $f.url
  $hash = (Get-FileHash -Algorithm SHA512 "$Dir\mods\$($f.filename)").Hash.ToLower()
  if ($hash -ne $f.hashes.sha512) { throw "checksum mismatch: $($f.filename)" }
}

Copy-Item -Force "$PSScriptRoot\server-replay-config.json" "$Dir\config\server-replay\config.json"
if (-not (Test-Path "$Dir\server.properties")) { Copy-Item "$PSScriptRoot\server.properties" "$Dir\server.properties" }
if (-not (Test-Path "$Dir\eula.txt")) {
  $ok = Read-Host "Agree to the Minecraft EULA (https://aka.ms/MinecraftEULA)? [y/N]"
  if ($ok -eq "y") { Set-Content -Encoding ascii "$Dir\eula.txt" "eula=true" }
}
Copy-Item -Force "$PSScriptRoot\start.bat" "$Dir\start.bat"
Write-Host "Done. Start with: $Dir\start.bat  (connect to localhost:25567)"
