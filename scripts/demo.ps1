<#
.SYNOPSIS
Starts the Clueless demo: the model server, then the demo page with the example photos.

.DESCRIPTION
Works without the internet. The signs on the example photos were read beforehand and are in
data\demo\signs, and both image models are on this computer. No API key is used, so nothing can be
sent to an outside service.

With -Live, signs on other photos are read too: the sign reader uses the settings and the key in
model-server\.env, so a photo you drop on the page is sent to that service (Gemini by default). This
needs the internet. The example photos still use their stored readings, and new readings are stored
beside them.

Needs data\demo\ (the photos, examples.json and signs\), which is not in git.
Press Enter in this window to stop everything.

.EXAMPLE
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1

.EXAMPLE
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 -Live
#>
param(
    [int]$Port = 8080,        # the demo page
    [int]$ModelPort = 8765,   # the model server
    [switch]$Live,            # read the signs on dropped photos, with the key in model-server\.env
    [switch]$NoBrowser        # don't open the page
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$demo = Join-Path $root 'data\demo'
$server = Join-Path $root 'model-server'
$python = Join-Path $server '.venv\Scripts\python.exe'
$logs = Join-Path $demo 'logs'
$pidFile = Join-Path $logs 'running.txt'   # process id and start time of what this script started
$started = @()
$oldEnv = @{}

function Stop-Tree([int]$id) {
    # cmd, so that a process that is already gone is not an error
    cmd /c "taskkill /T /F /PID $id >nul 2>&1"
}

function Start-Hidden([string]$name, [string]$file, [string]$arguments, [string]$folder) {
    $p = Start-Process -PassThru -WindowStyle Hidden -FilePath $file -ArgumentList $arguments -WorkingDirectory $folder `
        -RedirectStandardOutput (Join-Path $logs "$name.log") -RedirectStandardError (Join-Path $logs "$name-errors.log")
    $null = $p.Handle   # keeps the exit code readable
    Add-Content -Path $pidFile -Value "$($p.Id) $($p.StartTime.Ticks)"
    return $p
}

function Wait-Until([string]$what, [System.Diagnostics.Process]$process, [string]$log, [int]$seconds, [scriptblock]$ready) {
    Write-Host "Waiting for $what " -NoNewline
    $end = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $end) {
        if ($process.HasExited) { Write-Host ''; throw "$what stopped. See $(Join-Path $logs $log)" }
        try { if (& $ready) { Write-Host ' ready'; return } } catch { }
        Write-Host '.' -NoNewline
        Start-Sleep -Milliseconds 700
    }
    Write-Host ''
    throw "$what was not ready after $seconds seconds. See $(Join-Path $logs $log)"
}

function Assert-Free([int]$number, [string]$option) {
    $used = Get-NetTCPConnection -LocalPort $number -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($used) {
        $name = (Get-Process -Id $used.OwningProcess -ErrorAction SilentlyContinue).ProcessName
        throw "Port $number is used by another program ($name, process $($used.OwningProcess)). Close it, or run again with $option and another number."
    }
}

try {
    # 1. Is everything here?
    foreach ($needed in @(
            @((Join-Path $demo 'examples.json'), 'the example photos (copy the data\demo folder from the other laptop)'),
            @((Join-Path $demo 'signs'), 'the sign readings (copy the data\demo folder from the other laptop)'),
            @($python, 'the model server environment (see model-server\README.md)'),
            @((Join-Path $root 'data\models\hf\StreetCLIP'), 'StreetCLIP (see model-server\README.md)'),
            @((Join-Path $root 'data\places.json'), 'the place data (see tools\README.md)'),
            @((Join-Path $root 'data\features.jsonl'), 'the map data (see tools\README.md)'))) {
        if (-not (Test-Path $needed[0])) { throw "Missing: $($needed[1]) - $($needed[0])" }
    }
    if (-not (Get-Command mvn.cmd -ErrorAction SilentlyContinue)) { throw 'Maven (mvn) is not on the PATH.' }
    New-Item -ItemType Directory -Force $logs | Out-Null

    # 2. Stop an earlier demo that is still running (say its window was closed). The start time guards
    #    against stopping another program that got the same process id.
    if (Test-Path $pidFile) {
        foreach ($line in Get-Content $pidFile) {
            $id, $ticks = $line -split ' '
            $old = Get-Process -Id $id -ErrorAction SilentlyContinue
            if ($old -and "$($old.StartTime.Ticks)" -eq $ticks) { Stop-Tree $id }
        }
        Remove-Item $pidFile
        Start-Sleep -Milliseconds 500
    }
    Assert-Free $ModelPort '-ModelPort'
    Assert-Free $Port '-Port'

    # 3. The model server: no downloads and, unless -Live, no API keys (a space counts as "no key" and beats .env)
    $settings = @{ HF_HUB_OFFLINE = '1'; TRANSFORMERS_OFFLINE = '1'; SIGN_CACHE_DIR = (Join-Path $demo 'signs') }
    if (-not $Live) { $settings += @{ GEMINI_API_KEY = ' '; GROQ_API_KEY = ' '; OPENROUTER_API_KEY = ' ' } }
    foreach ($k in $settings.Keys) {
        $oldEnv[$k] = [Environment]::GetEnvironmentVariable($k, 'Process')
        [Environment]::SetEnvironmentVariable($k, $settings[$k], 'Process')
    }
    $model = Start-Hidden 'model-server' $python "-m uvicorn app.main:app --host 127.0.0.1 --port $ModelPort" $server
    $started += $model
    Wait-Until 'the model server' $model 'model-server-errors.log' 180 {
        $h = Invoke-RestMethod "http://127.0.0.1:$ModelPort/health" -TimeoutSec 3
        $h.models.clip -and $h.models.province_model
    }
    $reader = (Invoke-RestMethod "http://127.0.0.1:$ModelPort/health" -TimeoutSec 10)
    if ($Live -and -not $reader.models.sign_reader) {
        throw "-Live needs a key for the sign reader ($($reader.sign_reader.name)) in model-server\.env."
    }

    # 4. The demo page
    $java = 'serve --examples data/demo --port {0} --model-server http://127.0.0.1:{1} --timeout 60' -f $Port, $ModelPort
    $page = Start-Hidden 'page' 'cmd.exe' "/c mvn -o -q compile exec:java `"-Dexec.args=$java`"" $root
    $started += $page
    $url = "http://127.0.0.1:$Port/"
    Wait-Until 'the demo page' $page 'page-errors.log' 180 {
        (Invoke-RestMethod "${url}api/examples" -TimeoutSec 3).examples.Count -gt 0
    }

    # 5. Try every photo once: it shows that all is well, and the first click is quick afterwards
    Write-Host 'Trying each example photo:'
    foreach ($e in (Invoke-RestMethod "${url}api/examples").examples) {
        try {
            $r = Invoke-RestMethod "${url}api/locate" -Method Post -ContentType 'image/jpeg' -InFile (Join-Path $demo $e.file) -TimeoutSec 90
            $note = if ($r.warnings.Count) { "  [WARNING: $($r.warnings -join '; ')]" } else { '' }
            Write-Host "  $($e.title): $($r.headline)$note"
        } catch {
            Write-Host "  $($e.title): FAILED - $($_.Exception.Message)" -ForegroundColor Yellow
        }
    }

    Write-Host "`nThe demo is at $url" -ForegroundColor Green
    if ($Live) { Write-Host "Live: photos you drop are sent to $($reader.sign_reader.name) to read their signs." -ForegroundColor Yellow }
    if (-not $NoBrowser) { Start-Process $url }
    $null = Read-Host 'Press Enter here to stop the demo'
} catch {
    Write-Host "`n$($_.Exception.Message)" -ForegroundColor Red
    $failed = $true
} finally {
    foreach ($p in $started) { if (-not $p.HasExited) { Stop-Tree $p.Id } }
    # leave the list alone if a newer demo has taken over
    if ($started -and (Test-Path $pidFile) -and (Select-String -Path $pidFile -Pattern "^$($started[0].Id) " -Quiet)) { Remove-Item $pidFile }
    foreach ($k in $oldEnv.Keys) { [Environment]::SetEnvironmentVariable($k, $oldEnv[$k], 'Process') }
}
if ($failed) { exit 1 }
