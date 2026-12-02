---
name: hcmc-address-understanding
description: Vietnamese address normalization, legacy HCMC district/ward aliasing, spoken number conversion, and hard-negative disambiguation.
---
# HCMC Address Understanding Skill
- Expand abbreviations: `Q12/Q.12/Quận mười hai -> Quận 12`, `TPHCM/SG -> Thành phố Hồ Chí Minh`, `TP Thủ Đức -> Thủ Đức`, `KCN -> Khu công nghiệp`, `KCX -> Khu chế xuất`, `QL1A -> Quốc lộ 1A`.
- Preserve numeric tokens: distinguish `Đường số 12` (street) from `Quận 12` (legacy district), `Đường số 7` from `Quận 7`.
- Never substitute a street name with an unrelated landmark purely by string similarity.
- Maintain multi-turn administrative filter (e.g., Turn 1 "Tìm Quận 12" + Turn 2 "Nguyễn Văn Quá" -> street "Nguyễn Văn Quá" inside legacy Quận 12).
