<#
.SYNOPSIS
  Real-device check that location still works when Baidu is broken (debug APK only).

.DESCRIPTION
  Uses the debug-only BaiduFaultInjector broadcast to simulate, one cold start each:
    ak_invalid, unreachable, no_ak, quota_exceeded  -> address must come from a non-Baidu fallback
    network off (wifi + mobile data disabled)         -> address must come from offline city data
  No real Baidu request is sent in any fault mode. The location cache is backed up inside the app's
  private storage, cleared per scenario to force a fresh reverse geocode, and restored at the end.
  Addresses are never written to the console or the report; only the source name and length are.
  Takes no photos. Report: build/verify/<serial>/location-fallback.txt

  Runs on Windows PowerShell 5.1 and on PowerShell 7 (pwsh) for Windows, macOS and Linux.

.EXAMPLE
  .\scripts\verify-location-fallback.ps1 -Serial AEFG026323003230
  pwsh ./scripts/verify-location-fallback.ps1 -Serial AEFG026323003230   # macOS / Linux
#>
param(
    [string]$Serial,
    [string]$Apk,
    [switch]$SkipInstall
)

$ErrorActionPreference = 'Continue'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$Pkg = 'com.workstamp.camera'
$FaultAction = 'com.workstamp.camera.action.SET_BAIDU_FAULT'
$CacheFile = 'shared_prefs/wc_location_cache.xml'
$CacheBackup = 'files/wc_location_cache.bak'

# App logs are Chinese; patterns use \u escapes so this script stays ASCII-only.
$LogGeocodeOk   = '\u5730\u5740\u89e3\u6790\u6210\u529f'                                    # reverse geocode ok
$LogFaultOn     = '\u767e\u5ea6\u6545\u969c\u6ce8\u5165\u5df2\u5f00\u542f'                  # fault injection enabled
$LogFaultSim    = '\u6a21\u62df\u767e\u5ea6\u6545\u969c'                                    # simulated baidu fault
$LogAkDisabled  = '\u767e\u5ea6AK\u4e0d\u53ef\u7528'                                        # baidu AK disabled
$LogQuotaOut    = '\u767e\u5ea6\u4eca\u65e5\u914d\u989d\u5df2\u7528\u5b8c'                  # baidu daily quota used up
$LogIpFallback  = 'IP\u515c\u5e95\u5b9a\u4f4d\u6210\u529f'                                  # IP fallback ok
$LogLocating    = '\u5b9a\u4f4d'                                                            # "dingwei" (pill still locating)
$LogUnavailable = '\u4e0d\u53ef\u7528'                                                      # "unavailable"

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (-not $Apk) { $Apk = Join-Path $RepoRoot 'app/build/outputs/apk/debug/app-debug.apk' }

function Invoke-Adb {
    $dev = $args[0]
    $rest = @($args | Select-Object -Skip 1)
    & adb -s $dev @rest 2>&1 | ForEach-Object { "$_" }
}

function Invoke-Sh([string]$Dev, [string]$Cmd) { (Invoke-Adb $Dev shell $Cmd) -join "`n" }

function Wait-Log([string]$Dev, [string]$Pattern, [int]$TimeoutSec) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    do {
        $hit = (Invoke-Adb $Dev logcat -d -v time) | Select-String -Pattern $Pattern | Select-Object -Last 1
        if ($hit) { return "$hit" }
        Start-Sleep -Milliseconds 700
    } while ($sw.Elapsed.TotalSeconds -lt $TimeoutSec)
    return $null
}

function Has-Log([string]$Dev, [string]$Pattern) {
    [bool]((Invoke-Adb $Dev logcat -d -v time) | Select-String -Pattern $Pattern | Select-Object -First 1)
}

function Get-PillText([string]$Dev) {
    $xml = Invoke-Sh $Dev 'uiautomator dump /data/local/tmp/wc_ui.xml >/dev/null 2>&1; cat /data/local/tmp/wc_ui.xml'
    $m = [regex]::Match($xml, '<node[^>]*text="([^"]*)"[^>]*resource-id="' + $Pkg + ':id/tvLocationStatus"')
    if ($m.Success) { $m.Groups[1].Value } else { '' }
}

