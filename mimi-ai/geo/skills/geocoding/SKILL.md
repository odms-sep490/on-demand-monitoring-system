---
name: hcmc-geocoding
description: Hybrid local-first HCMC geocoding over OpenStreetMap SQLite FTS5 + R-Tree index with legacy & current administrative mapping and external fallback.
---
# HCMC Geocoding Skill
1. Normalize Vietnamese transcript preserving house numbers, alley numbers (`hẻm / ngõ`), and numbered streets (`Đường số 12` != `Quận 12`).
2. Extract administrative hints (legacy district/ward + current HCMC administrative boundaries).
3. Query local SQLite FTS5 + R-Tree database first (`exact -> alias -> FTS5 -> RapidFuzz fuzzy -> spatial filter`).
4. Never fabricate coordinates. Never bulk-query public Nominatim/Photon.
5. Detect ambiguity (e.g., multiple campuses/branches) and ask 1 concise clarification before moving the map.
6. Verify resolved coordinates via reverse geocoding when confidence < 0.85.
