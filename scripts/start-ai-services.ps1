$ErrorActionPreference = 'Stop'
Write-Host '[Launcher v3] AI Services - port conflict guard, readiness checks, and de-duplicated status logs.'
& (Join-Path $PSScriptRoot 'setup-ai-local.ps1')

function Test-PortListening {
    param([int]$Port)
    try {
        $conn = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue
        return ($null -ne $conn -and @($conn).Count -gt 0)
    } catch {
        return $false
    }
}

$services = @(
    @{ Name = 'start-description-ai.ps1'; Port = 8002; HealthUrl = 'http://127.0.0.1:8002/conversation/health' }
    @{ Name = 'start-mimi-stt.ps1'; Port = 8766; HealthUrl = 'http://127.0.0.1:8766/health' }
    @{ Name = 'start-mimi-d3-tts.ps1'; Port = 8003; HealthUrl = 'http://127.0.0.1:8003/health' }
)

$jobs = @()
$lastState = @{}

try {
    foreach ($svc in $services) {
        if (Test-PortListening -Port $svc.Port) {
            Write-Host "[Guard] Port $($svc.Port) already in use - skipping duplicate startup for $($svc.Name)."
            continue
        }
        $scriptPath = Join-Path $PSScriptRoot $svc.Name
        $jobs += Start-Job -Name $svc.Name -ArgumentList $scriptPath -ScriptBlock {
            param($path)
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $path 2>&1 | ForEach-Object { $_.ToString() }
            if ($LASTEXITCODE -ne 0) { throw "AI service exited with code $LASTEXITCODE" }
        }
    }
    Write-Host 'Monitoring AI services:'
    Write-Host '  Conversation, voice & report: http://127.0.0.1:8002/conversation/health'
    Write-Host '  MiMi streaming speech recognition: http://127.0.0.1:8766/health'
    Write-Host '  MiMi local cloned voice: http://127.0.0.1:8003/health'
    Write-Host '  Ollama local runtime: http://127.0.0.1:11434/api/tags'
    Write-Host '  Checklist image assessment: served by the Java backend (see model setup above)'

    $lastProgress = (Get-Date).AddSeconds(-20)
    while ($true) {
        foreach ($job in $jobs) {
            Receive-Job -Job $job -ErrorAction Continue
            if ($job.State -eq 'Failed') {
                if ($job.Name -ne 'start-mimi-d3-tts.ps1') {
                    throw "AI service failed: $($job.Name)"
                }
                if (!$lastState['mimi-d3-startup-failed']) {
                    Write-Warning 'Giọng MiMi local chưa sẵn sàng. Các dịch vụ AI khác vẫn hoạt động.'
                    $lastState['mimi-d3-startup-failed'] = $true
                }
            }
        }
        if ($jobs.Count -gt 0 -and @($jobs | Where-Object { $_.State -eq 'Running' }).Count -eq 0) { break }
        if (((Get-Date) - $lastProgress).TotalSeconds -ge 15) {
            foreach ($url in (@($services.HealthUrl) + 'http://127.0.0.1:11434/api/tags')) {
                try {
                    $health = Invoke-RestMethod $url -TimeoutSec 5
                    $status = if ($health.models) {
                        "MODELS_INSTALLED ($(@($health.models).Count) models)"
                    } elseif ($health.status) {
                        "READINESS: $($health.status)"
                    } elseif ($health.protocolVersion -eq 1 -and $health.model) {
                        "READINESS: READY ($($health.model))"
                    } else {
                        'DEGRADED (unexpected payload)'
                    }
                } catch {
                    $status = "OFFLINE ($($_.Exception.Message))"
                }
                if ($lastState[$url] -ne $status) {
                    Write-Host "[Status] $url -> $status"
                    $lastState[$url] = $status
                }
            }
            $lastProgress = Get-Date
        }
        Start-Sleep -Milliseconds 500
    }
} finally {
    foreach ($job in $jobs) {
        Stop-Job -Job $job -ErrorAction SilentlyContinue
        Remove-Job -Job $job -Force -ErrorAction SilentlyContinue
    }
}
