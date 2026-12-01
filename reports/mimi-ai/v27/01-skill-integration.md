# 01 — Mandatory Agent Skills Integration Report

All 5 mandatory skill groups were audited, installed into `.agents/skills/` via `npx skills add` with **0 security alerts** and **no paid cloud services**, and recorded in `skills-manifest.json`.

| # | Skill Group | Source Repo | Install Status | Integration Evidence |
|---|---|---|---|---|
| 01 | `train-sentence-transformers` & `trl-training` | `huggingface/skills` | Installed | Applied paraphrase/hard-negative design to 50k dataset (`mimi_v27_50k.jsonl`) and trained local CPU TF-IDF+Calibrated LinearSVC checkpoint (`mimi_v27_intent_model.joblib`). Neural GPU fine-tuning blocked by CPU-only host. |
| 02 | `train-sentence-transformers` | `huggingface/sentence-transformers` | Installed | Semantic similarity & hard-negative buckets (`hard_negatives`, `paraphrase_regional`, `colloquial_short`) evaluated on grouped splits. |
| 03 | `rasa-building-flows` & `rasa-managing-slots` | `RasaHQ/rasa-agent-skills` | Installed | Applied slot-filling, negation guard, undo/correction, and multi-turn state patterns in `vietnameseIntelligenceV27.ts` & `workflowEngineV20.ts` (80/80 Vitest PASS). |
| 04 | `promptfoo-evals` & `promptfoo-provider-setup` | `promptfoo/promptfoo` | Installed & Executed | Created `promptfoo_mimi_provider.py` + `promptfooconfig.yaml`; ran `promptfoo@0.105.0 eval --no-cache --no-write` → **10/10 PASS (100%)** written to `10-promptfoo-results.json`. |
| 05 | `playwright-cli` | `microsoft/playwright-cli` | Installed & Executed | Ran real Chromium E2E `e2e/mimi-v26-workflow.e2e.ts --workers=1` → **9/9 PASS (55/55 held-out live DOM utterances understood, 0 missed, 0 wrong-field)**. |
