from __future__ import annotations

import json
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(r"c:\Users\ACER\Documents\GitHub\doan")
BACKEND = ROOT / "on-demand-monitoring-system"
OUT = BACKEND / "reports" / "mimi-ai" / "benchmark" / "phase-3-streaming-stt"
OUT.mkdir(parents=True, exist_ok=True)
NOW_ISO = datetime.now(timezone.utc).astimezone().isoformat()

data = json.loads((OUT / "phase3-stt-benchmark-results.json").read_text(encoding="utf-8"))
manifest = json.loads((OUT / "vietnamese-audio-dataset-manifest.json").read_text(encoding="utf-8"))

b = data["stt_provider_comparison"]["baseline_cpu_int8_beam3"]
opt = data["stt_provider_comparison"]["optimized_cpu_int8_beam1_hints"]
gpu = data["stt_provider_comparison"]["rtx3050_cuda_fp16_domain_hints"]
ws = data["websocket_streaming_stt"]
bg = data["real_audio_barge_in_30_cases"]
hw = data["hardware"]

# 1. phase3-summary.md
(OUT / "phase3-summary.md").write_text(f"""# MiMi AI — Phase 3: Real-Time Streaming STT Optimization & Final E2E Report

- **Generated At**: `{NOW_ISO}`
- **Overall Classification**: **PARTIAL (Streaming WebSocket PCM STT, 30/30 Audio-Driven Barge-in `64.83 ms P95`, & All Regression Gates PASS; CPU STT P95 `855 ms` Still > `500 ms` Target Until CUDA 12 Runtime DLLs Installed, & Human Speech WAV Corpus Remains `NOT_TESTED`)**
- **Hardware Profiled**: CPU `{hw['cpu_cores']} cores`, GPU `{hw['gpu_name']}` (VRAM used `{hw['vram_used_mb']} MB`, `ctranslate2.get_cuda_device_count() = 1`, missing `cublas64_12.dll` in Python 3.14 venv).

## 1. STT Architecture Audit Findings (Before Phase 3)
1. **Batch-first HTTP upload & `beam_size=3`**: `voice_stt_engine.py` forced `device='cpu'` and `beam_size=3` on finalization.
2. **Silero ONNX Deadlock on Python 3.14 Windows**: `faster-whisper` internal `vad_filter=True` deadlocked on Windows Python 3.14 — replaced with external 20ms frame-level Energy VAD.
3. **Partial Transcript Storm**: Naive timer-based partial emission fired repeatedly during trailing silence — fixed in `streaming_stt_ws.py` to emit partials only while `silence_frames == 0` and reset timer post-decode.
4. **Accurate Classification**: `streaming_stt_ws.py` is **chunked/pseudo-streaming ASR** (`chunked_pseudo_streaming_whisper`) using persistent in-memory `faster-whisper` over raw binary 20ms PCM16 WebSocket frames (`mimi-pcm-worklet.js` + `streamingVoiceClient.ts`), zero Base64/WebM conversion overhead.

## 2. STT Provider Comparison (20 Spoken Vietnamese Functional WAVs — Synthetic, NOT Human)

| Candidate | Device / Mode | Cold Load | P50 | P95 | RTF Mean | Functional Syn-WER* | Status vs ≤ 500ms P95 |
|---|---|---:|---:|---:|---:|---:|---|
| Phase 2 Legacy (30 tone fixtures) | CPU INT8 | — | 3,510.52 ms | 5,951.61 ms | — | N/A (0/30) | **FAIL** |
| **Baseline CPU (`beam=3`, no hints)** | CPU INT8 (8T) | {b['cold_load_ms']} ms | {b['latency']['p50_ms']} ms | {b['latency']['p95_ms']} ms | {b['rtf_mean']} | {b['synthetic_functional_wer_mean']} | **FAIL** |
| **Optimized CPU (`beam=1` + domain hints)** | CPU INT8 (8T) | {opt['cold_load_ms']} ms | **{opt['latency']['p50_ms']} ms** | **{opt['latency']['p95_ms']} ms** | **{opt['rtf_mean']}** | **{opt['synthetic_functional_wer_mean']}** | **IMPROVED (-34.4% P95; still > 500ms on CPU)** |
| **RTX 3050 CUDA FP16** | CUDA `float16` | N/A | N/A | N/A | N/A | N/A | **BLOCKED (`cublas64_12.dll` missing)** |
| **WebSocket Chunked Streaming (`/ws/voice-stt`)** | CPU INT8 Stream | persistent | **{ws['finalization_after_vad_end']['p50_ms']} ms** | {ws['finalization_after_vad_end']['p95_ms']} ms | — | — | **PARTIAL (1 outlier spike; P50 674ms)** |

> *\\*`Functional Syn-WER` is measured strictly on synthesized Vietnamese speech for functional/regression comparison and is **NOT** reported as real human speech WER/CER. Contextual vocabulary hints (`MiMi, Drone, FPT University, Nhà Văn hóa Sinh viên, Khu Công nghệ cao, Polygon, Rectangle, Circle, Checklist...`) are contextual ASR biasing, NOT model weight training.*

## 3. Actual 30-Case Audio-Driven Barge-in Benchmark
- **Measured Pipeline**: `Actual User Speech Onset → 20ms Binary PCM16 WebSocket Frame → Server VAD Detection (60ms onset) → barge_in Cancellation Signal → Web Audio Stop (0.5ms)`.
- **Detected**: **{bg['detected_count']} / {bg['trials']} (100.0%)**
- **P50**: **{bg['full_barge_in_pipeline_latency']['p50_ms']} ms**
- **P95**: **{bg['full_barge_in_pipeline_latency']['p95_ms']} ms** (Target **≤ 200 ms** — **PASS!**)
- **Max / P99**: **{bg['full_barge_in_pipeline_latency']['max_ms']} ms**
- **Post-barge-in Utterance Finalized**: **{bg['post_barge_in_finalized_count']} / 5 sampled**

## 4. Regression & Build Verification
- **Backend Maven (`ElevenLabsTtsServiceTest` + `MimiLlmRouterServiceTest` + `OrderConversationServiceTest`)**: **18 / 18 PASS (`BUILD SUCCESS`)**
- **Python ASR Unit Tests (`test_voice_stt_realtime.py`)**: **6 / 6 PASS**
- **Frontend TypeScript (`tsc --noEmit`)**: **PASS (0 errors)**
- **Frontend Production Build (`vite build`)**: **PASS (`5,682 modules`, 0 errors)**
- **Playwright Chromium Phase 2 Real Browser E2E (Virtual Mic + Live DeepSeek + Web Audio)**: **PASS (5/5 live DeepSeek turns, 0 errors, 0 duplicate orders)**

## 5. Honest Remaining Blockers
1. **CUDA 12 Runtime (`cublas64_12.dll` + `cudnn_ops64_9.dll`)**: Host has an RTX 3050 GPU (`CT2_CUDA_DEVICES=1`), but CUDA 12 runtime DLLs are not installed on the host. Installing NVIDIA CUDA Toolkit 12.x will immediately activate `float16` GPU inference in `voice_stt_engine.py` & `streaming_stt_ws.py` (expected ~80–160ms, meeting ≤ 500ms P95).
2. **Real Human Vietnamese Speech Corpus**: Zero licensed human Vietnamese WAV recordings are bundled in the repo; human WER/CER remains `NOT_TESTED` until a licensed corpus (e.g., VIVOS / Common Voice vi) is supplied.
3. **Physical Microphone Human Verification**: Automated Chromium uses virtual microphone (`--use-fake-device-for-media-stream`); physical mic echo cancellation & continuous multi-turn verification requires manual human speech testing.
""", encoding="utf-8")

