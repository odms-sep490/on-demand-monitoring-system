# 11 — Action Engine & 4-Tier Hybrid Architecture Report

## Hybrid Pipeline Implemented
1. **Tier 0 — AI Security & Input Guard**: Blocks prompt injection (`ignore all previous instructions`, `delete database`, `reveal system prompt`, `execute sql`, `<script>`) before any slot mutation (`vietnameseIntelligenceV27.ts` & `promptfoo_mimi_provider.py`).
2. **Tier 1 — Deterministic Fast Path (<1 ms)**:
   - Vietnamese normalization (Bắc/Trung/Nam dialects, no-diacritics, code-switching).
   - Negation & hard-negative guard (`không chọn`, `đừng chọn`, `không muốn sửa`, `hỏi giá`, `hỏi định nghĩa`).
   - `Asia/Ho_Chi_Minh` Date/Time/Number resolver with injectable clock.
   - Voice-to-Form editor (`set`, `append`, `clear`, `replace`, `field_switch`).
3. **Tier 2 — Local Trained ML Semantic Classifier (~1-2 ms in-process)**:
   - `mimi_v27_intent_model.joblib` (Word+Char TF-IDF + Calibrated LinearSVC, 92.68% test / 100% negation).
   - Exposed to Promptfoo via `promptfoo_mimi_provider.py` (10/10 PASS).
4. **Tier 3 — LLM Reasoning & Multi-Turn Clarification**:
   - Existing `OrderConversationService` / `MiMiFloatingVoiceAgent` LLM fallback with `view.state.draft` merge and UI verification gate.

## Verification
- **50 Core Hard Scenarios**: **50/50 PASS** (`mimiV27.50hard.test.ts`).
- **30 V20 Workflow Regression Tests**: **30/30 PASS** (`mimiV20.regression.test.ts`).
- **9 Playwright Chromium E2E Tests**: **9/9 PASS** (55/55 held-out live DOM utterances, 0 wrong-field).