function Describe-Pill([string]$Text) {
    if (-not $Text) { return 'empty' }
    if ($Text -match $LogLocating -or $Text -match $LogUnavailable) { return "status($($Text.Length) chars)" }
    return "address($($Text.Length) chars)"
}

# UI dumps right after a cold start can come back empty; poll until the pill shows an address
function Wait-Pill([string]$Dev, [int]$TimeoutSec) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $desc = 'empty'
    do {
        $desc = Describe-Pill (Get-PillText $Dev)
        if ($desc -like 'address*') { return $desc }
        Start-Sleep -Milliseconds 800
    } while ($sw.Elapsed.TotalSeconds -lt $TimeoutSec)
    return $desc
}

function Launch-App([string]$Dev) {
    $comp = ((Invoke-Sh $Dev "cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $Pkg") -split "`n" |
        Where-Object { $_ -match '/' } | Select-Object -Last 1).Trim()
    Invoke-Sh $Dev "am start -W -n $comp" | Out-Null
}

function Set-Fault([string]$Dev, [string]$Mode) {
    Invoke-Sh $Dev "am broadcast -a $FaultAction -p $Pkg --es mode $Mode" | Out-Null
    Start-Sleep -Milliseconds 500
}

function Get-Source([string]$Line) {
    # "...(OFFLINE_CITY_GEO)..." or "...(<offline prefix> OFFLINE_CITY_GEO)..." -> ASCII enum only
    [regex]::Match($Line, '\uff08[^\uff09]*?([A-Z_]{4,})\uff09').Groups[1].Value
}

