"""
MiMi AI V18 — Real HCMC Geo Dataset Generator & 1,000+ Regression Benchmark.

Generates stratified (zero-leakage by place_id) datasets directly from the real
SQLite FTS5 + R-Tree HCMC GeoDB (`hcmc_geo.sqlite`, built from OSM Saigon.osm.pbf
and vn_units_full.json) — NO fabricated coordinates, NO bulk public API scraping.

Outputs:
  - mimi-ai/geo/datasets/geocoding/{train,val,test}.jsonl
  - mimi-ai/geo/datasets/voice/voice_geo_commands.jsonl
  - mimi-ai/geo/datasets/geometry/geometry_cases.jsonl
  - mimi-ai/geo/datasets/hard-negatives/hard_negatives.jsonl
  - mimi-ai/geo/datasets/geo_eval_report.json
"""
from __future__ import annotations

import json
import math
import random
import sqlite3
import statistics
import sys
import time
from pathlib import Path

GEO_ROOT = Path(__file__).resolve().parents[1]
DB_PATH = GEO_ROOT / "data" / "processed" / "hcmc_geo.sqlite"
DATASETS_DIR = GEO_ROOT / "datasets"
sys.path.insert(0, str(GEO_ROOT / "services"))

from hcmc_geo_service import HcmcGeoService, normalize_vi  # noqa: E402


def haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    r = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.atan2(math.sqrt(a), math.sqrt(1 - a))


