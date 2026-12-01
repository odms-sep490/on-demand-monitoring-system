---
name: synthetic-customer-simulation
description: Mô phỏng 17 nhân cách khách hàng thực tế hội thoại đa lượt (5–50 turns) với MiMi.
version: "21.0.0"
---

# synthetic-customer-simulation

## Purpose
Mô phỏng 17 nhân cách khách hàng thực tế hội thoại đa lượt (5–50 turns) với MiMi.

## Runtime Implementation
- Wired into `ondemand-monitoring-web/scripts/mimi-v21/v21Runner.mjs` and `on-demand-monitoring-system/mimi-ai/v21/discovery/source_discovery.py`.

## Input / Output Contract
- Input: Real workspace source files, discovered workflow/field graphs, and live MiMi runtime turns.
- Output: Machine-readable JSON artifacts under `mimi-ai/v21/artifacts/` with deterministic pass/fail assertions.
