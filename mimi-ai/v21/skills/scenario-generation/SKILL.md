---
name: scenario-generation
description: Tự sinh tình huống mới từ coverage gaps của workflow/field/dependency graph.
version: "21.0.0"
---

# scenario-generation

## Purpose
Tự sinh tình huống mới từ coverage gaps của workflow/field/dependency graph.

## Runtime Implementation
- Wired into `ondemand-monitoring-web/scripts/mimi-v21/v21Runner.mjs` and `on-demand-monitoring-system/mimi-ai/v21/discovery/source_discovery.py`.

## Input / Output Contract
- Input: Real workspace source files, discovered workflow/field graphs, and live MiMi runtime turns.
- Output: Machine-readable JSON artifacts under `mimi-ai/v21/artifacts/` with deterministic pass/fail assertions.
