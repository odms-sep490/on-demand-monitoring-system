---
name: model-based-testing
description: Sinh quỹ đạo kiểm thử từ mô hình chuyển trạng thái workflow bằng equivalence partitioning, boundary & combinatorial testing.
version: "21.0.0"
---

# model-based-testing

## Purpose
Sinh quỹ đạo kiểm thử từ mô hình chuyển trạng thái workflow bằng equivalence partitioning, boundary & combinatorial testing.

## Runtime Implementation
- Wired into `ondemand-monitoring-web/scripts/mimi-v21/v21Runner.mjs` and `on-demand-monitoring-system/mimi-ai/v21/discovery/source_discovery.py`.

## Input / Output Contract
- Input: Real workspace source files, discovered workflow/field graphs, and live MiMi runtime turns.
- Output: Machine-readable JSON artifacts under `mimi-ai/v21/artifacts/` with deterministic pass/fail assertions.
