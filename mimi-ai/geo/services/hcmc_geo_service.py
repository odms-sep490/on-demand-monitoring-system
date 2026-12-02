"""
Hybrid Local HCMC Geocoding Service (SQLite FTS5 + R-Tree + RapidFuzz).

Used by:
  - Python voice-order / description_agent (local geocoding endpoint)
  - Spring Boot GeocodingService (local-first before Nominatim/ArcGIS fallback)
  - Automated 1,000+ geocoding regression benchmark
"""
from __future__ import annotations

import json
import math
import re
import sqlite3
import time
import unicodedata
from functools import lru_cache
from pathlib import Path
from typing import Any

from rapidfuzz import fuzz

GEO_ROOT = Path(__file__).resolve().parents[1]
DB_PATH = GEO_ROOT / "data" / "processed" / "hcmc_geo.sqlite"
ADMIN_MAP_PATH = GEO_ROOT / "knowledge" / "hcmc-admin-mapping.json"

VI_NUMBER_WORDS = {
    "mot": "1", "hai": "2", "ba": "3", "bon": "4", "tu": "4",
    "nam": "5", "sau": "6", "bay": "7", "tam": "8", "chin": "9",
    "muoi": "10", "muoi mot": "11", "muoi hai": "12",
}


def normalize_vi(text: str) -> str:
    if not text:
        return ""
    s = text.lower().replace("đ", "d")
    s = unicodedata.normalize("NFD", s)
    s = "".join(ch for ch in s if unicodedata.category(ch) != "Mn")
    s = re.sub(r"[^a-z0-9/\s-]", " ", s)
    return re.sub(r"\s+", " ", s).strip()


def expand_vi_address(raw: str) -> tuple[str, dict[str, Any]]:
    """Normalizes Vietnamese addresses while preserving house numbers, alleys, and numbered streets."""
    norm = normalize_vi(raw)
    # Spoken numbers after quan / duong so / quoc lo
    norm = re.sub(r"\b(quan|q\.?)\s+muoi hai\b", "quan 12", norm)
    norm = re.sub(r"\b(quan|q\.?)\s+muoi mot\b", "quan 11", norm)
    norm = re.sub(r"\b(quan|q\.?)\s+muoi\b", "quan 10", norm)
    for word, digit in (("mot", "1"), ("hai", "2"), ("ba", "3"), ("bon", "4"), ("tu", "4"), ("nam", "5"), ("sau", "6"), ("bay", "7"), ("tam", "8"), ("chin", "9")):
        norm = re.sub(rf"\b(quan|q\.?)\s+{word}\b", f"quan {digit}", norm)
        norm = re.sub(rf"\bduong so\s+{word}\b", f"duong so {digit}", norm)
        norm = re.sub(rf"\bquoc lo\s+{word}(\s*a)?\b", lambda m, d=digit: f"quoc lo {d}" + ("a" if m.group(1) else ""), norm)

    # Expand standard abbreviations (distinguish Q12 from Duong so 12!)
    norm = re.sub(r"\bq\.?\s*(\d{1,2})\b", r"quan \1", norm)
    norm = re.sub(r"\btp\.?\s*thu duc\b", "thu duc", norm)
    norm = re.sub(r"\b(tphcm|tp hcm|sai gon|thanh pho ho chi minh|ho chi minh)\b", " ", norm)
    norm = re.sub(r"\bkcn\b", "khu cong nghiep", norm)
    norm = re.sub(r"\bkcx\b", "khu che xuat", norm)
    norm = re.sub(r"\bkcnc\b", "khu cong nghe cao", norm)
    norm = re.sub(r"\bql\s*(\d+[a-z]?)\b", r"quoc lo \1", norm)
    norm = re.sub(r"\bdh\b", "dai hoc", norm)
    norm = re.sub(r"\bnvh\b", "nha van hoa", norm)
    norm = re.sub(r"\s+", " ", norm).strip()

    meta: dict[str, Any] = {
        "district_hint": None,
        "house_number": None,
        "is_numbered_street": bool(re.search(r"\bduong so\s+\d+\b", norm)),
    }

    # Extract house number at start (e.g. "45 nguyen van linh" or "123/4 le loi")
    hn = re.match(r"^(\d+(?:/\d+[a-z]?)?)\s+(?!thang\b|ha\b|hecta\b|m\b|km\b)", norm)
    if hn and not norm.startswith("duong so"):
        meta["house_number"] = hn.group(1)

    # Detect legacy district hint (strictly NOT matching "duong so 12" as "quan 12")
    if ADMIN_MAP_PATH.is_file():
        districts = json.loads(ADMIN_MAP_PATH.read_text(encoding="utf-8")).get("legacyDistricts", [])
        for d in districts:
            for alias in [normalize_vi(d["officialName"]), *d.get("aliases", [])]:
                if re.search(rf"\b{re.escape(alias)}\b", norm):
                    meta["district_hint"] = d["officialName"]
                    break
            if meta["district_hint"]:
                break

    return norm, meta


