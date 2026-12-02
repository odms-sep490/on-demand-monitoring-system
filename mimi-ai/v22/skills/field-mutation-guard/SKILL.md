---
name: field-mutation-guard
description: Kiểm tra mọi field thay đổi trước khi commit FormState; chặn out-of-scope mutation và stale stateVersion.
version: "22.0.0"
---

# field-mutation-guard

## Runtime Implementation
- `ondemand-monitoring-web/src/features/customer/lib/createOrder/mimiV22/contextualSttCorrectorV22.ts`
- `ondemand-monitoring-web/src/features/customer/lib/createOrder/mimiV22/strictToolGuardV22.ts`
- `ondemand-monitoring-web/src/features/customer/lib/createOrder/mimiV22/intelligentBrainV22.ts`

## Description
Kiểm tra mọi field thay đổi trước khi commit FormState; chặn out-of-scope mutation và stale stateVersion.
