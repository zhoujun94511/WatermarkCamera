<#
.SYNOPSIS
  Real-device verification for WatermarkCamera (capture / location / gallery race & perf fixes).

.DESCRIPTION
  For every connected device (or -Serial): install debug APK, cold start, location, burst capture,
  exit-while-saving, recreate-while-saving, front camera, zoom track, gallery/preview, crash scan,
  then delete ONLY the photos created by this run. Reports go to build/verify/<serial>/.

  Runs on Windows PowerShell 5.1 and on PowerShell 7 (pwsh) for Windows, macOS and Linux.
  Screenshot thumbnails use System.Drawing on Windows, sips on macOS, ImageMagick on Linux
  (full-size images are kept when no resizer is available).

.EXAMPLE
  .\scripts\verify-devices.ps1
  .\scripts\verify-devices.ps1 -Serial 83fc400c -SkipCleanup
  pwsh ./scripts/verify-devices.ps1 -Serial 83fc400c      # macOS / Linux
#>
param(
    [string]$Serial,
    [switch]$SkipCleanup,
    [string]$Apk
)

$ErrorActionPreference = 'Continue'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
# Windows PowerShell 5.1 has no $IsWindows; Desktop edition only runs on Windows.
$OnWindows = ($PSVersionTable.PSEdition -eq 'Desktop') -or $IsWindows
if ($OnWindows) { Add-Type -AssemblyName System.Drawing }

$Pkg = 'com.workstamp.camera'

# App logs are Chinese; patterns use \u escapes so this script stays ASCII-only.
$LogCameraBound   = '\u76f8\u673a\u5df2\u7ed1\u5b9a'                        # camera bound
$LogFrontSuffix   = '\uff1a\u524d\u7f6e'                                    # ": front"
$LogOfflineLoaded = '\u79bb\u7ebf\u57ce\u5e02\u6570\u636e\u52a0\u8f7d\u5b8c\u6210' # offline city data loaded
$LogGeocodeOk     = '\u5730\u5740\u89e3\u6790\u6210\u529f'                  # reverse geocode ok
$LogLocateTimeout = '\u5b9a\u4f4d\u8d85\u65f6'                              # location watchdog timeout
$LogIpFallbackOk  = 'IP\u515c\u5e95\u5b9a\u4f4d\u6210\u529f'                # IP fallback ok
$LogWatermarkDone = '\u6c34\u5370\u56fe\u7247\u5df2\u751f\u6210'            # watermarked image exported
$LogSampleSize    = '\u91c7\u6837\u500d\u6570=(\d+)'                        # sample=N
$LogTotalMs       = '\u603b\u8017\u65f6=(\d+)ms'                            # total=Nms
$LogExifWritten   = 'EXIF\u5df2\u5199\u5165'                                # EXIF written
$LogCameraTags    = '\u590d\u5236\u76f8\u673a\u53c2\u6570(\d+)\u9879'       # cameraTags=N
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (-not $Apk) { $Apk = Join-Path $RepoRoot 'app/build/outputs/apk/debug/app-debug.apk' }
$VerifyRoot = Join-Path $RepoRoot 'build/verify'
New-Item -ItemType Directory -Force $VerifyRoot | Out-Null

# ---------------------------------------------------------------- adb helpers

# Simple (non-advanced) function so adb flags like -r / -g / -d pass through $args untouched.
function Invoke-Adb {
    $dev = $args[0]
    $rest = @($args | Select-Object -Skip 1)
    & adb -s $dev @rest 2>&1 | ForEach-Object { "$_" }
}

function Invoke-Sh([string]$Dev, [string]$Cmd) {
    (Invoke-Adb $Dev shell $Cmd) -join "`n"
}

# Commands containing quotes are pushed as a script file: Windows PowerShell 5.1 mangles embedded quotes in native args.
function Invoke-DevScript([string]$Dev, [string]$Body) {
    $tmp = [IO.Path]::GetTempFileName()
    [IO.File]::WriteAllText($tmp, $Body.Replace("`r`n", "`n"), (New-Object Text.UTF8Encoding $false))
    Invoke-Adb $Dev push $tmp /data/local/tmp/wc_cmd.sh | Out-Null
    Remove-Item $tmp -Force
    (Invoke-Adb $Dev shell sh /data/local/tmp/wc_cmd.sh) -join "`n"
}

function Get-DeviceEpoch([string]$Dev) { [long](Invoke-Sh $Dev 'date +%s').Trim() }

function Get-UiXml([string]$Dev) {
    for ($i = 0; $i -lt 3; $i++) {
        $out = Invoke-Sh $Dev 'uiautomator dump /data/local/tmp/wc_ui.xml >/dev/null 2>&1; cat /data/local/tmp/wc_ui.xml'
        if ($out -match '<hierarchy') { return $out }
        Start-Sleep -Milliseconds 700
    }
    return ''
}

