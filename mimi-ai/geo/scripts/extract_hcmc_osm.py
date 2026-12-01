"""
Real OpenStreetMap PBF extractor & SQLite FTS5 + R-Tree builder for HCMC GeoAI (MiMi V18).

Reads:
  - mimi-ai/geo/data/raw/Saigon.osm.pbf (or vietnam-latest.osm.pbf if present)
  - mimi-ai/geo/data/admin-boundaries/vn_units_full.json
  - mimi-ai/geo/knowledge/hcmc-admin-mapping.json

Outputs:
  - mimi-ai/geo/data/processed/hcmc_geo.sqlite (places + places_fts FTS5 + places_rtree R-Tree)
  - mimi-ai/geo/data/processed/geo_stats.json (exact real counts per category)
  - mimi-ai/geo/knowledge/geo-hotwords.txt (real extracted hotwords)
"""
from __future__ import annotations

import json
import math
import os
import re
import sqlite3
import time
import unicodedata
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path

import osmium

GEO_ROOT = Path(__file__).resolve().parents[1]
RAW_DIR = GEO_ROOT / "data" / "raw"
PROCESSED_DIR = GEO_ROOT / "data" / "processed"
ADMIN_DIR = GEO_ROOT / "data" / "admin-boundaries"
KNOWLEDGE_DIR = GEO_ROOT / "knowledge"
DB_PATH = PROCESSED_DIR / "hcmc_geo.sqlite"
STATS_PATH = PROCESSED_DIR / "geo_stats.json"
HOTWORDS_PATH = KNOWLEDGE_DIR / "geo-hotwords.txt"

# Broad HCMC metropolitan bounding box covering all 22 legacy districts + surrounding post-merger areas
HCMC_BBOX = (106.30, 10.33, 107.18, 11.18)  # min_lon, min_lat, max_lon, max_lat


def normalize_vi(text: str) -> str:
    if not text:
        return ""
    s = text.lower().replace("đ", "d")
    s = unicodedata.normalize("NFD", s)
    s = "".join(ch for ch in s if unicodedata.category(ch) != "Mn")
    s = re.sub(r"[^a-z0-9/\s-]", " ", s)
    return re.sub(r"\s+", " ", s).strip()


def load_legacy_districts() -> list[dict]:
    mapping_path = KNOWLEDGE_DIR / "hcmc-admin-mapping.json"
    if not mapping_path.is_file():
        return []
    return json.loads(mapping_path.read_text(encoding="utf-8")).get("legacyDistricts", [])


LEGACY_DISTRICTS = load_legacy_districts()


def infer_legacy_district(lon: float, lat: float, addr_district: str = "") -> str:
    if addr_district:
        norm_d = normalize_vi(addr_district)
        for d in LEGACY_DISTRICTS:
            if norm_d == normalize_vi(d["officialName"]) or norm_d in d.get("aliases", []):
                return d["officialName"]
        return addr_district
    best_name = ""
    best_area = float("inf")
    for d in LEGACY_DISTRICTS:
        min_lon, min_lat, max_lon, max_lat = d["bbox"]
        if min_lon <= lon <= max_lon and min_lat <= lat <= max_lat:
            area = (max_lon - min_lon) * (max_lat - min_lat)
            if area < best_area:
                best_area = area
                best_name = d["officialName"]
    return best_name


