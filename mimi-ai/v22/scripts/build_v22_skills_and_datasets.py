"""
MiMi AI V22 — 15 Runtime Skills Builder & Structured Hard-Negative / STT / Location Dataset Generator.
"""
from __future__ import annotations

import json
import random
import time
from pathlib import Path

V22_ROOT = Path(__file__).resolve().parents[1]
SKILLS_DIR = V22_ROOT / "skills"
DATASETS_DIR = V22_ROOT / "datasets"

V22_SKILLS = [
    ("vietnamese-context-understanding", "Hiểu ngữ nghĩa tiếng Việt tự nhiên dựa trên step, pendingField, lastQuestion và lịch sử hội thoại."),
    ("contextual-stt-correction", "Sửa lỗi STT theo ngữ cảnh & ngữ âm ('Phong cần' -> 'Không cần', 'khoan hình chữ nhật vào khâu đó' -> 'khoanh hình chữ nhật vào khu đó')."),
    ("phonetic-entity-resolution", "Khôi phục địa danh/thực thể bị STT bóp méo ('Nhà Quang nói sinh viên' -> xác nhận 'Nhà Văn hóa Sinh viên')."),
    ("short-answer-understanding", "Giải nghĩa câu trả lời ngắn ('Qua', 'Khỏi', 'Ừ', 'Rồi', 'Đã rồi', 'Cái thứ hai') theo pending question."),
    ("vietnamese-location-search", "Nhận diện địa danh/quận/đường tiếng Việt và gọi local HCMC GeoDB + geocoding tool."),
    ("hcm-location-intelligence", "Tra cứu 73,373 bản ghi thật TP.HCM (đường, hẻm, POI, quận cũ/mới) và phân biệt tâm quận vs vị trí công trình."),
    ("conversation-reference-resolution", "Giải đại từ 'ở đó', 'vào khu đó', 'chỗ đó' theo selectedLocation hoặc lastMentionedLocation."),
    ("strict-tool-routing", "Áp dụng bảng quyền Intent -> Allowed/Forbidden Tools (chặn hoàn toàn 'hình chữ nhật' gọi tool ngày bay)."),
    ("field-mutation-guard", "Kiểm tra mọi field thay đổi trước khi commit FormState; chặn out-of-scope mutation và stale stateVersion."),
    ("map-autonomous-actions", "Tự tìm vị trí, ghim marker, zoom bản đồ, chọn công cụ vẽ hình chữ nhật/tròn/đa giác và hỏi kích thước khi thiếu."),
    ("intelligent-fallback-recovery", "Loại bỏ vòng lặp 'MiMi chưa rõ ý bạn lắm á'; phục hồi bằng câu hỏi xác nhận cụ thể."),
    ("autonomous-regression-discovery", "Tự phát hiện lỗi mới, khử trùng lặp theo root cause và sinh biến thể regression."),
    ("synthetic-dataset-generation", "Tự sinh dữ liệu huấn luyện/đánh giá đa vùng miền, STT nhiễu, hard negatives chia train/val/test."),
    ("prompt-self-optimization", "Chạy GEPA optimization có Promotion Gate và rollback trên held-out test độc lập."),
    ("voice-evaluation", "Đánh giá WER, CER, Entity, Intent và Form accuracy trên pipeline Audio -> STT -> Form."),
]


