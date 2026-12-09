$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
$mimiBackend = if ($env:MIMI_D3_BACKEND_DIR) {
    $env:MIMI_D3_BACKEND_DIR
} else {
    Join-Path (Split-Path (Split-Path $repo -Parent) -Parent) 'mimi-ai/mimi-ai/backend'
}
$python = Join-Path $mimiBackend '.venv/Scripts/python.exe'
if (!(Test-Path -LiteralPath $python)) {
    throw "Thiếu môi trường Python của MiMi tại $python."
}
$env:PYTHONPATH = $mimiBackend
$env:PYTHONUTF8 = '1'
$localModel = Join-Path $repo '.ai-runtime/models/blaze-d3'
$localReference = Join-Path $repo '.ai-runtime/mimi-d3/reference.wav'
if (!$env:MIMI_TTS_MODEL_DIR -and (Test-Path -LiteralPath (Join-Path $localModel 'verified.json'))) {
    $env:MIMI_TTS_MODEL_DIR = $localModel
}
if (!$env:MIMI_REFERENCE_AUDIO -and (Test-Path -LiteralPath $localReference)) {
    $env:MIMI_REFERENCE_AUDIO = $localReference
}
$config = Join-Path $repo '.env'
if (Test-Path -LiteralPath $config) {
    $tokenLine = Select-String -LiteralPath $config -Pattern '^DESCRIPTION_AI_TOKEN=' | Select-Object -Last 1
    if ($tokenLine) {
        $env:DESCRIPTION_AI_TOKEN = ($tokenLine.Line -split '=', 2)[1].Trim().Trim('"').Trim("'")
    }
}
if (!$env:DESCRIPTION_AI_TOKEN) { throw 'Thiếu DESCRIPTION_AI_TOKEN cho dịch vụ giọng MiMi.' }

$workerDir = Join-Path $repo 'Python/voice-order'
& $python -m uvicorn mimi_d3_tts_worker:app --app-dir $workerDir --host 127.0.0.1 --port 8003
exit $LASTEXITCODE
