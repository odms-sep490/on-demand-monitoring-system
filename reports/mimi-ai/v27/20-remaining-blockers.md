# 20 — Remaining Blockers & Honest Limitations

Per strict non-fabrication policy, the following items are **INCOMPLETE / BLOCKED** due to local host hardware, runtime versions, or credentials:

1. **Neural GPU Fine-Tuning (`SentenceTransformer`, `PhoBERT`, `PEFT` LoRA, `TRL` SFT)** — **BLOCKED (Hardware/Runtime)**
   - Host Python 3.14.3 venv is CPU-only with no `torch` / CUDA wheels installed.
   - *Action needed*: Provision a CUDA GPU machine (Python 3.11/3.12 + PyTorch CUDA) and run `train-sentence-transformers` / `trl-training` on the already-generated `datasets/v27/mimi_v27_50k.jsonl`.
2. **Ollama GPU Inference Latency (p50 41.7s on CPU)** — **BLOCKED (Host Ollama CUDA Install)**
   - V26 audit identified incomplete Ollama CUDA install (`is-3LLAZDWT7H.tmp`).
   - *Mitigation in place*: Tier-1/Tier-2 handle standard commands in < 2 ms without hitting Ollama.
   - *Action needed*: Reinstall Ollama with CUDA GPU support on the host for fast Tier-3 LLM reasoning.
3. **Live Authenticated Backend + Real Microphone E2E** — **BLOCKED (Credentials & Audio Device)**
   - Playwright verified 9/9 real Chromium DOM workflows with stubbed APIs; live authenticated order creation requires a provisioned QA customer account and live microphone capture.
4. **Promptfoo CLI Version Constraint** — **MITIGATED**
   - Host Node.js is `v22.15.0` while `promptfoo@latest` (0.126.0) requires `>=22.22.0`; executed cleanly on `promptfoo@0.105.0` (10/10 PASS). Upgrade Node.js to `>=22.22.0` if newer Promptfoo features are desired.
