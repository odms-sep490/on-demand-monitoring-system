---
name: prompt-optimization
description: Tối ưu prompt/instructions có giới hạn ngân sách theo chuẩn DSPy/GEPA trên tập failed cases & traces.
version: "21.0.0"
---

# prompt-optimization

## Purpose
Tối ưu prompt/instructions có giới hạn ngân sách theo chuẩn DSPy/GEPA trên tập failed cases & traces.

## Runtime Implementation
- Wired into `ondemand-monitoring-web/scripts/mimi-v21/v21Runner.mjs` and `on-demand-monitoring-system/mimi-ai/v21/discovery/source_discovery.py`.

## Input / Output Contract
- Input: Real workspace source files, discovered workflow/field graphs, and live MiMi runtime turns.
- Output: Machine-readable JSON artifacts under `mimi-ai/v21/artifacts/` with deterministic pass/fail assertions.
