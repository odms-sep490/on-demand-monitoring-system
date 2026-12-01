---
name: root-cause-analysis
description: Phân loại 12 nhóm nguyên nhân gốc (prompt, intent, tool schema, workflow, FE state, BE validation, STT/TTS, race condition...).
version: "21.0.0"
---

# root-cause-analysis

## Purpose
Phân loại 12 nhóm nguyên nhân gốc (prompt, intent, tool schema, workflow, FE state, BE validation, STT/TTS, race condition...).

## Runtime Implementation
- Wired into `ondemand-monitoring-web/scripts/mimi-v21/v21Runner.mjs` and `on-demand-monitoring-system/mimi-ai/v21/discovery/source_discovery.py`.

## Input / Output Contract
- Input: Real workspace source files, discovered workflow/field graphs, and live MiMi runtime turns.
- Output: Machine-readable JSON artifacts under `mimi-ai/v21/artifacts/` with deterministic pass/fail assertions.