def classify_osm_tags(tags: dict[str, str], osm_type: str) -> tuple[str, str] | None:
    """Returns (category, address_precision) or None if not relevant."""
    name = tags.get("name", "").strip()
    housenumber = tags.get("addr:housenumber", "").strip()
    street = tags.get("addr:street", "").strip()

    if tags.get("boundary") == "administrative" and name:
        lvl = tags.get("admin_level", "")
        if lvl in ("6", "5"):
            return ("district_legacy", "district")
        if lvl in ("8", "7"):
            return ("ward", "ward")
        return ("admin_boundary", "admin")

    if "highway" in tags:
        hw = tags["highway"]
        if hw in ("motorway", "trunk", "primary") and name:
            return ("highway", "street")
        if tags.get("bridge") == "yes" and name:
            return ("bridge", "point")
        if hw in ("secondary", "tertiary", "residential", "unclassified", "living_street", "service", "road", "pedestrian") and name:
            norm = normalize_vi(name)
            if norm.startswith("hem ") or norm.startswith("ngo "):
                return ("alley", "street")
            return ("street", "street")
        if hw in ("motorway_junction", "traffic_signals", "mini_roundabout") and name:
            return ("intersection", "point")

    if tags.get("bridge") == "yes" and name:
        return ("bridge", "point")

    if housenumber and street:
        return ("house_address", "house_number")

    amenity = tags.get("amenity", "")
    shop = tags.get("shop", "")
    leisure = tags.get("leisure", "")
    landuse = tags.get("landuse", "")
    building = tags.get("building", "")
    place = tags.get("place", "")
    natural = tags.get("natural", "")
    waterway = tags.get("waterway", "")
    tourism = tags.get("tourism", "")

    if amenity in ("university", "college") and name:
        return ("university", "campus" if osm_type != "node" else "poi")
    if amenity in ("school", "kindergarten") and name:
        return ("school", "campus" if osm_type != "node" else "poi")
    if amenity in ("community_centre", "arts_centre", "social_centre", "theatre") and name:
        return ("cultural_house", "campus" if osm_type != "node" else "poi")
    if amenity in ("hospital", "clinic") and name:
        return ("hospital", "campus" if osm_type != "node" else "poi")
    if amenity == "marketplace" and name:
        return ("market", "poi")
    if shop in ("mall", "department_store", "supermarket") and name:
        return ("mall", "campus" if osm_type != "node" else "poi")
    if leisure in ("park", "garden", "nature_reserve", "stadium", "sports_centre") and name:
        return ("park", "campus" if osm_type != "node" else "poi")
    if landuse == "industrial" and name:
        norm = normalize_vi(name)
        if "cong nghe cao" in norm or "hi-tech" in norm or "hitech" in norm or "quang trung" in norm:
            return ("hitech_park", "campus")
        if "khu cong nghiep" in norm or "kcn" in norm or "kcx" in norm:
            return ("industrial_park", "campus")
        return ("factory", "campus")
    if landuse == "construction" and name:
        return ("construction", "campus")
    if landuse == "forest" or natural == "wood":
        if name:
            return ("forest", "campus")
    if landuse == "residential" and name:
        norm = normalize_vi(name)
        if "khu do thi" in norm or "vinhomes" in norm or "phu my hung" in norm:
            return ("urban_area", "campus")
        return ("residential", "campus")
    if building in ("apartments", "residential") and name:
        return ("apartment", "campus" if osm_type != "node" else "poi")
    if building in ("industrial", "warehouse", "factory") and name:
        return ("factory", "campus" if osm_type != "node" else "poi")
    if building == "construction" and name:
        return ("construction", "campus" if osm_type != "node" else "poi")
    if building and name:
        return ("building", "campus" if osm_type != "node" else "poi")
    if place in ("suburb", "quarter", "neighbourhood", "hamlet", "village") and name:
        return ("neighborhood", "ward")
    if place in ("city_block", "square", "locality") and name:
        return ("landmark", "poi")
    if waterway in ("river", "canal", "stream") and name:
        return ("waterway", "street")
    if natural == "water" and name:
        return ("lake", "campus" if osm_type != "node" else "poi")
    if tourism in ("attraction", "theme_park", "museum", "viewpoint", "hotel") and name:
        return ("landmark", "poi")
    if (amenity or shop or tags.get("office") or tags.get("public_transport") or tags.get("railway") == "station") and name:
        return ("poi", "poi")

    return None


def make_aliases(name: str, tags: dict[str, str], category: str) -> tuple[str, str]:
    aliases = set()
    old_names = set()
    for k in ("alt_name", "short_name", "name:vi", "name:en", "loc_name", "official_name"):
        v = tags.get(k, "").strip()
        if v and v != name:
            aliases.add(v)
    for k in ("old_name", "old_name:vi"):
        v = tags.get(k, "").strip()
        if v:
            old_names.add(v)
    norm = normalize_vi(name)
    if norm.startswith("duong "):
        aliases.add(name[6:].strip())
    if "khu cong nghiep" in norm:
        aliases.add(re.sub(r"(?i)khu\s+công\s+nghiệp", "KCN", name))
    if "khu cong nghe cao" in norm:
        aliases.add("KCNC")
        aliases.add("SHTP")
    if "dai hoc" in norm:
        aliases.add(re.sub(r"(?i)trường\s+đại\s+học|đại\s+học", "ĐH", name).strip())
    if "nha van hoa sinh vien" in norm:
        aliases.add("NVH Sinh viên")
        aliases.add("Nhà Văn hóa Sinh viên Làng Đại học")
    if "cong vien phan mem quang trung" in norm:
        aliases.add("QTSC")
    return (" | ".join(sorted(aliases)), " | ".join(sorted(old_names)))


