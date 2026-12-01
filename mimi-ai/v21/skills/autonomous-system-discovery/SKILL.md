---
name: autonomous-system-discovery
description: Quét mã nguồn FE/BE để tự dựng Knowledge Graph, Workflow Graph, Field/Tool/Dependency/Validation Registry.
version: "21.0.0"
---

# autonomous-system-discovery

## Purpose
Quét mã nguồn FE/BE để tự dựng Knowledge Graph, Workflow Graph, Field/Tool/Dependency/Validation Registry.

## Runtime Implementation
- Wired into `ondemand-monitoring-web/scripts/mimi-v21/v21Runner.mjs` and `on-demand-monitoring-system/mimi-ai/v21/discovery/source_discovery.py`.

## Input / Output Contract
- Input: Real workspace source files, discovered workflow/field graphs, and live MiMi runtime turns.
- Output: Machine-readable JSON artifacts under `mimi-ai/v21/artifacts/` with deterministic pass/fail assertions.
