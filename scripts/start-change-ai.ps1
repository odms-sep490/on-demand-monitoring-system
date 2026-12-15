param([string]$UbuntuDistro = 'Ubuntu-24.04', [switch]$AutoStart)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
try {
    $ready = Invoke-RestMethod 'http://127.0.0.1:8001/ready' -TimeoutSec 3
} catch {
    if ($_.Exception.Response) { throw 'Port 8001 is occupied but Open-CD is not ready.' }
}
if ($ready.status -eq 'READY') {
    Write-Host '[Open-CD] Reusing worker at http://127.0.0.1:8001/ready'
    exit 0
}
if (-not (Get-Command wsl.exe -ErrorAction SilentlyContinue)) {
    throw 'WSL is required. Enable Windows Subsystem for Linux, restart Windows, then run Start AI Worker again.'
}
$distros = @(& wsl.exe --list --quiet 2>$null) | ForEach-Object { ($_ -replace "\x00", '').Trim() }
if ($distros -notcontains $UbuntuDistro) {
    if ($AutoStart) { throw "Open-CD requires the WSL distribution $UbuntuDistro." }
    Write-Host "Installing $UbuntuDistro for AI Worker. Windows may request administrator approval or a restart."
    & wsl.exe --install -d $UbuntuDistro
    if ($LASTEXITCODE -ne 0) { throw "Unable to install $UbuntuDistro. Complete the Windows WSL installation and run again." }
    $distros = @(& wsl.exe --list --quiet 2>$null) | ForEach-Object { ($_ -replace "\x00", '').Trim() }
    if ($distros -notcontains $UbuntuDistro) { throw 'Restart Windows and finish Ubuntu setup, then run Start AI Worker again.' }
}
$wslRoot = (& wsl.exe -d $UbuntuDistro -- wslpath -a ($root.Replace('\', '/'))).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Cannot locate project in WSL.' }
& wsl.exe -d $UbuntuDistro -- flock -n -E 0 /tmp/odms-opencd-8001.lock bash "$wslRoot/scripts/wsl-change-ai.sh" $wslRoot
exit $LASTEXITCODE
