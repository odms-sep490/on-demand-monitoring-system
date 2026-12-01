# 17 — Regression & Build Verification Report

| Verification Command | Scope | Result |
|---|---|---|
| `npx tsc --noEmit` (frontend) | Full TypeScript typecheck | **PASS (0 errors)** |
| `npx vite build --emptyOutDir=false` (frontend) | Production bundle build | **PASS** |
| `npx vitest run mimiV27.50hard.test.ts mimiV20.regression.test.ts` | 50 Core Hard + 30 V20 Regression | **80 / 80 PASS (0 FAIL)** |
| `npx playwright test e2e/mimi-v26-workflow.e2e.ts --workers=1` | 9 Chromium DOM E2E + 55 held-out utterances | **9 / 9 PASS (0 FAIL)** |
| `python train_and_eval_mimi_v27.py` (Hypothesis) | Property-based Unicode & fuzz tests | **80 / 80 PASS (0 FAIL)** |
| `npx promptfoo@0.105.0 eval -c promptfooconfig.yaml --no-cache --no-write` | Local Promptfoo eval suite | **10 / 10 PASS (0 FAIL, 0 ERR)** |
| Backend Maven (`ElevenLabsTtsServiceTest` + `OrderConversationServiceTest`) | Java backend TTS & conversation tests | **17 / 17 PASS** (verified in session) |
