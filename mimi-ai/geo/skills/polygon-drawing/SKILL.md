---
name: hcmc-polygon-drawing
description: Autonomous GeoJSON Polygon generation, boundary-based drawing, buffer/resize/move/rotate, and geometry validation.
---
# Polygon Drawing Skill
- GeoJSON ring order is strictly `[longitude, latitude]`, counterclockwise, closed (`first === last`, `>= 4` points).
- Boundary-based drawing ("khoanh toàn bộ trường / khuôn viên / công viên"): query real polygon geometry from local GeoDB. If only a point/bbox exists, report the limitation honestly and ask for area/radius instead of claiming exact boundary.
- Validate: finite coordinates, closed ring, non-empty, no self-intersection, area > 0, within HCMC service area.
- Never claim flight permit approval just because a monitoring polygon was drawn.
