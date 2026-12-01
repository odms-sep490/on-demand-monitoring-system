---
name: autonomous-ui-exploration
description: Dùng Playwright khám phá DOM, accessibility tree, form fields, bản đồ, nút điều hướng và chụp screenshot.
version: "21.0.0"
---

# autonomous-ui-exploration

## Purpose
Dùng Playwright khám phá DOM, accessibility tree, form fields, bản đồ, nút điều hướng và chụp screenshot.

## Runtime Implementation
- Wired into `ondemand-monitoring-web/scripts/mimi-v21/v21Runner.mjs` and `on-demand-monitoring-system/mimi-ai/v21/discovery/source_discovery.py`.

## Input / Output Contract
- Input: Real workspace source files, discovered workflow/field graphs, and live MiMi runtime turns.
- Output: Machine-readable JSON artifacts under `mimi-ai/v21/artifacts/` with deterministic pass/fail assertions.
