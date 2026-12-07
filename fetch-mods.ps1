# Download the files listed in mods.lock (Fabric server launcher and mods) and check their SHA-512.
# Already downloaded files with the right checksum are kept. Mods of an older version are removed.
#   powershell -ExecutionPolicy Bypass -File fetch-mods.ps1 [-Lock mods.lock] [-Dir <server folder>]
param([string]$Lock = (Join-Path $PSScriptRoot "mods.lock"), [string]$Dir = $PSScriptRoot)
$ErrorActionPreference = "Stop"
# Windows PowerShell 5.1 downloads very slowly while drawing its progress bar
$ProgressPreference = "SilentlyContinue"
$ua = @{ "User-Agent" = "multi-hardcore-build" }

foreach ($line in Get-Content $Lock) {
  if ($line -match '^\s*(#|$)') { continue }
  $name, $sha, $url = $line -split '\s+'
  $dest = Join-Path $Dir $name
  New-Item -ItemType Directory -Force (Split-Path $dest) | Out-Null
  if ((Test-Path $dest) -and (Get-FileHash -Algorithm SHA512 $dest).Hash.ToLower() -eq $sha) { continue }
  # Remove other versions of the same mod (e.g. mods\lithium-fabric-*.jar)
  $stem = ($name -split '[-_]\d')[0]
  if ($name -like "mods/*") {
    Get-ChildItem (Split-Path $dest) -Filter "$(Split-Path $stem -Leaf)*.jar" -ErrorAction SilentlyContinue |
      Where-Object { $_.Name -ne (Split-Path $dest -Leaf) } | Remove-Item
  }
  Write-Host "Downloading $name"
  Invoke-WebRequest -Headers $ua -OutFile $dest $url
  $got = (Get-FileHash -Algorithm SHA512 $dest).Hash.ToLower()
  if ($got -ne $sha) {
    Remove-Item $dest
    throw "Checksum mismatch: $name"
  }
}