function Test-Device([string]$Dev) {
    $dir = Join-Path $RepoRoot "build/verify/$Dev"
    New-Item -ItemType Directory -Force $dir | Out-Null
    $results = New-Object System.Collections.ArrayList
    function Add-Result([string]$Status, [string]$Name, [string]$Detail) {
        [void]$results.Add([pscustomobject]@{ Status = $Status; Name = $Name; Detail = $Detail })
        Write-Host ("  [{0}] {1}: {2}" -f $Status, $Name, $Detail)
    }

    $model = (Invoke-Sh $Dev 'getprop ro.product.model').Trim()
    Write-Host "== $Dev  $model  location fallback"

    if (-not $SkipInstall) {
        $install = (Invoke-Adb $Dev install -r -g $Apk) -join ' '
        if ($install -notmatch 'Success') { Add-Result 'FAIL' 'install' $install; return $results }
    }
    if ((Invoke-Sh $Dev 'settings get secure location_mode').Trim() -eq '0') {
        Add-Result 'FAIL' 'precondition' 'device location service is OFF'
        return $results
    }

    $wifiWas = (Invoke-Sh $Dev 'settings get global wifi_on').Trim()
    $dataWas = (Invoke-Sh $Dev 'settings get global mobile_data').Trim()
    Invoke-Sh $Dev "am force-stop $Pkg" | Out-Null
    $hadCache = (Invoke-Sh $Dev "run-as $Pkg sh -c 'test -f $CacheFile && cp $CacheFile $CacheBackup && echo yes'").Trim() -eq 'yes'

    # Start the process once so the broadcast receiver exists
    Launch-App $Dev
    Start-Sleep 2

    $scenarios = @(
        @{ Name = 'ak_invalid';     Mode = 'ak_invalid';     Offline = $false; Expect = $LogAkDisabled },
        @{ Name = 'unreachable';    Mode = 'unreachable';    Offline = $false; Expect = $LogFaultSim },
        @{ Name = 'no_ak';          Mode = 'no_ak';          Offline = $false; Expect = $null },
        @{ Name = 'quota_exceeded'; Mode = 'quota_exceeded'; Offline = $false; Expect = $LogQuotaOut },
        @{ Name = 'network_off';    Mode = 'unreachable';    Offline = $true;  Expect = $null }
    )
    try {
        foreach ($s in $scenarios) {
            Set-Fault $Dev $s.Mode
            Invoke-Sh $Dev "am force-stop $Pkg" | Out-Null
            Invoke-Sh $Dev "run-as $Pkg rm -f $CacheFile" | Out-Null
            if ($s.Offline) {
                Invoke-Sh $Dev 'svc wifi disable' | Out-Null
                Invoke-Sh $Dev 'svc data disable' | Out-Null
                Start-Sleep 4
            }
            Invoke-Adb $Dev logcat -c | Out-Null
            Launch-App $Dev
            $geo = Wait-Log $Dev "$LogGeocodeOk|$LogIpFallback" 25
            $pill = Wait-Pill $Dev 10
            $faultOn = Has-Log $Dev $LogFaultOn
            $source = if ($geo -and $geo -match $LogIpFallback) { 'IP_FALLBACK' } elseif ($geo) { Get-Source $geo } else { '' }
            $expectOk = if ($s.Expect) { Has-Log $Dev $s.Expect } else { $true }
            $detail = "source=$source pill=$pill faultLog=$faultOn expectLog=$expectOk"
            if ($s.Offline) {
                if ($source -eq 'OFFLINE_CITY_GEO' -and $pill -like 'address*') { Add-Result 'PASS' $s.Name $detail }
                elseif (-not $geo) { Add-Result 'WARN' $s.Name "$detail (no fix without network; indoor GPS may be unavailable)" }
                else { Add-Result 'FAIL' $s.Name $detail }
            } else {
                $ok = $faultOn -and $expectOk -and $source -and $source -ne 'BAIDU' -and $pill -like 'address*'
                if ($ok) { Add-Result 'PASS' $s.Name $detail } else { Add-Result 'FAIL' $s.Name $detail }
            }
            if ($s.Offline) {
                if ($wifiWas -eq '1') { Invoke-Sh $Dev 'svc wifi enable' | Out-Null }
                if ($dataWas -eq '1') { Invoke-Sh $Dev 'svc data enable' | Out-Null }
            }
        }
    } finally {
        Set-Fault $Dev 'off'
        if ($wifiWas -eq '1') { Invoke-Sh $Dev 'svc wifi enable' | Out-Null }
        if ($dataWas -eq '1') { Invoke-Sh $Dev 'svc data enable' | Out-Null }
        Invoke-Sh $Dev "am force-stop $Pkg" | Out-Null
        if ($hadCache) {
            Invoke-Sh $Dev "run-as $Pkg sh -c 'cp $CacheBackup $CacheFile && rm -f $CacheBackup'" | Out-Null
        } else {
            Invoke-Sh $Dev "run-as $Pkg rm -f $CacheFile" | Out-Null
        }
        $wifiNow = (Invoke-Sh $Dev 'settings get global wifi_on').Trim()
        $dataNow = (Invoke-Sh $Dev 'settings get global mobile_data').Trim()
        Add-Result 'INFO' 'restore' "fault=off wifi $wifiWas->$wifiNow data $dataWas->$dataNow cacheRestored=$hadCache"
    }

    $report = Join-Path $dir 'location-fallback.txt'
    $results | ForEach-Object { "[{0}] {1}: {2}" -f $_.Status, $_.Name, $_.Detail } | Set-Content -Path $report -Encoding UTF8
    return $results
}

$devices = if ($Serial) { @($Serial) } else {
    @((& adb devices) | Select-String '^(\S+)\s+device$' | ForEach-Object { $_.Matches[0].Groups[1].Value })
}
if ($devices.Count -eq 0) { Write-Host 'no device'; exit 1 }
$failed = 0
foreach ($d in $devices) {
    $r = Test-Device $d
    $failed += @($r | Where-Object { $_.Status -eq 'FAIL' }).Count
}
exit $(if ($failed -gt 0) { 2 } else { 0 })
