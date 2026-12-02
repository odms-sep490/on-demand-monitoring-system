---
name: tool-evaluation
description: Đánh giá độ chính xác chọn tool, tham số tool, side-effects và 0 wrong-field mutation.
version: "21.0.0"
---

# tool-evaluation

## Purpose
Đánh giá độ chính xác chọn tool, tham số tool, side-effects và 0 wrong-field mutation.

## Runtime Implementation
- Wired into `ondemand-monitoring-web/scripts/mimi-v21/v21Runner.mjs` and `on-demand-monitoring-system/mimi-ai/v21/discovery/source_discovery.py`.

## Input / Output Contract
- Input: Real workspace source files, discovered workflow/field graphs, and live MiMi runtime turns.
- Output: Machine-readable JSON artifacts under `mimi-ai/v21/artifacts/` with deterministic pass/fail assertions.
