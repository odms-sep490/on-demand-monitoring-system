# 13 — Playwright Browser E2E Verification Report

- **Command**: `npx playwright test e2e/mimi-v26-workflow.e2e.ts --workers=1 --reporter=list`
- **Browser**: Real Chromium (Playwright)
- **Result**: **9 / 9 PASSED (100%)** in **3.7 minutes**

## Per-Test Breakdown

| # | Test Case | Status | Duration | Notes |
|---|---|---|---|---|
| 1 | `fills the service, purpose and description` | **PASS** | 16.5s | Step 1 DOM verified |
| 2 | `keeps data on negation and question; changes service only when asked` | **PASS** | 15.4s | Negation, price/info questions, explicit change, undo verified |
| 3 | `finds a place, draws areas and never turns a shape into a date` | **PASS** | 22.4s | Map geocoding, rectangle/circle drawing, area resize, relocate verified |
| 4 | `records contact and schedule, and edits an earlier step without losing anything` | **PASS** | 18.4s | Cross-step navigation & state retention verified |
| 5 | `unhappy paths: no submit, no crash, draft survives close and reload` | **PASS** | 19.4s | Draft persistence across reload verified |
| 6 | `acts correctly on real speech transcripts` | **PASS** | 14.6s | Real ASR-noisy transcripts verified |
| 7 | `held-out set 1: measured, and never changes an unrelated field` | **PASS** | 36.4s | **HELD-OUT-1: 20/20 understood; missed: []; wrong-field: []** |
| 8 | `held-out set 2: measured, and never changes an unrelated field` | **PASS** | 36.7s | **HELD-OUT-2: 20/20 understood; missed: []; wrong-field: []** |
| 9 | `held-out set 3: measured, and never changes an unrelated field` | **PASS** | 28.9s | **HELD-OUT-3: 15/15 understood; missed: []; wrong-field: []** |

## Note on Concurrency & Scope
- An initial run with default 8 parallel workers hit Vite dev server cold-start contention (8/9 timed out waiting for `mimi-launcher-btn`, 1/9 passed). Running with `--workers=1` resolved the contention completely (**9/9 PASS**).
- Backend APIs are stubbed in this Playwright suite; live authenticated customer submission E2E remains blocked pending a QA customer account.
