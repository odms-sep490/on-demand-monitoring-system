$ErrorActionPreference = 'Stop'
$env:PYTHONUTF8 = '1'
$repo = Split-Path $PSScriptRoot -Parent
$ollamaBaseUrl = 'http://127.0.0.1:11434'
$config = Join-Path $repo '.env'
$ttsLine = if (Test-Path -LiteralPath $config) { Get-Content -LiteralPath $config | Where-Object { $_ -match '^TTS_PROVIDER=' } | Select-Object -Last 1 }
$ttsProvider = if ($ttsLine) { ($ttsLine -split '=', 2)[1].Trim().Trim('"').Trim("'") } else { 'zerotts' }
# ElevenLabs speech is served by Spring, so it does not need the local worker.
if ($ttsProvider -ne 'elevenlabs') {
    & (Join-Path $PSScriptRoot 'start-vieneu-tts.ps1')
}
$desiredLine = if (Test-Path -LiteralPath $config) { Get-Content -LiteralPath $config | Where-Object { $_ -match '^ORDER_AGENT_MODEL=' } | Select-Object -Last 1 }
$desiredModel = if ($desiredLine) { ($desiredLine -split '=',2)[1].Trim().Trim('"') } else { 'odm-order-qwen:3b' }
$deepSeek = $env:DEEPSEEK_API_KEY -or ((Test-Path -LiteralPath $config) -and (Select-String -LiteralPath $config -Pattern '^DEEPSEEK_API_KEY=\S+' -Quiet))
if ($deepSeek) {
    $desiredModel = $env:DEEPSEEK_MODEL
    if (-not $desiredModel -and (Test-Path -LiteralPath $config)) {
        $line = Get-Content -LiteralPath $config | Where-Object { $_ -match '^DEEPSEEK_MODEL=' } | Select-Object -Last 1
        if ($line) { $desiredModel = ($line -split '=', 2)[1].Trim().Trim('"').Trim("'") }
    }
    if (-not $desiredModel) { $desiredModel = 'deepseek-flash' }
}
try {
    $ready = Invoke-RestMethod 'http://127.0.0.1:8002/description/health' -TimeoutSec 3
    $conversation = Invoke-RestMethod 'http://127.0.0.1:8002/conversation/health' -TimeoutSec 3
    if ($ready.status -eq 'ready' -and $conversation.protocolVersion -eq 1 -and $conversation.model -eq $desiredModel) { Write-Host ('Description and conversation worker is already running at http://127.0.0.1:8002. ASR configured: '+$conversation.asrConfigured); exit 0 }
} catch { }
$python = Join-Path $repo 'Python/.venv/Scripts/python.exe'
if (-not (Test-Path -LiteralPath $python)) { throw 'Python/.venv is missing. Restore the project Python environment first.' }
$config = Join-Path $repo '.env'
if (-not (Select-String -LiteralPath $config -Pattern '^DESCRIPTION_AI_TOKEN=.+$' -Quiet)) {
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($bytes)
    $rng.Dispose()
    Add-Content -LiteralPath $config -Value ("`nDESCRIPTION_AI_TOKEN=" + [Convert]::ToBase64String($bytes))
}
if (-not (Select-String -LiteralPath $config -Pattern '^DESCRIPTION_LLM_MODEL=' -Quiet)) {
    Add-Content -LiteralPath $config -Value 'DESCRIPTION_LLM_MODEL=qwen3:1.7b'
}
if (-not (Select-String -LiteralPath $config -Pattern '^ORDER_AGENT_MODEL=' -Quiet)) {
    Add-Content -LiteralPath $config -Value 'ORDER_AGENT_MODEL=odm-order-qwen:3b'
}
Set-Location (Join-Path $repo 'Python/voice-order')
$modelLine = Get-Content -LiteralPath $config | Where-Object { $_ -match '^DESCRIPTION_LLM_MODEL=' } | Select-Object -Last 1
$model = ($modelLine -split '=',2)[1].Trim().Trim('"')
if ($deepSeek) {
    $model = $agentModel = $desiredModel
} else {
    $models = & (Join-Path $PSScriptRoot 'ensure-ollama.ps1')
    $agentLine = Get-Content -LiteralPath $config | Where-Object { $_ -match '^ORDER_AGENT_MODEL=' } | Select-Object -Last 1
    $agentModel = if ($agentLine) { ($agentLine -split '=',2)[1].Trim().Trim('"') } else { $model }
    foreach ($neededModel in @($model, $agentModel) | Select-Object -Unique) {
        if (-not ($models.models | Where-Object { $_.name -eq $neededModel })) {
            if ($neededModel -eq 'odm-order-qwen:3b') {
                if (-not ($models.models | Where-Object { $_.name -eq 'qwen2.5:3b' })) {
                    Write-Host 'Downloading Qwen2.5:3b once for the order consultant.'
                    Invoke-RestMethod "$ollamaBaseUrl/api/pull" -Method Post -ContentType 'application/json' -Body '{"model":"qwen2.5:3b","stream":false}' -TimeoutSec 3600 | Out-Null
                }
                Invoke-RestMethod "$ollamaBaseUrl/api/create" -Method Post -ContentType 'application/json' -Body '{"model":"odm-order-qwen:3b","from":"qwen2.5:3b","parameters":{"num_ctx":8192,"num_predict":1000},"stream":false}' -TimeoutSec 60 | Out-Null
                continue
            }
            Write-Host "Downloading $neededModel. The first run can take several minutes."
            Invoke-RestMethod "$ollamaBaseUrl/api/pull" -Method Post -ContentType 'application/json' -Body (@{model=$neededModel;stream=$false} | ConvertTo-Json) -TimeoutSec 3600 | Out-Null
        }
    }
}
Write-Host "Starting Description AI ($model) and Order Consultant ($agentModel) at http://localhost:8002."
& $python -m uvicorn description_agent:app --host localhost --port 8002 --env-file $config
exit $LASTEXITCODE