function Get-Node([string]$Xml, [string]$Id) {
    $m = [regex]::Match($Xml, '<node[^>]*resource-id="' + $Pkg + ':id/' + $Id + '"[^>]*>')
    if (-not $m.Success) { return $null }
    $n = $m.Value
    $b = [regex]::Match($n, 'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    [pscustomobject]@{
        Text    = [regex]::Match($n, ' text="([^"]*)"').Groups[1].Value
        Enabled = ([regex]::Match($n, 'enabled="([a-z]+)"').Groups[1].Value -eq 'true')
        X       = [int](([int]$b.Groups[1].Value + [int]$b.Groups[3].Value) / 2)
        Y       = [int](([int]$b.Groups[2].Value + [int]$b.Groups[4].Value) / 2)
        Left    = [int]$b.Groups[1].Value
        Right   = [int]$b.Groups[3].Value
        Top     = [int]$b.Groups[2].Value
        Bottom  = [int]$b.Groups[4].Value
    }
}

function Get-NodeByDesc([string]$Xml, [string]$DescPattern) {
    $m = [regex]::Match($Xml, '<node[^>]*content-desc="' + $DescPattern + '"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if (-not $m.Success) { return $null }
    [pscustomobject]@{
        X = [int](([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2)
        Y = [int](([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2)
    }
}

# Style card content-desc values inside the watermark panel grid, in on-screen order
function Get-StyleCardDescs([string]$Xml) {
    $grid = Get-Node $Xml 'watermarkStyleGrid'
    if (-not $grid) { return @() }
    $pattern = '<node[^>]*content-desc="([^"]+)"[^>]*clickable="true"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'
    foreach ($m in [regex]::Matches($Xml, $pattern)) {
        $cx = ([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2
        $cy = ([int]$m.Groups[3].Value + [int]$m.Groups[5].Value) / 2
        if ($cx -ge $grid.Left -and $cx -le $grid.Right -and $cy -ge $grid.Top -and $cy -le $grid.Bottom) { $m.Groups[1].Value }
    }
}

# Template ids declared by the bundled assets/watermark_templates/*.json
function Get-BundledStyleIds {
    $assetDir = Join-Path $PSScriptRoot '../app/src/main/assets/watermark_templates'
    Get-ChildItem $assetDir -Filter '*.json' | ForEach-Object {
        (Get-Content $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json).id
    }
}

function Get-PhotoSize([string]$Dev, [long]$Id) {
    $out = Invoke-DevScript $Dev "content query --uri content://media/external/images/media/$Id --projection width:height"
    $m = [regex]::Match($out, 'width=(\d+), height=(\d+)')
    if ($m.Success) { [pscustomobject]@{ W = [int]$m.Groups[1].Value; H = [int]$m.Groups[2].Value } } else { $null }
}

# The location pill shows the user's real address; never write it into reports.
function Mask-Pill([string]$Text) {
    if (-not $Text) { return '' }
    if ($Text -match '\u5b9a\u4f4d') { return $Text }
    return "<address hidden, $($Text.Length) chars>"
}

function Tap([string]$Dev, $Node) { Invoke-Sh $Dev "input tap $($Node.X) $($Node.Y)" | Out-Null }

function Get-Focus([string]$Dev) {
    # Multi-display devices (e.g. MIUI with a virtual display) list one mCurrentFocus per display; skip null ones
    $f = Invoke-Sh $Dev 'dumpsys window | grep mCurrentFocus'
    $lines = @($f -split "`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    $hit = $lines | Where-Object { $_ -notmatch 'mCurrentFocus=null' } | Select-Object -First 1
    if ($hit) { $hit } else { ($lines | Select-Object -First 1) }
}

function Get-AppPhotos([string]$Dev, [long]$SinceSec) {
    $body = "content query --uri content://media/external/images/media --projection _id:_display_name:date_added " +
        "--where `"owner_package_name='$Pkg' AND date_added>=$SinceSec`""
    $out = Invoke-DevScript $Dev $body
    $rows = @()
    foreach ($line in ($out -split "`n")) {
        $m = [regex]::Match($line, '_id=(\d+), _display_name=([^,]*), date_added=(\d+)')
        if ($m.Success) {
            $rows += [pscustomobject]@{ Id = [long]$m.Groups[1].Value; Name = $m.Groups[2].Value.Trim(); Added = [long]$m.Groups[3].Value }
        }
    }
    , $rows
}

function Wait-PhotoCount([string]$Dev, [long]$SinceSec, [int]$Expected, [int]$TimeoutSec) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    do {
        $rows = Get-AppPhotos $Dev $SinceSec
        if ($rows.Count -ge $Expected) { break }
        Start-Sleep -Milliseconds 800
    } while ($sw.Elapsed.TotalSeconds -lt $TimeoutSec)
    [pscustomobject]@{ Rows = $rows; Seconds = [math]::Round($sw.Elapsed.TotalSeconds, 1) }
}

function Wait-Log([string]$Dev, [string]$Pattern, [int]$TimeoutSec) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    do {
        $hit = (Invoke-Adb $Dev logcat -d -v time) | Select-String -Pattern $Pattern | Select-Object -Last 1
        if ($hit) { return "$hit" }
        Start-Sleep -Milliseconds 700
    } while ($sw.Elapsed.TotalSeconds -lt $TimeoutSec)
    return $null
}

function Save-Shot([string]$Dev, [string]$Dir, [string]$Name) {
    # /sdcard images get indexed by MediaStore and show up in the user's gallery; keep temp files in /data/local/tmp
    Invoke-Sh $Dev 'screencap -p /data/local/tmp/wc_shot.png' | Out-Null
    $png = Join-Path $Dir "$Name.png"
    Invoke-Adb $Dev pull /data/local/tmp/wc_shot.png $png | Out-Null
    Resize-Image $png (Join-Path $Dir "$Name.jpg")
    Remove-Item $png -Force -ErrorAction SilentlyContinue
}

function Resize-Image([string]$Src, [string]$Dst, [int]$Width = 360) {
    if (-not (Test-Path $Src)) { return }
    if (-not $OnWindows) {
        $magick = Get-Command magick, convert -ErrorAction SilentlyContinue | Select-Object -First 1
        if (Get-Command sips -ErrorAction SilentlyContinue) {
            & sips -s format jpeg --resampleWidth $Width $Src --out $Dst *> $null
        } elseif ($magick) {
            & $magick.Source $Src -resize "${Width}x" -quality 85 $Dst *> $null
        }
        if (-not (Test-Path $Dst)) {
            Copy-Item $Src ([IO.Path]::ChangeExtension($Dst, [IO.Path]::GetExtension($Src))) -Force
        }
        return
    }
    $img = [System.Drawing.Image]::FromFile($Src)
    try {
        $h = [int]($img.Height * $Width / $img.Width)
        $bmp = New-Object System.Drawing.Bitmap $Width, $h
        $g = [System.Drawing.Graphics]::FromImage($bmp)
        $g.InterpolationMode = 'HighQualityBicubic'
        $g.DrawImage($img, 0, 0, $Width, $h)
        $bmp.Save($Dst, [System.Drawing.Imaging.ImageFormat]::Jpeg)
        $g.Dispose(); $bmp.Dispose()
    } finally { $img.Dispose() }
}

function Launch-App([string]$Dev) {
    $comp = ((Invoke-Sh $Dev "cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $Pkg") -split "`n" |
        Where-Object { $_ -match '/' } | Select-Object -Last 1).Trim()
    $out = Invoke-Sh $Dev "am start -W -n $comp"
    $m = [regex]::Match($out, 'TotalTime:\s*(\d+)')
    if ($m.Success) { [int]$m.Groups[1].Value } else { -1 }
}

# Dismiss foreign dialogs (e.g. GMS location accuracy prompt) that would swallow taps.
function Ensure-CameraForeground([string]$Dev) {
    for ($i = 0; $i -lt 3; $i++) {
        if ((Get-Focus $Dev) -match 'CameraActivity') { return $true }
        Invoke-Sh $Dev 'input keyevent KEYCODE_BACK' | Out-Null
        Start-Sleep -Milliseconds 800
        if ((Get-Focus $Dev) -notmatch $Pkg) { Launch-App $Dev | Out-Null; Start-Sleep 3 }
    }
    return ((Get-Focus $Dev) -match 'CameraActivity')
}

# ---------------------------------------------------------------- per-device run

function Test-Device([string]$Dev) {
    $dir = Join-Path $VerifyRoot $Dev
    New-Item -ItemType Directory -Force $dir | Out-Null
    $logFile = Join-Path $dir 'logcat.txt'
    Set-Content -Path $logFile -Value '' -Encoding UTF8
    $results = New-Object System.Collections.ArrayList

    function Add-Result([string]$Status, [string]$Name, [string]$Detail) {
        [void]$results.Add([pscustomobject]@{ Status = $Status; Name = $Name; Detail = $Detail })
        Write-Host ("  [{0}] {1}: {2}" -f $Status, $Name, $Detail)
    }
    function Flush-Log {
        (Invoke-Adb $Dev logcat -d -v time) | Add-Content -Path $logFile -Encoding UTF8
        Invoke-Adb $Dev logcat -c | Out-Null
    }
    function Get-RecentLog { (Invoke-Adb $Dev logcat -d -v time) }

    $brand = (Invoke-Sh $Dev 'getprop ro.product.brand').Trim()
    $model = (Invoke-Sh $Dev 'getprop ro.product.model').Trim()
    $release = (Invoke-Sh $Dev 'getprop ro.build.version.release').Trim()
    $sdk = (Invoke-Sh $Dev 'getprop ro.build.version.sdk').Trim()
    Write-Host "== $Dev  $brand $model  Android $release (API $sdk)"

    $nightOriginal = if ((Invoke-Sh $Dev 'cmd uimode night') -match 'yes') { 'yes' } else { 'no' }

    # 1. install + cold start ------------------------------------------------
    $install = (Invoke-Adb $Dev install -r -g $Apk) -join ' '
    if ($install -notmatch 'Success') { Add-Result 'FAIL' 'install' $install; return $results }
    Invoke-Sh $Dev "am force-stop $Pkg" | Out-Null
    Invoke-Adb $Dev logcat -c | Out-Null
    $runStartSec = Get-DeviceEpoch $Dev

    $coldMs = Launch-App $Dev
    $bound = Wait-Log $Dev "WC/CameraService.*$LogCameraBound" 15
    if (-not (Ensure-CameraForeground $Dev)) { Add-Result 'FAIL' 'foreground' (Get-Focus $Dev) }
    Start-Sleep 1
    $xml = Get-UiXml $Dev
    $shutter = Get-Node $xml 'btnShutter'
    if ($bound -and $shutter -and $shutter.Enabled) {
        Add-Result 'PASS' 'cold-start' "launch TotalTime=${coldMs}ms, camera bound, shutter enabled"
    } else {
        Add-Result 'FAIL' 'cold-start' "bound=$([bool]$bound) shutterFound=$([bool]$shutter) enabled=$($shutter.Enabled)"
    }
    Save-Shot $Dev $dir '01_camera'
    if (-not $shutter) { Flush-Log; return $results }

    # 2. location -----------------------------------------------------------
    $locationOff = (Invoke-Sh $Dev 'settings get secure location_mode').Trim() -eq '0'
    if ($locationOff) {
        $pill = Mask-Pill (Get-Node (Get-UiXml $Dev) 'tvLocationStatus').Text
        Add-Result 'INFO' 'location' "device location service is OFF (startLocating skips prewarm by design), pill='$pill'"
    } else {
    $prewarm = Wait-Log $Dev "WC/OfflineCityGeo.*$LogOfflineLoaded" 10
    $geo = Wait-Log $Dev "$LogGeocodeOk|$LogLocateTimeout|$LogIpFallbackOk" 15
    $pillRaw = (Get-Node (Get-UiXml $Dev) 'tvLocationStatus').Text
    $pill = Mask-Pill $pillRaw
    if ($prewarm) {
        $ms = [regex]::Match($prewarm, '(\d+)ms').Groups[1].Value
        Add-Result 'PASS' 'offline-prewarm' "offline city_geo loaded in ${ms}ms (background)"
    } else { Add-Result 'WARN' 'offline-prewarm' 'no prewarm log within 10s' }
    if ($geo) {
        $via = [regex]::Match($geo, '\uff08([^\uff09]+)\uff09').Groups[1].Value
        Add-Result 'PASS' 'location' "source=$via pill='$pill'"
    } elseif ($pillRaw -and $pillRaw -notmatch '\u5b9a\u4f4d') {
        # pill without the word "dingwei" = an address restored from the persisted cache
        Add-Result 'PASS' 'location' "cached address shown, fresh fix within dedup distance (no re-geocode), pill='$pill'"
    } else { Add-Result 'WARN' 'location' "no geocode result within 15s, pill='$pill'" }
    }
    Flush-Log

    # 3a. rapid burst (taps every 350ms) -----------------------------------
    $base = (Get-AppPhotos $Dev $runStartSec).Count
    $burstStart = Get-Date
    for ($i = 0; $i -lt 5; $i++) { Tap $Dev $shutter; Start-Sleep -Milliseconds 350 }
    $w = Wait-PhotoCount $Dev $runStartSec ($base + 5) 12
    $savedFast = $w.Rows.Count - $base
    $log = Get-RecentLog
    $exported = @($log | Select-String $LogWatermarkDone)
    $exportedCount = $exported.Count
    if ($savedFast -ge 1 -and $savedFast -eq $exportedCount) {
        Add-Result 'PASS' 'burst-350ms' "accepted=$savedFast/5 taps, all saved (shutter lock rejects taps during takePicture), drain=$($w.Seconds)s"
    } else {
        Add-Result 'FAIL' 'burst-350ms' "saved=$savedFast exportedLogs=$exportedCount"
    }
    Flush-Log

    # 3b. paced burst (1.2s): every tap should be accepted thanks to early shutter release
    $base = (Get-AppPhotos $Dev $runStartSec).Count
    for ($i = 0; $i -lt 5; $i++) { Tap $Dev $shutter; Start-Sleep -Milliseconds 1200 }
    $w = Wait-PhotoCount $Dev $runStartSec ($base + 5) 40
    $savedPaced = $w.Rows.Count - $base
    $log = Get-RecentLog
    $exp = @($log | Select-String $LogWatermarkDone)
    $exif = @($log | Select-String $LogExifWritten)
    $samples = ($exp | ForEach-Object { [regex]::Match("$_", $LogSampleSize).Groups[1].Value } | Sort-Object -Unique) -join ','
    $totals = $exp | ForEach-Object { [int][regex]::Match("$_", $LogTotalMs).Groups[1].Value }
    $sizes = ($exp | ForEach-Object { [regex]::Match("$_", "$LogWatermarkDone\D*?(\d+x\d+)").Groups[1].Value } | Sort-Object -Unique) -join ','
    $tagCounts = $exif | ForEach-Object { [int][regex]::Match("$_", $LogCameraTags).Groups[1].Value }
    if ($savedPaced -eq 5) {
        Add-Result 'PASS' 'burst-1200ms' "5/5 saved, drain=$($w.Seconds)s"
    } else { Add-Result 'FAIL' 'burst-1200ms' "only $savedPaced/5 saved" }
    if ($totals.Count -gt 0) {
        $avg = [int](($totals | Measure-Object -Average).Average)
        $max = ($totals | Measure-Object -Maximum).Maximum
        Add-Result 'INFO' 'bitmap-budget' "size=$sizes sample=$samples process avg=${avg}ms max=${max}ms"
    }
    if ($tagCounts.Count -gt 0 -and ($tagCounts | Where-Object { $_ -le 0 }).Count -eq 0) {
        Add-Result 'PASS' 'exif-camera-tags' "cameraTags=$((($tagCounts | Sort-Object -Unique) -join ','))"
    } else { Add-Result 'FAIL' 'exif-camera-tags' "cameraTags=$($tagCounts -join ',')" }
    $all = Get-AppPhotos $Dev $runStartSec
    $dupes = @($all | Group-Object Name | Where-Object { $_.Count -gt 1 })
    if ($dupes.Count -eq 0) { Add-Result 'PASS' 'unique-names' "$($all.Count) photos, no duplicate names" }
    else { Add-Result 'FAIL' 'unique-names' (($dupes | ForEach-Object { $_.Name }) -join ',') }
    Flush-Log

    # 4. exit immediately after shutter -----------------------------------
    # Leaving before exposure completes lets CameraX abort the request ("Camera is closed");
    # only leaving after capture exercises the app-scope save pipeline, so retry with longer delays.
    $exitAttempts = @()
    $exitSaved = $false
    $exitSec = 0
    foreach ($delay in @(200, 900, 1500)) {
        $base = (Get-AppPhotos $Dev $runStartSec).Count
        Tap $Dev $shutter
        Start-Sleep -Milliseconds $delay
        Invoke-Sh $Dev 'input keyevent KEYCODE_BACK' | Out-Null
        $w = Wait-PhotoCount $Dev $runStartSec ($base + 1) 10
        $saved = $w.Rows.Count -ge $base + 1
        $exitAttempts += "${delay}ms=$(if ($saved) { 'saved' } else { 'aborted' })"
        Launch-App $Dev | Out-Null
        Start-Sleep 3
        Ensure-CameraForeground $Dev | Out-Null
        $shutter = Get-Node (Get-UiXml $Dev) 'btnShutter'
        if ($saved) { $exitSaved = $true; $exitSec = $w.Seconds; break }
    }
    if ($exitSaved) {
        Add-Result 'PASS' 'exit-while-saving' "photo saved $($exitSec)s after leaving page; attempts: $($exitAttempts -join ', ')"
    } else {
        Add-Result 'FAIL' 'exit-while-saving' "photo lost after back press; attempts: $($exitAttempts -join ', ')"
    }
    Flush-Log

    # 5. recreate (night mode toggle) while processing ---------------------
    # Recreating before the sensor exposure finishes makes CameraX abort with "Camera is closed"
    # (a clean failure). Try several delays so at least one lands in the post-capture save window.
    $toggle = if ($nightOriginal -eq 'yes') { 'no' } else { 'yes' }
    $attempts = @()
    $savedAny = $false
    $maxLeft = 0
    foreach ($delay in @(900, 600, 1200)) {
        $base = (Get-AppPhotos $Dev $runStartSec).Count
        Tap $Dev $shutter
        Start-Sleep -Milliseconds $delay
        Invoke-Sh $Dev "cmd uimode night $toggle" | Out-Null
        $w = Wait-PhotoCount $Dev $runStartSec ($base + 1) 10
        Start-Sleep 2
        $leftover = Invoke-Sh $Dev "run-as $Pkg ls cache/captures 2>/dev/null"
        $leftCount = @($leftover -split "`n" | Where-Object { $_.Trim() -match '\.jpg$' }).Count
        if ($leftCount -gt $maxLeft) { $maxLeft = $leftCount }
        Invoke-Sh $Dev "cmd uimode night $nightOriginal" | Out-Null
        Start-Sleep 3
        Ensure-CameraForeground $Dev | Out-Null
        Start-Sleep 2
        $shutter = Get-Node (Get-UiXml $Dev) 'btnShutter'
        $saved = $w.Rows.Count -ge $base + 1
        $attempts += "${delay}ms=$(if ($saved) { 'saved' } else { 'aborted' })"
        if ($saved) { $savedAny = $true; break }
    }
    $detail = "attempts: $($attempts -join ', '); leftoverTemp=$maxLeft"
    if ($maxLeft -gt 0) {
        Add-Result 'FAIL' 'recreate-while-saving' "temp files leaked; $detail"
    } elseif ($savedAny) {
        Add-Result 'PASS' 'recreate-while-saving' "photo saved across Activity recreate, captures dir empty; $detail"
    } else {
        Add-Result 'WARN' 'recreate-while-saving' "recreate always hit exposure (clean abort, no leak); $detail"
    }
    Flush-Log

    # 6. zoom track drag (single finger) ------------------------------------
    $xml = Get-UiXml $Dev
    $track = Get-Node $xml 'zoomTrack'
    if ($track) {
        Invoke-Sh $Dev "input swipe $($track.X) $($track.Y) $($track.X + 250) $($track.Y) 600" | Out-Null
        Start-Sleep -Milliseconds 800
        $zoomText = (Get-Node (Get-UiXml $Dev) 'tvZoomDynamic').Text
        $one = Get-Node (Get-UiXml $Dev) 'btnZoom1x'
        if ($one) { Tap $Dev $one }
        if ($zoomText) { Add-Result 'PASS' 'zoom-drag' "dynamic zoom text='$zoomText', reset to 1x" }
        else { Add-Result 'WARN' 'zoom-drag' 'no dynamic zoom text after drag (may have snapped to preset)' }
    } else { Add-Result 'INFO' 'zoom-drag' 'zoom track hidden (no optical/digital zoom range)' }
    Start-Sleep 1

    # 6b. aspect ratios: saved photo must match the viewfinder (ViewPort crop) ---------
    $ratioCases = @(
        @{ Opt = 'ratioOpt1x1';  Name = '1:1';  Nominal = 1.0 },
        @{ Opt = 'ratioOpt16x9'; Name = '16:9'; Nominal = 0.5625 },
        @{ Opt = 'ratioOptFull'; Name = 'full'; Nominal = 0 },
        @{ Opt = 'ratioOpt4x3';  Name = '4:3';  Nominal = 0.75 }
    )
    $ratioOk = @(); $ratioBad = @()
    foreach ($case in $ratioCases) {
        Tap $Dev (Get-Node (Get-UiXml $Dev) 'btnAspectRatio')
        Start-Sleep -Milliseconds 700
        $opt = Get-Node (Get-UiXml $Dev) $case.Opt
        if (-not $opt) { $ratioBad += "$($case.Name)=no-option"; continue }
        Tap $Dev $opt
        Start-Sleep 3
        $xml = Get-UiXml $Dev
        $pv = Get-Node $xml 'previewView'
        $shutter = Get-Node $xml 'btnShutter'
        $base = (Get-AppPhotos $Dev $runStartSec).Count
        Tap $Dev $shutter
        $w = Wait-PhotoCount $Dev $runStartSec ($base + 1) 15
        if ($w.Rows.Count -lt $base + 1) { $ratioBad += "$($case.Name)=not-saved"; continue }
        $newest = $w.Rows | Sort-Object Id -Descending | Select-Object -First 1
        Start-Sleep -Milliseconds 500
        $size = Get-PhotoSize $Dev $newest.Id
        if (-not $size -or $size.W -le 0) { $ratioBad += "$($case.Name)=no-size"; continue }
        $photoRatio = [math]::Min($size.W, $size.H) / [math]::Max($size.W, $size.H)
        $pvW = $pv.Right - $pv.Left; $pvH = $pv.Bottom - $pv.Top
        $viewRatio = [math]::Min($pvW, $pvH) / [math]::Max($pvW, $pvH)
        $expected = if ($case.Nominal -gt 0) { $case.Nominal } else { $viewRatio }
        $desc = "$($case.Name)=$($size.W)x$($size.H) (view ${pvW}x$pvH)"
        if ([math]::Abs($photoRatio - $expected) / $expected -le 0.02) { $ratioOk += $desc } else { $ratioBad += $desc }
        if ($case.Name -eq 'full') { Save-Shot $Dev $dir '06_fullscreen' }
    }
    if ($ratioBad.Count -eq 0) { Add-Result 'PASS' 'aspect-ratios' ($ratioOk -join ', ') }
    else { Add-Result 'FAIL' 'aspect-ratios' ("bad: " + ($ratioBad -join ', ') + "; ok: " + ($ratioOk -join ', ')) }
    Flush-Log

    # 6c. watermark styles: every bundled template (assets JSON) renders and saves --
    # Cards are discovered from the panel; the export log carries "label(id)", so ids are matched in ASCII.
    $expectedIds = @(Get-BundledStyleIds)
    Tap $Dev (Get-Node (Get-UiXml $Dev) 'btnWatermarkStyle')
    Start-Sleep -Milliseconds 900
    $panelXml = Get-UiXml $Dev
    Save-Shot $Dev $dir '07_style_panel'
    $cardDescs = @(Get-StyleCardDescs $panelXml)
    Tap $Dev (Get-Node $panelXml 'btnWatermarkStyle')
    Start-Sleep -Milliseconds 600
    # Visit the default style last so the device ends on the classic template
    $cardDescs = @($cardDescs | Select-Object -Skip 1) + @($cardDescs | Select-Object -First 1)
    $styleIds = @(); $styleBad = @()
    for ($ci = 0; $ci -lt $cardDescs.Count; $ci++) {
        $desc = $cardDescs[$ci]
        Tap $Dev (Get-Node (Get-UiXml $Dev) 'btnWatermarkStyle')
        Start-Sleep -Milliseconds 900
        $card = Get-NodeByDesc (Get-UiXml $Dev) ([regex]::Escape($desc))
        if (-not $card) { $styleBad += "card$ci=missing"; continue }
        Tap $Dev $card
        Start-Sleep 1
        Invoke-Adb $Dev logcat -c | Out-Null
        $base = (Get-AppPhotos $Dev $runStartSec).Count
        Tap $Dev (Get-Node (Get-UiXml $Dev) 'btnShutter')
        $w = Wait-PhotoCount $Dev $runStartSec ($base + 1) 15
        # logcat lines also carry "(pid)", so extract the id with the full pattern
        $stylePattern = $LogWatermarkDone + '\uff1a\u6837\u5f0f=' + [regex]::Escape($desc) + '\(([a-z0-9_]+)\)'
        $styleLog = Wait-Log $Dev $stylePattern 5
        $sid = if ($styleLog) { [regex]::Match($styleLog, $stylePattern).Groups[1].Value } else { '' }
        if ($w.Rows.Count -ge $base + 1 -and $sid) { $styleIds += $sid } else {
            $styleBad += "card$ci=saved:$($w.Rows.Count -ge $base + 1),log:$([bool]$styleLog)"
        }
    }
    $missingIds = @($expectedIds | Where-Object { $styleIds -notcontains $_ })
    if ($styleBad.Count -eq 0 -and $missingIds.Count -eq 0 -and $expectedIds.Count -gt 0) {
        Add-Result 'PASS' 'watermark-styles' ("saved with matching template: " + ($styleIds -join ', '))
    } else {
        Add-Result 'FAIL' 'watermark-styles' ("bad: " + ($styleBad -join ', ') + "; missing ids: " + ($missingIds -join ', ') + "; ok: " + ($styleIds -join ', '))
    }
    Flush-Log

    # 7. front camera ------------------------------------------------------
    $xml = Get-UiXml $Dev
    $switch = Get-Node $xml 'btnSwitchCamera'
    if ($switch -and $switch.Enabled) {
        Invoke-Adb $Dev logcat -c | Out-Null
        Tap $Dev $switch
        $frontBound = Wait-Log $Dev "$LogCameraBound$LogFrontSuffix" 8
        Start-Sleep 1
        $base = (Get-AppPhotos $Dev $runStartSec).Count
        $shutter = Get-Node (Get-UiXml $Dev) 'btnShutter'
        Tap $Dev $shutter
        $w = Wait-PhotoCount $Dev $runStartSec ($base + 1) 15
        if ($frontBound -and $w.Rows.Count -ge $base + 1) {
            $newest = $w.Rows | Sort-Object Id -Descending | Select-Object -First 1
            Invoke-DevScript $Dev "content read --uri content://media/external/images/media/$($newest.Id) > /data/local/tmp/wc_sample.jpg" | Out-Null
            $sampleLocal = Join-Path $dir 'front_sample_full.jpg'
            Invoke-Adb $Dev pull /data/local/tmp/wc_sample.jpg $sampleLocal | Out-Null
            Resize-Image $sampleLocal (Join-Path $dir '05_front_sample.jpg')
            Remove-Item $sampleLocal -Force -ErrorAction SilentlyContinue
            Add-Result 'PASS' 'front-camera' "front bound and saved $($newest.Name) (see 05_front_sample.jpg for mirror/watermark)"
        } else { Add-Result 'FAIL' 'front-camera' "frontBound=$([bool]$frontBound) saved=$($w.Rows.Count - $base)" }
        Tap $Dev (Get-Node (Get-UiXml $Dev) 'btnSwitchCamera')
        Start-Sleep 2
    } else { Add-Result 'INFO' 'front-camera' 'single camera device, skipped' }
    Flush-Log

    # 8. gallery / preview / resume ----------------------------------------
    $gallery = Get-Node (Get-UiXml $Dev) 'btnGallery'
    Tap $Dev $gallery
    Start-Sleep 2.5
    $f1 = Get-Focus $Dev
    Save-Shot $Dev $dir '02_preview'
    $openGallery = Get-Node (Get-UiXml $Dev) 'btnOpenGallery'
    if ($openGallery) { Tap $Dev $openGallery; Start-Sleep 2.5 }
    $f2 = Get-Focus $Dev
    Save-Shot $Dev $dir '03_gallery'
    Invoke-Sh $Dev 'input keyevent KEYCODE_BACK' | Out-Null
    Start-Sleep 1.5
    Invoke-Sh $Dev 'input keyevent KEYCODE_HOME' | Out-Null
    Start-Sleep 1.5
    Launch-App $Dev | Out-Null
    Start-Sleep 3
    $f3 = Get-Focus $Dev
    Save-Shot $Dev $dir '04_resume'
    $okPreview = $f1 -match 'PhotoPreviewActivity'
    $okGallery = $f2 -match 'GalleryActivity'
    $okResume = $f3 -match $Pkg
    if ($okPreview -and $okGallery -and $okResume) {
        Add-Result 'PASS' 'gallery-preview-resume' 'preview -> gallery -> back -> home -> resume OK'
    } else {
        Add-Result 'FAIL' 'gallery-preview-resume' "preview=$okPreview gallery=$okGallery resume=$okResume ($f1 | $f2 | $f3)"
    }
    Flush-Log

    # 9. crash / ANR / OOM scan --------------------------------------------
    $full = Get-Content -Path $logFile -Encoding UTF8
    $pidLines = @($full | Select-String -Pattern "FATAL EXCEPTION|ANR in $Pkg|OutOfMemoryError" |
        Where-Object { "$_" -match $Pkg -or "$_" -match 'FATAL EXCEPTION' })
    $appFatal = @($full | Select-String -Pattern "Process: $Pkg")
    if ($appFatal.Count -eq 0 -and @($full | Select-String "ANR in $Pkg").Count -eq 0 -and
        @($full | Select-String 'WC/.*OutOfMemoryError').Count -eq 0) {
        Add-Result 'PASS' 'crash-anr-oom' 'no FATAL/ANR/OOM for app in full log'
    } else {
        Add-Result 'FAIL' 'crash-anr-oom' (($appFatal + $pidLines | Select-Object -First 3) -join ' || ')
    }
    $warnings = @($full | Select-String -Pattern 'W/WC/|E/WC/' | Select-Object -First 15)
    if ($warnings.Count -gt 0) { Add-Result 'INFO' 'app-warnings' "$($warnings.Count) WC warning/error lines (see logcat.txt)" }

    # 10. cleanup only this run's photos -----------------------------------
    $created = Get-AppPhotos $Dev $runStartSec
    if ($SkipCleanup) {
        Add-Result 'INFO' 'cleanup' "skipped, kept $($created.Count) photos"
    } else {
        foreach ($row in $created) {
            Invoke-DevScript $Dev "content delete --uri content://media/external/images/media/$($row.Id)" | Out-Null
        }
        $remain = Get-AppPhotos $Dev $runStartSec
        if ($remain.Count -gt 0) {
            $body = ($remain | ForEach-Object {
                "p=`$(content query --uri content://media/external/images/media/$($_.Id) --projection _data | sed -n 's/.*_data=//p'); " +
                "[ -n `"`$p`" ] && rm -f `"`$p`"; content delete --uri content://media/external/images/media/$($_.Id)"
            }) -join "`n"
            Invoke-DevScript $Dev $body | Out-Null
            $remain = Get-AppPhotos $Dev $runStartSec
        }
        if ($remain.Count -eq 0) { Add-Result 'PASS' 'cleanup' "deleted $($created.Count) photos created by this run only" }
        else { Add-Result 'WARN' 'cleanup' "$($remain.Count) of $($created.Count) photos could not be deleted by shell" }
    }

    # report ---------------------------------------------------------------
    $header = "Device: $Dev  $brand $model  Android $release (API $sdk)  $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')"
    $lines = @($header, ('-' * $header.Length)) + ($results | ForEach-Object { "[{0}] {1}: {2}" -f $_.Status, $_.Name, $_.Detail })
    Set-Content -Path (Join-Path $dir 'report.txt') -Value $lines -Encoding UTF8
    foreach ($r in $results) {
        Add-Member -InputObject $r -NotePropertyName Device -NotePropertyValue "$brand $model ($Dev)"
    }
    return $results
}

# ---------------------------------------------------------------- main

if (-not (Test-Path $Apk)) { Write-Error "APK not found: $Apk (run ./gradlew assembleDebug --offline first; gradlew.bat on Windows)"; exit 1 }

$devices = if ($Serial) { @($Serial) } else {
    (& adb devices) | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' } | ForEach-Object { ($_ -split "`t")[0] }
}
if (-not $devices) { Write-Error 'No connected device'; exit 1 }

$summary = New-Object System.Collections.ArrayList
foreach ($d in $devices) {
    $r = Test-Device $d
    foreach ($x in $r) { [void]$summary.Add($x) }
}

$summaryFile = Join-Path $VerifyRoot 'summary.txt'
$out = $summary | Group-Object Device | ForEach-Object {
    $fail = @($_.Group | Where-Object Status -eq 'FAIL').Count
    $warn = @($_.Group | Where-Object Status -eq 'WARN').Count
    $pass = @($_.Group | Where-Object Status -eq 'PASS').Count
    "{0}: PASS={1} WARN={2} FAIL={3}" -f $_.Name, $pass, $warn, $fail
}
Add-Content -Path $summaryFile -Value (@("== $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')") + $out) -Encoding UTF8
Write-Host ''
$out | ForEach-Object { Write-Host $_ }
if (@($summary | Where-Object Status -eq 'FAIL').Count -gt 0) { exit 2 } else { exit 0 }
