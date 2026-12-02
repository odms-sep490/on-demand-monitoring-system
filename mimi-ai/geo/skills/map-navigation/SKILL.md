---
name: hcmc-map-navigation
description: Context-aware Leaflet viewport control, auto-zoom by precision level, layer switching, and pan vs polygon move separation.
---
# Map Navigation Skill
- Auto-zoom by result geometry type:
  - `house_number / poi / point` -> zoom 17
  - `street / road` -> fit street bounds (or zoom 16)
  - `campus / polygon` -> `fitBounds(polygon, padding: 48)`
  - `district / ward / admin` -> `fitBounds(adminBounds)` (zoom 13-14)
  - After drawing monitoring area -> `fitBounds(areaBounds, padding: 48)`
- Distinguish viewport pan (`di chuyển bản đồ qua trái`) from polygon translation (`dịch vùng sang phải 50 mét`).
- Distinguish map zoom (`zoom gần hơn`) from area resize (`tăng diện tích gấp đôi`, `mở rộng thêm 1 ha`).
