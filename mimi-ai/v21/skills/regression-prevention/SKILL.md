---
name: regression-prevention
description: Chặn mọi candidate patch hoặc prompt mới gây critical regression, wrong-field mutation hoặc unauthorized submission.
version: "21.0.0"
---

# regression-prevention

## Purpose
Chặn mọi candidate patch hoặc prompt mới gây critical regression, wrong-field mutation hoặc unauthorized submission.

## Runtime Implementation
- Wired into `ondemand-monitoring-web/scripts/mimi-v21/v21Runner.mjs` and `on-demand-monitoring-system/mimi-ai/v21/discovery/source_discovery.py`.

## Input / Output Contract
- Input: Real workspace source files, discovered workflow/field graphs, and live MiMi runtime turns.
- Output: Machine-readable JSON artifacts under `mimi-ai/v21/artifacts/` with deterministic pass/fail assertions.
