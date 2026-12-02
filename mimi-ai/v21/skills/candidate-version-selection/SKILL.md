---
name: candidate-version-selection
description: Quản lý phiên bản prompt/patch, so sánh baseline vs candidate trên held-out test độc lập và hỗ trợ rollback.
version: "21.0.0"
---

# candidate-version-selection

## Purpose
Quản lý phiên bản prompt/patch, so sánh baseline vs candidate trên held-out test độc lập và hỗ trợ rollback.

## Runtime Implementation
- Wired into `ondemand-monitoring-web/scripts/mimi-v21/v21Runner.mjs` and `on-demand-monitoring-system/mimi-ai/v21/discovery/source_discovery.py`.

## Input / Output Contract
- Input: Real workspace source files, discovered workflow/field graphs, and live MiMi runtime turns.
- Output: Machine-readable JSON artifacts under `mimi-ai/v21/artifacts/` with deterministic pass/fail assertions.