class HcmcOsmExtractor(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        self.records: list[dict] = []
        self.street_groups: dict[tuple[str, str], dict] = {}
        self.stats = Counter()

    def _in_bbox(self, lon: float, lat: float) -> bool:
        return HCMC_BBOX[0] <= lon <= HCMC_BBOX[2] and HCMC_BBOX[1] <= lat <= HCMC_BBOX[3]

    def node(self, n):
        if not n.location.valid() or not n.tags:
            return
        lon, lat = n.location.lon, n.location.lat
        if not self._in_bbox(lon, lat):
            return
        tags = {t.k: t.v for t in n.tags}
        cls = classify_osm_tags(tags, "node")
        if not cls:
            return
        category, precision = cls
        name = tags.get("name", "").strip()
        housenumber = tags.get("addr:housenumber", "").strip()
        street = tags.get("addr:street", "").strip()
        if category == "house_address" and not name:
            name = f"{housenumber} {street}".strip()
        if not name:
            return
        district_legacy = infer_legacy_district(lon, lat, tags.get("addr:district", ""))
        ward_legacy = tags.get("addr:suburb", "") or tags.get("addr:ward", "")
        aliases, old_names = make_aliases(name, tags, category)
        self.records.append({
            "place_id": f"osm_node_{n.id}",
            "osm_id": str(n.id),
            "osm_type": "node",
            "official_name": name,
            "normalized_name": normalize_vi(name),
            "aliases": aliases,
            "old_names": old_names,
            "category": category,
            "street_name": street or (name if category in ("street", "alley", "highway") else ""),
            "house_number": housenumber,
            "ward_current": ward_legacy,
            "ward_legacy": ward_legacy,
            "district_legacy": district_legacy,
            "city_current": "Thành phố Hồ Chí Minh",
            "province_legacy": "Thành phố Hồ Chí Minh",
            "latitude": round(lat, 7),
            "longitude": round(lon, 7),
            "min_lon": round(lon, 7),
            "max_lon": round(lon, 7),
            "min_lat": round(lat, 7),
            "max_lat": round(lat, 7),
            "geometry": None,
            "geometry_type": "Point",
            "confidence": 0.9 if precision in ("house_number", "poi") else 0.85,
            "address_precision": precision,
        })
        self.stats[category] += 1

    def way(self, w):
        if not w.tags:
            return
        tags = {t.k: t.v for t in w.tags}
        cls = classify_osm_tags(tags, "way")
        if not cls:
            return
        coords: list[tuple[float, float]] = []
        for nd in w.nodes:
            if nd.location.valid():
                coords.append((nd.location.lon, nd.location.lat))
        if not coords:
            return
        lons = [c[0] for c in coords]
        lats = [c[1] for c in coords]
        min_lon, max_lon = min(lons), max(lons)
        min_lat, max_lat = min(lats), max(lats)
        cx = (min_lon + max_lon) / 2.0
        cy = (min_lat + max_lat) / 2.0
        if not self._in_bbox(cx, cy):
            return

        category, precision = cls
        name = tags.get("name", "").strip()
        housenumber = tags.get("addr:housenumber", "").strip()
        street = tags.get("addr:street", "").strip()
        if category == "house_address" and not name:
            name = f"{housenumber} {street}".strip()
        if not name:
            return

        district_legacy = infer_legacy_district(cx, cy, tags.get("addr:district", ""))
        ward_legacy = tags.get("addr:suburb", "") or tags.get("addr:ward", "")

        # Aggregate road/street/waterway segments by (normalized_name, district_legacy) to avoid 100 duplicate road segments
        if category in ("street", "alley", "highway", "waterway"):
            key = (normalize_vi(name), district_legacy)
            grp = self.street_groups.get(key)
            if grp is None:
                aliases, old_names = make_aliases(name, tags, category)
                self.street_groups[key] = {
                    "place_id": f"osm_way_{w.id}",
                    "osm_id": str(w.id),
                    "osm_type": "way",
                    "official_name": name,
                    "normalized_name": normalize_vi(name),
                    "aliases": aliases,
                    "old_names": old_names,
                    "category": category,
                    "street_name": name,
                    "house_number": "",
                    "ward_current": ward_legacy,
                    "ward_legacy": ward_legacy,
                    "district_legacy": district_legacy,
                    "city_current": "Thành phố Hồ Chí Minh",
                    "province_legacy": "Thành phố Hồ Chí Minh",
                    "min_lon": min_lon,
                    "max_lon": max_lon,
                    "min_lat": min_lat,
                    "max_lat": max_lat,
                    "segments": 1,
                    "confidence": 0.92,
                    "address_precision": precision,
                }
            else:
                grp["min_lon"] = min(grp["min_lon"], min_lon)
                grp["max_lon"] = max(grp["max_lon"], max_lon)
                grp["min_lat"] = min(grp["min_lat"], min_lat)
                grp["max_lat"] = max(grp["max_lat"], max_lat)
                grp["segments"] += 1
            return

        is_closed = len(coords) >= 4 and coords[0] == coords[-1]
        geom_json = None
        geom_type = "Point"
        if is_closed and len(coords) <= 120:
            geom_json = json.dumps(
                {"type": "Polygon", "coordinates": [[[round(x, 6), round(y, 6)] for x, y in coords]]},
                separators=(",", ":"),
            )
            geom_type = "Polygon"

        aliases, old_names = make_aliases(name, tags, category)
        self.records.append({
            "place_id": f"osm_way_{w.id}",
            "osm_id": str(w.id),
            "osm_type": "way",
            "official_name": name,
            "normalized_name": normalize_vi(name),
            "aliases": aliases,
            "old_names": old_names,
            "category": category,
            "street_name": street,
            "house_number": housenumber,
            "ward_current": ward_legacy,
            "ward_legacy": ward_legacy,
            "district_legacy": district_legacy,
            "city_current": "Thành phố Hồ Chí Minh",
            "province_legacy": "Thành phố Hồ Chí Minh",
            "latitude": round(cy, 7),
            "longitude": round(cx, 7),
            "min_lon": round(min_lon, 7),
            "max_lon": round(max_lon, 7),
            "min_lat": round(min_lat, 7),
            "max_lat": round(max_lat, 7),
            "geometry": geom_json,
            "geometry_type": geom_type,
            "confidence": 0.92 if geom_type == "Polygon" else 0.88,
            "address_precision": precision,
        })
        self.stats[category] += 1


def import_admin_units(records: list[dict], stats: Counter) -> None:
    # 1. Legacy HCMC districts from verified mapping
    for d in LEGACY_DISTRICTS:
        min_lon, min_lat, max_lon, max_lat = d["bbox"]
        cx = round((min_lon + max_lon) / 2.0, 7)
        cy = round((min_lat + max_lat) / 2.0, 7)
        records.append({
            "place_id": f"admin_legacy_{d['code'].lower()}",
            "osm_id": "",
            "osm_type": "admin",
            "official_name": d["officialName"],
            "normalized_name": normalize_vi(d["officialName"]),
            "aliases": " | ".join(d.get("aliases", [])),
            "old_names": d["officialName"],
            "category": "district_legacy",
            "street_name": "",
            "house_number": "",
            "ward_current": "",
            "ward_legacy": "",
            "district_legacy": d["officialName"],
            "city_current": "Thành phố Hồ Chí Minh",
            "province_legacy": "Thành phố Hồ Chí Minh",
            "latitude": cy,
            "longitude": cx,
            "min_lon": min_lon,
            "max_lon": max_lon,
            "min_lat": min_lat,
            "max_lat": max_lat,
            "geometry": None,
            "geometry_type": "Polygon",
            "confidence": 0.98,
            "address_precision": "district",
        })
        stats["district_legacy"] += 1

    # 2. Official wards from ThangLeQuoc/vietnamese-provinces-database
    vn_path = ADMIN_DIR / "vn_units_full.json"
    if not vn_path.is_file():
        return
    provinces = json.loads(vn_path.read_text(encoding="utf-8"))
    hcmc = next((p for p in provinces if "hồ chí minh" in p.get("FullName", "").lower() or p.get("Code") == "79"), None)
    if not hcmc:
        return
    for dist in hcmc.get("District", []):
        d_name = dist.get("FullName") or dist.get("Name", "")
        matched_legacy = next(
            (ld for ld in LEGACY_DISTRICTS if normalize_vi(ld["officialName"]) == normalize_vi(d_name)),
            None,
        )
        bbox = matched_legacy["bbox"] if matched_legacy else list(HCMC_BBOX)
        cx = round((bbox[0] + bbox[2]) / 2.0, 7)
        cy = round((bbox[1] + bbox[3]) / 2.0, 7)
        for ward in dist.get("Ward", []):
            w_name = ward.get("FullName") or ward.get("Name", "")
            if not w_name:
                continue
            records.append({
                "place_id": f"vn_ward_{ward.get('Code', normalize_vi(w_name))}",
                "osm_id": "",
                "osm_type": "admin_ward",
                "official_name": f"{w_name}, {d_name}",
                "normalized_name": normalize_vi(f"{w_name} {d_name}"),
                "aliases": w_name,
                "old_names": f"{w_name}, {d_name}",
                "category": "ward",
                "street_name": "",
                "house_number": "",
                "ward_current": w_name,
                "ward_legacy": w_name,
                "district_legacy": d_name,
                "city_current": "Thành phố Hồ Chí Minh",
                "province_legacy": "Thành phố Hồ Chí Minh",
                "latitude": cy,
                "longitude": cx,
                "min_lon": bbox[0],
                "max_lon": bbox[2],
                "min_lat": bbox[1],
                "max_lat": bbox[3],
                "geometry": None,
                "geometry_type": "Point",
                "confidence": 0.9,
                "address_precision": "ward",
            })
            stats["ward"] += 1


def build_sqlite_db(records: list[dict], source_name: str, source_updated: str) -> dict:
    PROCESSED_DIR.mkdir(parents=True, exist_ok=True)
    if DB_PATH.exists():
        DB_PATH.unlink()

    con = sqlite3.connect(str(DB_PATH))
    cur = con.cursor()
    cur.executescript(
        """
        PRAGMA journal_mode = WAL;
        PRAGMA synchronous = NORMAL;

        CREATE TABLE places (
            rowid INTEGER PRIMARY KEY AUTOINCREMENT,
            place_id TEXT UNIQUE NOT NULL,
            osm_id TEXT,
            osm_type TEXT,
            official_name TEXT NOT NULL,
            normalized_name TEXT NOT NULL,
            aliases TEXT DEFAULT '',
            old_names TEXT DEFAULT '',
            category TEXT NOT NULL,
            street_name TEXT DEFAULT '',
            house_number TEXT DEFAULT '',
            ward_current TEXT DEFAULT '',
            ward_legacy TEXT DEFAULT '',
            district_legacy TEXT DEFAULT '',
            city_current TEXT DEFAULT 'Thành phố Hồ Chí Minh',
            province_legacy TEXT DEFAULT 'Thành phố Hồ Chí Minh',
            latitude REAL NOT NULL,
            longitude REAL NOT NULL,
            bounding_box TEXT NOT NULL,
            geometry TEXT,
            geometry_type TEXT DEFAULT 'Point',
            source TEXT NOT NULL,
            source_updated_at TEXT NOT NULL,
            confidence REAL DEFAULT 0.85,
            address_precision TEXT DEFAULT 'poi',
            parent_region_id TEXT DEFAULT 'VN-SG'
        );

        CREATE INDEX idx_places_norm ON places(normalized_name);
        CREATE INDEX idx_places_cat ON places(category);
        CREATE INDEX idx_places_district ON places(district_legacy);
        CREATE INDEX idx_places_street ON places(street_name);

        CREATE VIRTUAL TABLE places_fts USING fts5(
            official_name,
            normalized_name,
            aliases,
            old_names,
            street_name,
            ward_legacy,
            district_legacy,
            content='places',
            content_rowid='rowid',
            tokenize='unicode61 remove_diacritics 2'
        );

        CREATE VIRTUAL TABLE places_rtree USING rtree(
            id,
            min_lon, max_lon,
            min_lat, max_lat
        );
        """
    )

    inserted = 0
    seen_ids = set()
    geom_count = 0
    alias_count = 0
    for r in records:
        pid = r["place_id"]
        if pid in seen_ids:
            continue
        seen_ids.add(pid)
        bbox_json = json.dumps([r["min_lon"], r["min_lat"], r["max_lon"], r["max_lat"]])
        cur.execute(
            """
            INSERT INTO places (
                place_id, osm_id, osm_type, official_name, normalized_name,
                aliases, old_names, category, street_name, house_number,
                ward_current, ward_legacy, district_legacy, city_current, province_legacy,
                latitude, longitude, bounding_box, geometry, geometry_type,
                source, source_updated_at, confidence, address_precision, parent_region_id
            ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,
            (
                pid, r["osm_id"], r["osm_type"], r["official_name"], r["normalized_name"],
                r["aliases"], r["old_names"], r["category"], r["street_name"], r["house_number"],
                r["ward_current"], r["ward_legacy"], r["district_legacy"], r["city_current"], r["province_legacy"],
                r["latitude"], r["longitude"], bbox_json, r["geometry"], r["geometry_type"],
                source_name, source_updated, r["confidence"], r["address_precision"], "VN-SG",
            ),
        )
        rid = cur.lastrowid
        cur.execute(
            "INSERT INTO places_rtree (id, min_lon, max_lon, min_lat, max_lat) VALUES (?,?,?,?,?)",
            (rid, r["min_lon"], r["max_lon"], r["min_lat"], r["max_lat"]),
        )
        if r["geometry"]:
            geom_count += 1
        if r["aliases"]:
            alias_count += len([a for a in r["aliases"].split("|") if a.strip()])
        inserted += 1

    cur.execute("INSERT INTO places_fts(places_fts) VALUES('rebuild');")
    con.commit()
    con.close()
    return {"inserted": inserted, "geometries": geom_count, "aliases": alias_count}


def main():
    t0 = time.perf_counter()
    pbf_path = RAW_DIR / "Saigon.osm.pbf"
    if not pbf_path.is_file():
        pbf_path = RAW_DIR / "vietnam-latest.osm.pbf"
    if not pbf_path.is_file():
        raise FileNotFoundError(f"No OSM PBF found in {RAW_DIR}")

    print(f"Extracting real OSM data from {pbf_path.name} ({pbf_path.stat().st_size / (1024*1024):.2f} MB)...", flush=True)
    extractor = HcmcOsmExtractor()
    extractor.apply_file(str(pbf_path), locations=True)

    # Flush aggregated street groups
    for grp in extractor.street_groups.values():
        cx = round((grp["min_lon"] + grp["max_lon"]) / 2.0, 7)
        cy = round((grp["min_lat"] + grp["max_lat"]) / 2.0, 7)
        grp["latitude"] = cy
        grp["longitude"] = cx
        grp["geometry"] = None
        grp["geometry_type"] = "LineString"
        extractor.records.append(grp)
        extractor.stats[grp["category"]] += 1

    import_admin_units(extractor.records, extractor.stats)

    source_updated = datetime.fromtimestamp(pbf_path.stat().st_mtime, tz=timezone.utc).isoformat()
    db_info = build_sqlite_db(extractor.records, f"OpenStreetMap ({pbf_path.name}) + VN Admin DB", source_updated)

    # Export real contextual hotwords (top unique landmarks, streets, districts)
    hotwords = sorted({
        r["official_name"]
        for r in extractor.records
        if r["category"] in ("district_legacy", "ward", "university", "landmark", "industrial_park", "hitech_park", "hospital", "mall", "park", "cultural_house", "street", "highway")
        and 3 <= len(r["official_name"]) <= 60
    })
    HOTWORDS_PATH.write_text("\n".join(hotwords[:15000]), encoding="utf-8")

    elapsed = round(time.perf_counter() - t0, 2)
    summary = {
        "sourceFile": pbf_path.name,
        "sourceBytes": pbf_path.stat().st_size,
        "sourceUpdatedAt": source_updated,
        "dbBytes": DB_PATH.stat().st_size,
        "elapsedSeconds": elapsed,
        "totalRecords": db_info["inserted"],
        "geometriesWithPolygon": db_info["geometries"],
        "totalAliases": db_info["aliases"],
        "hotwordsCount": min(len(hotwords), 15000),
        "byCategory": dict(sorted(extractor.stats.items())),
    }
    STATS_PATH.write_text(json.dumps(summary, indent=2, ensure_ascii=False), encoding="utf-8")
    print(json.dumps(summary, indent=2, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
