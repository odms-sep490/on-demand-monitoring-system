---
name: continuous-learning
description: Điều phối vòng lặp Discover → Generate → Simulate → Evaluate → Diagnose → Optimize → Promote có dừng an toàn.
version: "21.0.0"
---

# continuous-learning

## Purpose
Điều phối vòng lặp Discover → Generate → Simulate → Evaluate → Diagnose → Optimize → Promote có dừng an toàn.

## Runtime Implementation
- Wired into `ondemand-monitoring-web/scripts/mimi-v21/v21Runner.mjs` and `on-demand-monitoring-system/mimi-ai/v21/discovery/source_discovery.py`.

## Input / Output Contract
- Input: Real workspace source files, discovered workflow/field graphs, and live MiMi runtime turns.
- Output: Machine-readable JSON artifacts under `mimi-ai/v21/artifacts/` with deterministic pass/fail assertions.
