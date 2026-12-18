param([string]$UbuntuDistro = 'Ubuntu-24.04')
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$project = (& wsl.exe -d $UbuntuDistro -- wslpath -a ($root.Replace('\', '/'))).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Cannot locate project in WSL.' }
& wsl.exe -d $UbuntuDistro -- bash "$project/scripts/wsl-image-quality.sh" $project
exit $LASTEXITCODE