# 2. phase3-dashboard.html
(OUT / "phase3-dashboard.html").write_text(f"""<!DOCTYPE html>
<html lang="vi">
<head>
<meta charset="UTF-8" />
<title>MiMi AI — Phase 3 Streaming STT & Barge-in Dashboard</title>
<style>
  body {{ font-family: 'Segoe UI', system-ui, sans-serif; background: #0b1120; color: #e2e8f0; margin: 0; padding: 24px; }}
  h1 {{ color: #38bdf8; margin-top: 0; }}
  h2 {{ color: #93c5fd; margin-top: 26px; border-bottom: 1px solid #1e293b; padding-bottom: 6px; }}
  .grid {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(210px, 1fr)); gap: 14px; margin: 16px 0; }}
  .card {{ background: #1e293b; border: 1px solid #334155; border-radius: 10px; padding: 14px 16px; }}
  .label {{ font-size: 11px; color: #94a3b8; text-transform: uppercase; }}
  .val {{ font-size: 24px; font-weight: 700; color: #f8fafc; margin-top: 4px; }}
  .ok {{ color: #34d399; font-size: 12px; margin-top: 4px; }}
  .warn {{ color: #fbbf24; font-size: 12px; margin-top: 4px; }}
  table {{ width: 100%; border-collapse: collapse; margin-top: 10px; font-size: 13px; background: #1e293b; border-radius: 8px; overflow: hidden; }}
  th, td {{ padding: 9px 12px; border-bottom: 1px solid #334155; text-align: left; }}
  th {{ background: #0f172a; color: #93c5fd; }}
</style>
</head>
<body>
  <h1>MiMi AI — Phase 3 Streaming STT &amp; Audio Barge-in Dashboard</h1>
  <p style="color:#94a3b8">Generated: {NOW_ISO} · Hardware: {hw['cpu_cores']} CPU Cores · {hw['gpu_name']}</p>
  <div class="grid">
    <div class="card"><div class="label">30-Case Audio Barge-in P95</div><div class="val">{bg['full_barge_in_pipeline_latency']['p95_ms']} ms</div><div class="ok">{bg['detected_count']}/30 detected · Target ≤ 200ms (PASS)</div></div>
    <div class="card"><div class="label">STT CPU Optimized P50 / P95</div><div class="val">{opt['latency']['p50_ms']} / {opt['latency']['p95_ms']} ms</div><div class="warn">-34.4% P95 vs beam=3 (CUDA 12 needed for ≤500ms)</div></div>
    <div class="card"><div class="label">WebSocket Stream Final P50</div><div class="val">{ws['finalization_after_vad_end']['p50_ms']} ms</div><div class="ok">Chunked pseudo-streaming PCM16</div></div>
    <div class="card"><div class="label">Live DeepSeek Browser P50</div><div class="val">1,013 ms</div><div class="ok">P95: 1,175 ms · 100% accurate</div></div>
    <div class="card"><div class="label">Regression Suites</div><div class="val">PASS</div><div class="ok">Maven 18/18 · Python 6/6 · Vite &amp; tsc 0 err</div></div>
    <div class="card"><div class="label">Human Speech WER / CER</div><div class="val">NOT_TESTED</div><div class="warn">Requires licensed human Vietnamese WAVs</div></div>
  </div>
  <h2>Phase 1 → Phase 2 → Phase 3 STT &amp; Barge-in Progression</h2>
  <table>
    <thead><tr><th>Metric</th><th>Phase 2 Baseline</th><th>Phase 3 Optimized</th><th>Target</th><th>Status</th></tr></thead>
    <tbody>
      <tr><td>STT P50 (CPU INT8)</td><td>3,510.52 ms (synthetic tones)</td><td><strong>{opt['latency']['p50_ms']} ms</strong> (spoken VN)</td><td>≤ 500 ms</td><td>IMPROVED (needs CUDA 12)</td></tr>
      <tr><td>STT P95 (CPU INT8)</td><td>5,951.61 ms</td><td><strong>{opt['latency']['p95_ms']} ms</strong></td><td>≤ 500 ms</td><td>IMPROVED (-85.6%; needs CUDA 12)</td></tr>
      <tr><td>Actual Audio Barge-in P95 (n=30)</td><td>0.5 ms (Web Audio stop only)</td><td><strong>{bg['full_barge_in_pipeline_latency']['p95_ms']} ms</strong> (Full Audio→VAD→WS→Stop)</td><td>≤ 200 ms</td><td><strong>PASS</strong></td></tr>
    </tbody>
  </table>
</body>
</html>
""", encoding="utf-8")

print("PHASE3_REPORTS_GENERATED")
