$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
$python = Join-Path $repo 'Python/.venv/Scripts/python.exe'
$workerDir = Join-Path $repo 'Python/voice-order'

& $python -m uvicorn streaming_stt_ws:app --app-dir $workerDir --host 127.0.0.1 --port 8766
exit $LASTEXITCODE