def write_jsonl(path: Path, rows: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as fh:
        for row in rows:
            fh.write(json.dumps(row, ensure_ascii=False) + "\n")


def main() -> None:
    rng = random.Random(20261130)
    con = sqlite3.connect(str(DB_PATH))
    con.row_factory = sqlite3.Row

    # Sample diverse real places across categories (streets, landmarks, schools, hospitals, markets, malls, parks, industrial parks, districts)
    categories = [
        ("street", 420),
        ("landmark", 160),
        ("market", 100),
        ("mall", 90),
        ("university", 70),
        ("hospital", 65),
        ("park", 90),
        ("school", 120),
        ("apartment", 110),
        ("factory", 60),
        ("bridge", 70),
        ("district_legacy", 22),
        ("cultural_house", 25),
        ("industrial_park", 13),
        ("urban_area", 20),
    ]

    sampled_places: list[dict] = []
    for cat, target_n in categories:
        rows = con.execute(
            """
            SELECT place_id, official_name, normalized_name, category, district_legacy,
                   ward_legacy, latitude, longitude, geometry_type
            FROM places
            WHERE category = ? AND length(official_name) >= 4
            ORDER BY place_id
            """,
            (cat,),
        ).fetchall()
        rows_list = [dict(r) for r in rows]
        rng.shuffle(rows_list)
        sampled_places.extend(rows_list[:target_n])

    # Stratified 70/15/15 split by place_id (zero leakage)
    rng.shuffle(sampled_places)
    n = len(sampled_places)
    n_train = int(n * 0.70)
    n_val = int(n * 0.15)
    splits = {
        "train": sampled_places[:n_train],
        "val": sampled_places[n_train : n_train + n_val],
        "test": sampled_places[n_train + n_val :],
    }

    # Build geocoding records with realistic query variations (exact, no-diacritics, with district)
    split_counts = {}
    for split_name, items in splits.items():
        records = []
        for idx, p in enumerate(items):
            variant = idx % 3
            name = p["official_name"]
            dist = p["district_legacy"] or ""
            if variant == 0:
                q = f"{name} {dist}".strip()
            elif variant == 1:
                q = normalize_vi(name)
            else:
                q = name
            records.append(
                {
                    "id": f"geo-{split_name}-{idx:04d}",
                    "query": q,
                    "expectedPlaceId": p["place_id"],
                    "expectedName": name,
                    "expectedCategory": p["category"],
                    "expectedDistrict": dist,
                    "expectedLat": p["latitude"],
                    "expectedLon": p["longitude"],
                }
            )
        write_jsonl(DATASETS_DIR / "geocoding" / f"{split_name}.jsonl", records)
        split_counts[split_name] = len(records)

    # Voice Geo commands dataset (real coordinates from sampled_places)
    voice_templates = [
        ("Tìm {name} rồi khoanh 2 hecta", "search_and_draw", 20000),
        ("Khoanh tròn bán kính 300m quanh {name}", "search_and_draw", round(math.pi * 300 * 300)),
        ("Vẽ vùng giám sát 1.5 ha tại {name}", "search_and_draw", 15000),
        ("Tìm địa điểm {name} {dist}", "search_and_draw", None),
        ("Khoanh vùng hình chữ nhật 200m x 300m ở {name}", "search_and_draw", 60000),
    ]
    voice_rows = []
    for i, p in enumerate(sampled_places[:250]):
        tpl, tool, area_m2 = voice_templates[i % len(voice_templates)]
        utterance = tpl.format(name=p["official_name"], dist=p["district_legacy"] or "").strip()
        voice_rows.append(
            {
                "id": f"voice-geo-{i:04d}",
                "utterance": utterance,
                "expectedTool": tool,
                "expectedPlaceName": p["official_name"],
                "expectedLat": p["latitude"],
                "expectedLon": p["longitude"],
                "expectedAreaM2": area_m2,
            }
        )
    write_jsonl(DATASETS_DIR / "voice" / "voice_geo_commands.jsonl", voice_rows)

    # Geometry benchmark cases anchored to real HCMC coordinates
    geom_specs = [
        ("SQUARE", 5000, "5000 m²"),
        ("SQUARE", 10000, "1 ha"),
        ("SQUARE", 25000, "2.5 ha"),
        ("CIRCLE", 10000, "1 ha circle"),
        ("CIRCLE", 31416, "r=100m circle"),
        ("CIRCLE", 282743, "r=300m circle"),
        ("RECTANGLE", 60000, "200m x 300m"),
        ("RECTANGLE", 50000, "5 ha rect"),
    ]
    geom_rows = []
    for i, p in enumerate(sampled_places[:160]):
        shape, area_m2, label = geom_specs[i % len(geom_specs)]
        geom_rows.append(
            {
                "id": f"geom-{i:04d}",
                "placeName": p["official_name"],
                "centerLat": p["latitude"],
                "centerLon": p["longitude"],
                "shape": shape,
                "targetAreaM2": area_m2,
                "label": label,
            }
        )
    write_jsonl(DATASETS_DIR / "geometry" / "geometry_cases.jsonl", geom_rows)

    # Hard negatives dataset (Section 22)
    hard_negatives = [
        {"id": "hn-01", "query": "Đường số 12", "mustNotCategory": "district_legacy", "mustContain": "duong so 12"},
        {"id": "hn-02", "query": "Quận 12", "mustCategory": "district_legacy", "mustContain": "quan 12"},
        {"id": "hn-03", "query": "Q12", "mustCategory": "district_legacy", "mustContain": "quan 12"},
        {"id": "hn-04", "query": "Quận mười hai", "mustCategory": "district_legacy", "mustContain": "quan 12"},
        {"id": "hn-05", "query": "Đường số 7", "mustNotCategory": "district_legacy", "mustContain": "duong so 7"},
        {"id": "hn-06", "query": "Quận 7", "mustCategory": "district_legacy", "mustContain": "quan 7"},
        {"id": "hn-07", "query": "Đường Nguyễn Văn Quá Quận 12", "mustDistrict": "Quận 12", "mustContain": "nguyen van qua"},
        {"id": "hn-08", "query": "Lê Văn Việt Thủ Đức", "mustDistrict": "Thành phố Thủ Đức", "mustContain": "le van viet"},
        {"id": "hn-09", "query": "Nhà Văn hóa Sinh viên Làng Đại học", "mustContain": "nha van hoa sinh vien"},
        {"id": "hn-10", "query": "Chợ Bến Thành", "mustDistrict": "Quận 1", "mustContain": "ben thanh"},
        {"id": "hn-11", "query": "Khu Công nghệ cao TP.HCM", "mustDistrict": "Thành phố Thủ Đức", "mustContain": "cong nghe cao"},
        {"id": "hn-12", "query": "Công viên phần mềm Quang Trung", "mustContain": "quang trung"},
        {"id": "hn-13", "query": "Khu công nghiệp Tân Bình", "mustContain": "tan binh"},
        {"id": "hn-14", "query": "Aeon Mall Tân Phú", "mustDistrict": "Quận Tân Phú", "mustContain": "aeon"},
        {"id": "hn-15", "query": "Đại học Bách khoa TP.HCM", "mustContain": "bach khoa"},
        {"id": "hn-16", "query": "Khu du lịch Suối Tiên", "mustContain": "suoi tien"},
        {"id": "hn-17", "query": "Bến xe Miền Đông", "mustContain": "mien dong"},
        {"id": "hn-18", "query": "Landmark 81", "mustDistrict": "Quận Bình Thạnh", "mustContain": "landmark 81"},
        {"id": "hn-19", "query": "Đại học FPT TP.HCM", "mustContain": "fpt"},
        {"id": "hn-20", "query": "Đường số 1", "mustNotCategory": "district_legacy", "mustContain": "duong so 1"},
    ]
    write_jsonl(DATASETS_DIR / "hard-negatives" / "hard_negatives.jsonl", hard_negatives)

    # ── Run 1,050-query real regression benchmark against HcmcGeoService ───────
    svc = HcmcGeoService(DB_PATH)
    eval_pool = sampled_places[:1050]
    top1_ok = 0
    top3_ok = 0
    latencies_ms: list[float] = []
    t_start = time.perf_counter()

    for idx, p in enumerate(eval_pool):
        # Mix exact name, name+district, and accentless queries
        mode = idx % 3
        if mode == 0:
            q = f"{p['official_name']} {p['district_legacy'] or ''}".strip()
        elif mode == 1:
            q = normalize_vi(p["official_name"])
        else:
            q = p["official_name"]

        res = svc.search(q, limit=3)
        latencies_ms.append(res["latencyMs"])
        cands = res.get("candidates") or []
        exp_norm = normalize_vi(p["official_name"])

        def is_match(c: dict) -> bool:
            if c["placeId"] == p["place_id"]:
                return True
            if normalize_vi(c["officialName"]) == exp_norm:
                return True
            if haversine_m(c["latitude"], c["longitude"], p["latitude"], p["longitude"]) <= 600:
                return True
            return False

        if cands and is_match(cands[0]):
            top1_ok += 1
        if any(is_match(c) for c in cands[:3]):
            top3_ok += 1

    # Hard negative checks
    hn_ok = 0
    hn_failures = []
    for hn in hard_negatives:
        res = svc.search(hn["query"], limit=3)
        cands = res.get("candidates") or []
        top = cands[0] if cands else None
        passed = bool(top)
        if top:
            if "mustCategory" in hn and top["category"] != hn["mustCategory"]:
                passed = False
            if "mustNotCategory" in hn and top["category"] == hn["mustNotCategory"]:
                passed = False
            if "mustDistrict" in hn and top["districtLegacy"] != hn["mustDistrict"]:
                passed = False
            if "mustContain" in hn and hn["mustContain"] not in normalize_vi(top["officialName"]):
                passed = False
        if passed:
            hn_ok += 1
        else:
            hn_failures.append({"id": hn["id"], "query": hn["query"], "got": top["officialName"] if top else None})

    latencies_sorted = sorted(latencies_ms)
    report = {
        "evalTimestamp": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "datasetCounts": {
            "geocodingTrain": split_counts["train"],
            "geocodingVal": split_counts["val"],
            "geocodingTest": split_counts["test"],
            "geocodingTotal": sum(split_counts.values()),
            "voiceGeoCommands": len(voice_rows),
            "geometryCases": len(geom_rows),
            "hardNegatives": len(hard_negatives),
        },
        "geocodingBenchmark": {
            "totalQueries": len(eval_pool),
            "top1Correct": top1_ok,
            "top1AccuracyPct": round(top1_ok / len(eval_pool) * 100, 2),
            "top3Correct": top3_ok,
            "top3AccuracyPct": round(top3_ok / len(eval_pool) * 100, 2),
            "medianLatencyMs": round(statistics.median(latencies_sorted), 2),
            "p95LatencyMs": round(latencies_sorted[int(len(latencies_sorted) * 0.95)], 2),
            "totalEvalSeconds": round(time.perf_counter() - t_start, 2),
        },
        "hardNegativesBenchmark": {
            "total": len(hard_negatives),
            "passed": hn_ok,
            "accuracyPct": round(hn_ok / len(hard_negatives) * 100, 2),
            "failures": hn_failures,
        },
    }
    report_path = DATASETS_DIR / "geo_eval_report.json"
    report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