class HcmcGeoService:
    def __init__(self, db_path: Path = DB_PATH):
        self.db_path = db_path
        self._conn: sqlite3.Connection | None = None

    def _connect(self) -> sqlite3.Connection:
        if self._conn is None:
            if not self.db_path.is_file():
                raise FileNotFoundError(f"HCMC GeoDB not found at {self.db_path}")
            self._conn = sqlite3.connect(str(self.db_path), check_same_thread=False)
            self._conn.row_factory = sqlite3.Row
        return self._conn

    @lru_cache(maxsize=512)
    def search(
        self,
        query: str,
        district_filter: str = "",
        category_filter: str = "",
        limit: int = 5,
    ) -> dict[str, Any]:
        t0 = time.perf_counter()
        norm_q, meta = expand_vi_address(query)
        effective_district = district_filter or meta.get("district_hint") or ""

        # Strip district suffix (including all district aliases) from core query
        core_q = norm_q
        if effective_district:
            dist_aliases = [normalize_vi(effective_district)]
            if ADMIN_MAP_PATH.is_file():
                for d in json.loads(ADMIN_MAP_PATH.read_text(encoding="utf-8")).get("legacyDistricts", []):
                    if d["officialName"] == effective_district:
                        dist_aliases.extend(normalize_vi(a) for a in d.get("aliases", []))
                        break
            # Sort longest first so "thanh pho thu duc" strips before "thu duc"
            dist_aliases = sorted(set(a for a in dist_aliases if a), key=len, reverse=True)
            if not any(core_q == a for a in dist_aliases):
                for a in dist_aliases:
                    stripped = re.sub(rf"\b(?:tai|o|thuoc)?\s*{re.escape(a)}\b", " ", core_q).strip()
                    stripped = re.sub(r"\s+", " ", stripped).strip()
                    if len(stripped) >= 3:
                        core_q = stripped
        if meta.get("house_number"):
            core_no_hn = core_q[len(meta["house_number"]):].strip()
            if len(core_no_hn) >= 3:
                core_q = core_no_hn

        wants_street = norm_q.startswith("duong ") or meta["is_numbered_street"]
        core_no_duong = re.sub(r"^duong\s+", "", core_q).strip() if core_q.startswith("duong ") and not meta["is_numbered_street"] else core_q
        tokens = [t for t in re.findall(r"[a-z0-9]+", core_no_duong) if len(t) >= 1]
        if not tokens:
            return {"query": query, "normalizedQuery": norm_q, "candidates": [], "ambiguous": False, "latencyMs": 0.0}

        con = self._connect()
        cur = con.cursor()
        rows: list[sqlite3.Row] = []

        # 1. Exact normalized match (try both core_q and core_no_duong)
        exact_targets = list(dict.fromkeys([core_q, core_no_duong]))
        placeholders = ",".join("?" for _ in exact_targets)
        exact_sql = f"SELECT * FROM places WHERE normalized_name IN ({placeholders})"
        params: list[Any] = list(exact_targets)
        if effective_district:
            exact_sql += " AND (district_legacy = ? OR normalized_name = ?)"
            params.extend([effective_district, normalize_vi(effective_district)])
        exact_sql += " LIMIT 20"
        rows.extend(cur.execute(exact_sql, params).fetchall())

        # 2. FTS5 phrase / AND search ordered by bm25 relevance
        if len(rows) < limit:
            fts_and = " ".join(f'"{t}"*' for t in tokens[:8])
            try:
                fts_rows = cur.execute(
                    """
                    SELECT p.* FROM places_fts f
                    JOIN places p ON p.rowid = f.rowid
                    WHERE places_fts MATCH ?
                    ORDER BY bm25(places_fts)
                    LIMIT 60
                    """,
                    (fts_and,),
                ).fetchall()
                rows.extend(fts_rows)
            except sqlite3.OperationalError:
                pass

        # 2b. If AND missed due to informal neighborhood suffix (e.g. "lang dai hoc"), retry without trailing context words
        if len(rows) < limit and len(tokens) >= 4:
            cleaned_core = re.sub(r"\b(lang dai hoc|khu vuc|gan|doi dien|ben canh)\b", " ", core_no_duong).strip()
            cleaned_tokens = [t for t in re.findall(r"[a-z0-9]+", cleaned_core) if len(t) >= 1]
            if cleaned_tokens and cleaned_tokens != tokens:
                fts_clean = " ".join(f'"{t}"*' for t in cleaned_tokens[:8])
                try:
                    rows.extend(
                        cur.execute(
                            """
                            SELECT p.* FROM places_fts f
                            JOIN places p ON p.rowid = f.rowid
                            WHERE places_fts MATCH ?
                            ORDER BY bm25(places_fts)
                            LIMIT 40
                            """,
                            (fts_clean,),
                        ).fetchall()
                    )
                except sqlite3.OperationalError:
                    pass

        # 2c. Substring LIKE fallback for exact multi-word names (e.g. "landmark 81", "nguyen van qua")
        if len(rows) < limit and len(core_no_duong) >= 4:
            like_sql = "SELECT * FROM places WHERE normalized_name LIKE ?"
            like_params: list[Any] = [f"%{core_no_duong}%"]
            if effective_district:
                like_sql += " AND district_legacy = ?"
                like_params.append(effective_district)
            like_sql += " LIMIT 30"
            rows.extend(cur.execute(like_sql, like_params).fetchall())

        # 3. FTS5 OR fallback ordered by bm25
        if len(rows) < limit and len(tokens) > 1:
            fts_or = " OR ".join(f'"{t}"*' for t in tokens[:6])
            try:
                fts_rows = cur.execute(
                    """
                    SELECT p.* FROM places_fts f
                    JOIN places p ON p.rowid = f.rowid
                    WHERE places_fts MATCH ?
                    ORDER BY bm25(places_fts)
                    LIMIT 40
                    """,
                    (fts_or,),
                ).fetchall()
                rows.extend(fts_rows)
            except sqlite3.OperationalError:
                pass

        # Deduplicate & rank candidates with RapidFuzz + administrative/category boosts
        seen: set[str] = set()
        scored: list[tuple[float, dict[str, Any]]] = []
        for r in rows:
            pid = r["place_id"]
            if pid in seen:
                continue
            seen.add(pid)
            if category_filter and r["category"] != category_filter:
                continue
            # Hard negative: never confuse "duong so 12" with "quan 12"
            if meta["is_numbered_street"] and r["category"] == "district_legacy":
                continue

            cand_norm = r["normalized_name"]
            alias_norm = normalize_vi(r["aliases"] or "")
            ratio_name = max(fuzz.WRatio(core_q, cand_norm), fuzz.WRatio(core_no_duong, cand_norm))
            ratio_alias = fuzz.WRatio(core_no_duong, alias_norm) if alias_norm else 0
            score = max(ratio_name, ratio_alias)

            if cand_norm in (core_q, core_no_duong) or core_no_duong in [normalize_vi(a) for a in (r["aliases"] or "").split("|")]:
                score += 28.0
            elif core_no_duong in cand_norm:
                score += 14.0
            if effective_district and r["district_legacy"] == effective_district:
                score += 18.0
            elif effective_district and r["district_legacy"] and r["district_legacy"] != effective_district:
                score -= 15.0
            if wants_street:
                if r["category"] == "street":
                    score += 16.0
                elif r["category"] == "bridge":
                    score -= 6.0
            if r["geometry_type"] == "Polygon":
                score += 4.0
            if meta.get("house_number") and r["house_number"] == meta["house_number"]:
                score += 22.0

            bbox = json.loads(r["bounding_box"]) if r["bounding_box"] else [r["longitude"], r["latitude"], r["longitude"], r["latitude"]]
            scored.append((
                score,
                {
                    "placeId": pid,
                    "osmId": r["osm_id"],
                    "osmType": r["osm_type"],
                    "officialName": r["official_name"],
                    "displayName": ", ".join(p for p in [r["official_name"], r["ward_legacy"], r["district_legacy"], r["city_current"]] if p),
                    "category": r["category"],
                    "districtLegacy": r["district_legacy"],
                    "wardLegacy": r["ward_legacy"],
                    "latitude": r["latitude"],
                    "longitude": r["longitude"],
                    "boundingBox": bbox,
                    "geometry": json.loads(r["geometry"]) if r["geometry"] else None,
                    "geometryType": r["geometry_type"],
                    "addressPrecision": r["address_precision"],
                    "confidence": round(min(0.99, score / 120.0), 3),
                    "score": round(score, 2),
                },
            ))

        scored.sort(key=lambda x: x[0], reverse=True)
        top = [item for _, item in scored[:limit]]

        # Ambiguity detection: multiple distinct high-scoring candidates > 400m apart
        ambiguous = False
        if len(top) >= 2 and (top[0]["score"] - top[1]["score"]) <= 6.0 and top[0]["score"] < 115.0:
            dist = self._haversine_m(top[0]["latitude"], top[0]["longitude"], top[1]["latitude"], top[1]["longitude"])
            if dist > 400:
                ambiguous = True

        return {
            "query": query,
            "normalizedQuery": norm_q,
            "districtFilter": effective_district,
            "candidates": top,
            "ambiguous": ambiguous,
            "latencyMs": round((time.perf_counter() - t0) * 1000, 2),
        }

    def reverse(self, latitude: float, longitude: float, radius_deg: float = 0.004) -> dict[str, Any] | None:
        con = self._connect()
        rows = con.execute(
            """
            SELECT p.* FROM places_rtree r
            JOIN places p ON p.rowid = r.id
            WHERE r.min_lon <= ? AND r.max_lon >= ?
              AND r.min_lat <= ? AND r.max_lat >= ?
            LIMIT 40
            """,
            (longitude + radius_deg, longitude - radius_deg, latitude + radius_deg, latitude - radius_deg),
        ).fetchall()
        if not rows:
            return None
        best = min(rows, key=lambda r: self._haversine_m(latitude, longitude, r["latitude"], r["longitude"]))
        return {
            "placeId": best["place_id"],
            "officialName": best["official_name"],
            "displayName": ", ".join(p for p in [best["official_name"], best["ward_legacy"], best["district_legacy"], best["city_current"]] if p),
            "category": best["category"],
            "districtLegacy": best["district_legacy"],
            "wardLegacy": best["ward_legacy"],
            "latitude": best["latitude"],
            "longitude": best["longitude"],
            "distanceM": round(self._haversine_m(latitude, longitude, best["latitude"], best["longitude"]), 1),
        }

    @staticmethod
    def _haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
        r = 6_371_008.8
        dlat = math.radians(lat2 - lat1)
        dlon = math.radians(lon2 - lon1)
        a = math.sin(dlat / 2) ** 2 + math.cos(math.radians(lat1)) * math.cos(math.radians(lat2)) * math.sin(dlon / 2) ** 2
        return 2 * r * math.atan2(math.sqrt(a), math.sqrt(1 - a))
