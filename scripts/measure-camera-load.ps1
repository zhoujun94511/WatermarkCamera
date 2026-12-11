<#
.SYNOPSIS
  Measure steady-state CPU load of the camera screen (app + camera HAL + surfaceflinger + GNSS).

  Runs on Windows PowerShell 5.1 and on PowerShell 7 (pwsh) for Windows, macOS and Linux.

.EXAMPLE
  .\scripts\measure-camera-load.ps1 -Serial 83fc400c -Install
  pwsh ./scripts/measure-camera-load.ps1 -Serial 83fc400c -Install          # macOS / Linux
  .\scripts\measure-camera-load.ps1 -Serial 83fc400c -Package com.android.camera   # baseline: any already-open camera
#>
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [switch]$Install,
    [string]$Apk,
    [int]$WarmupSec = 30,
    [int]$Samples = 5,
    [string]$Package = 'com.workstamp.camera'
)

$ErrorActionPreference = 'Continue'
$Root = Split-Path -Parent $PSScriptRoot
if (-not $Apk) { $Apk = Join-Path $Root 'app/build/outputs/apk/debug/app-debug.apk' }

function Sh { & adb -s $Serial shell @args 2>&1 | ForEach-Object { "$_" } }

if ($Package -eq 'com.workstamp.camera') {
    if ($Install) { & adb -s $Serial install -r -g $Apk | Select-Object -Last 1 }
    Sh am force-stop $Package | Out-Null
    Sh monkey -p $Package -c android.intent.category.LAUNCHER 1 | Out-Null
}
Write-Host "warmup ${WarmupSec}s ..."
Start-Sleep $WarmupSec

$groups = [ordered]@{
    'camera-hal'     = 'camera\.provider|android\.hardware\.camera'
    'surfaceflinger' = 'surfaceflinger'
    'app'            = [regex]::Escape($Package)
    'gnss'           = 'gnss'
}
$acc = @{}
foreach ($k in $groups.Keys) { $acc[$k] = New-Object System.Collections.ArrayList }

$out = Sh top -b -n ($Samples + 1) -d 3 -o 'PID,%CPU,NAME'
# top prints one block per iteration; the first block averages since boot, so skip it
$block = -1
$sums = @{}
foreach ($line in $out) {
    if ($line -match '^\s*Tasks:') {
        if ($block -ge 1) { foreach ($k in $groups.Keys) { [void]$acc[$k].Add([double]$sums[$k]) } }
        $block++
        foreach ($k in $groups.Keys) { $sums[$k] = 0.0 }
        continue
    }
    if ($block -lt 1) { continue }
    $m = [regex]::Match($line, '^\s*\d+\s+([\d.]+)\s+(\S+)')
    if (-not $m.Success) { continue }
    foreach ($k in $groups.Keys) {
        if ($m.Groups[2].Value -match $groups[$k]) { $sums[$k] += [double]$m.Groups[1].Value }
    }
}
if ($block -ge 1) { foreach ($k in $groups.Keys) { [void]$acc[$k].Add([double]$sums[$k]) } }

Write-Host "== $Serial  package=$Package  samples=$($acc['app'].Count)"
foreach ($k in $groups.Keys) {
    $vals = $acc[$k]
    if ($vals.Count -eq 0) { continue }
    $avg = [math]::Round(($vals | Measure-Object -Average).Average, 1)
    Write-Host ("  {0,-15} avg={1,6}%   samples={2}" -f $k, $avg, (($vals | ForEach-Object { [math]::Round($_, 0) }) -join ','))
}

$cam = Sh dumpsys media.camera
$dims = @($cam | Select-String 'Dims:' | ForEach-Object { $_.Line.Trim() -replace 'Dims: ', '' -replace ', dataspace.*', '' }) -join ' | '
Write-Host "  streams: $dims"
$temp = (Sh dumpsys battery | Select-String 'temperature').Line -replace '\D', ''
if ($temp) { Write-Host ("  battery temp: {0:N1} C" -f ([double]$temp / 10)) }
