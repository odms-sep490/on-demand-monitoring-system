---
name: hcmc-area-calculation
description: Accurate Vietnamese area & distance unit parsing and geodesic geometry calculation with <0.5% area error.
---
# Area Calculation & Geodesic Drawing Skill
- Units: `1 ha = 10,000 m²`, `1 km² = 100 ha = 1,000,000 m²`, `1 km = 1,000 m`.
- Spoken Vietnamese numbers: `hai phẩy năm hecta = 2.5 ha`, `hai hecta rưỡi = 2.5 ha`, `nửa hecta = 0.5 ha`, `một cây rưỡi = 1,500 m`.
- Distinguish area (`ha`, `m²`, `km²`) from linear distance (`m`, `km`, `bán kính`, `đường kính`). Never turn `5 ha` into `radius 5 km`.
- Formulas:
  - Circle radius: `r = sqrt(area_m2 / PI)`
  - Square side: `s = sqrt(area_m2)`
  - Rectangle: `w = sqrt(area_m2 / aspect_ratio)`, `l = w * aspect_ratio`
- Use spherical/geodesic projection (`cos(lat)` longitude scaling & haversine/great-circle destination), never add meters directly to lat/lon.
- Measure resulting geodesic polygon area and iteratively scale if error > 0.5%.
