# 19 — File Changes Summary

## Frontend (`ondemand-monitoring-web`)
- **Modified**: `src/features/customer/lib/createOrder/mimiV20/workflowEngineV20.ts` — Fixed V26 TypeScript errors (`PreferredTimeCatalogItem.name` optional safety, `checklistToggleItem` 3-arg signature).
- **Modified**: `src/features/customer/components/MiMiFloatingVoiceAgent.tsx` — Removed unused `completedRequired`/`totalRequired` locals so `tsc --noEmit` passes with 0 errors.
- **Added**: `src/features/customer/lib/createOrder/mimiV27/vietnameseIntelligenceV27.ts` — 4-tier hybrid Vietnamese intelligence engine (dialect normalization, `Asia/Ho_Chi_Minh` date/time/number resolver, negation/hard-negative guard, voice-to-form editor, prompt-injection guard).
- **Added**: `src/features/customer/lib/createOrder/mimiV27/mimiV27.50hard.test.ts` — 50 Core Hard Scenarios Vitest suite (50/50 PASS).

## Backend & Python AI (`on-demand-monitoring-system`)
- **Added**: `Python/voice-order/train_and_eval_mimi_v27.py` — End-to-end 50,000-sample dataset generator, TF-IDF+Calibrated LinearSVC trainer, baseline comparator, Hypothesis property tester, and `faster-whisper` INT8 + `jiwer` ASR benchmarker.
- **Added**: `Python/voice-order/datasets/v27/mimi_v27_50k.jsonl` — 50,000 unique semantically deduplicated Vietnamese utterances.
- **Added**: `Python/voice-order/checkpoints/mimi_v27_intent_model.joblib` — Trained V27 intent classifier checkpoint.
- **Added**: `Python/voice-order/promptfoo_mimi_provider.py` & `Python/voice-order/promptfooconfig.yaml` — Local Promptfoo custom provider & 10-case eval suite.
- **Added**: `Python/voice-order/generate_v27_reports.py` — Deterministic report generator from real measured outputs.
- **Added**: `reports/mimi-ai/v27/*` — All 22 mandatory reports + `skills-manifest.json`.

## Workspace Skills (`.agents/skills/`)
- **Installed**: `train-sentence-transformers`, `trl-training`, `rasa-building-flows`, `rasa-managing-slots`, `promptfoo-evals`, `promptfoo-provider-setup`, `playwright-cli`.
