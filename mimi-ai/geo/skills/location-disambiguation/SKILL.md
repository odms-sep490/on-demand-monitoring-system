---
name: hcmc-location-disambiguation
description: Ambiguity detection and multi-turn clarification for multi-branch landmarks, homonymous streets, and pending draw commands.
---
# Location Disambiguation Skill
- When multiple valid candidates match (e.g., "Đại học FPT", "Aeon", "Bến xe Miền Đông" cũ/mới, "Nhà Văn hóa Sinh viên" Quận 1 vs Làng Đại học), present up to 3 real candidates from the GeoDB and ask the user to choose.
- If the user combined a location search with a drawing command ("Tìm X rồi khoanh 3 ha") and X is ambiguous, store the drawing intent in `pendingDrawingCommand`, clarify X first, and NEVER draw at the old location!
- Distinguish "Nhà Văn hóa Sinh viên" from "Nhà Văn hóa Thanh niên".
