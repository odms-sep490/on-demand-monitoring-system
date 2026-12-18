param(
    [Parameter(Mandatory)][string]$Before,
    [Parameter(Mandatory)][string]$After,
    [Parameter(Mandatory)][string]$OutputPng
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$envFile = Join-Path (Split-Path -Parent $PSScriptRoot) '.env'
$line = Get-Content -LiteralPath $envFile | Where-Object { $_ -match '^OPENCD_TOKEN=.+' } | Select-Object -Last 1
if (!$line) { throw 'Missing OPENCD_TOKEN in project .env' }
$client = [Net.Http.HttpClient]::new()
$form = [Net.Http.MultipartFormDataContent]::new()
try {
    $client.Timeout = [TimeSpan]::FromMinutes(3)
    $client.DefaultRequestHeaders.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $line.Substring(13))
    foreach ($entry in @{before = $Before; after = $After}.GetEnumerator()) {
        $file = Get-Item -LiteralPath $entry.Value
        $content = [Net.Http.StreamContent]::new($file.OpenRead())
        $form.Add($content, $entry.Key, $file.Name)
    }
    $response = $client.PostAsync('http://127.0.0.1:8001/infer', $form).GetAwaiter().GetResult()
    $body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
    if (!$response.IsSuccessStatusCode) { throw "Open-CD HTTP $([int]$response.StatusCode): $body" }
    $result = $body | ConvertFrom-Json
    [IO.File]::WriteAllBytes($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputPng), [Convert]::FromBase64String($result.overlay))
    $result | Select-Object modelName, alignmentStatus, changedPixelRatio, aiChangedPixelRatio
} finally {
    if ($response) { $response.Dispose() }
    $form.Dispose()
    $client.Dispose()
}
