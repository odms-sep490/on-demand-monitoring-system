# 14 — Performance & Latency Report

## Measured Latencies

| Component | Metric | Measured Value | Status |
|---|---|---|---|
| `faster-whisper-tiny` (CPU INT8) | Model cold load | **607.7 ms** | PASS |
| `faster-whisper-tiny` (CPU INT8) | Transcription p50 (8 WAVs) | **538.3 ms** | PASS |
| `faster-whisper-tiny` (CPU INT8) | Transcription p95 (8 WAVs) | **697.8 ms** | PASS |
| V27 Trained Intent Classifier (`joblib`) | In-process inference (4,369 test rows) | **< 2 ms / utterance** | PASS |
| V27 TypeScript Tier-1 Hybrid Engine | 80 Vitest scenarios (incl. setup) | **35.68 s total** (<1 ms/call) | PASS |
| Promptfoo Python Subprocess Provider | Per-call cold Python process + joblib load | **2.1s – 5.6s** (process spawn overhead) | PASS (eval harness) |
| Ollama Local LLM (Host CPU-only, V26 audit) | Inference p50 | **41,700 ms (41.7s)** | **BLOCKED (Host GPU/CUDA missing)** |

## Summary
Tier 1 (deterministic TS) and Tier 2 (local trained TF-IDF+LinearSVC) operate in **< 2 ms**, eliminating LLM latency for ~90%+ of standard Vietnamese voice commands. Full Tier-3 LLM fast latency (< 2s) requires repairing CUDA/GPU acceleration for Ollama on the host.