def main() -> None:
    t0 = time.perf_counter()
    SKILLS_DIR.mkdir(parents=True, exist_ok=True)
    DATASETS_DIR.mkdir(parents=True, exist_ok=True)

    for name, desc in V22_SKILLS:
        d = SKILLS_DIR / name
        d.mkdir(parents=True, exist_ok=True)
        (d / "SKILL.md").write_text(
            f"""---
name: {name}
description: {desc}
version: "22.0.0"
---

# {name}

## Runtime Implementation
- `ondemand-monitoring-web/src/features/customer/lib/createOrder/mimiV22/contextualSttCorrectorV22.ts`
- `ondemand-monitoring-web/src/features/customer/lib/createOrder/mimiV22/strictToolGuardV22.ts`
- `ondemand-monitoring-web/src/features/customer/lib/createOrder/mimiV22/intelligentBrainV22.ts`

## Description
{desc}
""",
            encoding="utf-8",
        )

    # Generate deduplicated hard-negative & V22 benchmark dataset (train/val/test)
    rng = random.Random(20261130)
    seed_cases = [
        {"group": "stt_correction", "raw": "Phong cần.", "step": 1, "pendingField": "attachments", "expectedIntent": "SKIP_OPTIONAL_FIELD", "forbiddenFields": ["preferredDateFrom", "serviceId"]},
        {"group": "short_answer", "raw": "Qua.", "step": 1, "pendingField": "attachments", "expectedIntent": "SKIP_OPTIONAL_FIELD", "forbiddenFields": ["preferredDateFrom", "serviceId"]},
        {"group": "hard_negative_date_trap", "raw": "Tôi muốn bạn khoan hình chữ nhật vào khâu đó.", "step": 2, "pendingField": "coverageArea", "expectedIntent": "SELECT_GEOMETRY", "forbiddenFields": ["preferredDateFrom", "preferredTimeId"]},
        {"group": "location_understanding", "raw": "Con muốn tìm vị trí của nhà văn hóa sinh viên.", "step": 2, "pendingField": "address", "expectedIntent": "SEARCH_LOCATION", "forbiddenFields": ["preferredDateFrom"]},
        {"group": "phonetic_entity", "raw": "Nhà Quang nói sinh viên.", "step": 2, "pendingField": "address", "expectedIntent": "SEARCH_LOCATION", "requiresConfirmation": True, "forbiddenFields": ["preferredDateFrom"]},
        {"group": "location_understanding", "raw": "Nhà văn hóa sinh viên.", "step": 2, "pendingField": "address", "expectedIntent": "SEARCH_LOCATION", "forbiddenFields": ["preferredDateFrom"]},
        {"group": "location_understanding", "raw": "Quận 12.", "step": 2, "pendingField": "address", "expectedIntent": "SEARCH_LOCATION", "forbiddenFields": ["preferredDateFrom"]},
        {"group": "verify_before_response", "raw": "Đã rồi.", "step": 2, "pendingField": "coverageArea", "expectedIntent": "CONFIRM", "forbiddenFields": ["preferredDateFrom"]},
        {"group": "hard_negative_date_trap", "raw": "Khoanh 12 hecta.", "step": 2, "pendingField": "coverageArea", "expectedIntent": "UPDATE_AREA", "forbiddenFields": ["preferredDateFrom"]},
        {"group": "hard_negative_geometry", "raw": "Không chọn hình tròn, chọn hình chữ nhật.", "step": 2, "pendingField": "coverageArea", "expectedIntent": "SELECT_GEOMETRY", "forbiddenFields": ["preferredDateFrom"]},
        {"group": "hard_negative_location", "raw": "Tìm đường số 12 ở Quận 12.", "step": 2, "pendingField": "address", "expectedIntent": "SEARCH_LOCATION", "forbiddenFields": ["preferredDateFrom"]},
    ]

    prefixes = ["", "Ờ ", "Dạ ", "Em ơi ", "MiMi ơi ", "Cho anh "]
    suffixes = ["", " nha", " nhé", " đi", " giúp mình"]
    records = []
    seen_keys = set()
    for base in seed_cases:
        for p in prefixes:
            for s in suffixes:
                utt = f"{p}{base['raw'].rstrip('.')}{s}".strip()
                key = (base["group"], utt.lower())
                if key in seen_keys:
                    continue
                seen_keys.add(key)
                records.append({**base, "id": f"v22-{len(records)+1:04d}", "utterance": utt})

    rng.shuffle(records)
    n = len(records)
    n_train = int(n * 0.70)
    n_val = int(n * 0.15)
    splits = {"train": records[:n_train], "val": records[n_train:n_train + n_val], "test": records[n_train + n_val:]}
    for name, rows in splits.items():
        with (DATASETS_DIR / f"{name}.jsonl").open("w", encoding="utf-8") as fh:
            for r in rows:
                fh.write(json.dumps(r, ensure_ascii=False) + "\n")

    summary = {
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "elapsedSeconds": round(time.perf_counter() - t0, 3),
        "runtimeSkillsCount": len(V22_SKILLS),
        "deduplicatedDatasetTotal": len(records),
        "splits": {k: len(v) for k, v in splits.items()},
    }
    (DATASETS_DIR / "v22_summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
