#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
纯 Python 标准库流式解析 Geofabrik 省级/港澳台 Shapefile（*-latest-free.shp.zip 或已解压 .shp）：
1. 逐省解析真实轨道，按 osm_key 跨省边界去重后：
   - 干线视图（zoom < 9）：生成轻量化 backend/data/osm_rail_trunk.geojson
   - 精细视图（zoom >= 9）：写入 SQLite 表 osm_rail_segment（带空间 BBox 索引，支持按视口秒查）
2. 逐省基于轨道空间索引精确分类并导入全部真实车站至 rail_station（含准确中文省份名）
3. 输出元信息 backend/data/osm_meta.json
"""

import argparse
import json
import sqlite3
import struct
import zipfile
from pathlib import Path

from geo_utils import douglas_peucker, haversine_km, polyline_length_km

REPO_ROOT = Path(__file__).resolve().parents[2]
GEOFABRIK_DIR = Path(__file__).resolve().parent / "raw" / "geofabrik"
DATA_DIR = REPO_ROOT / "backend" / "data"
DB_PATH = DATA_DIR / "rail.db"
OUT_TRUNK = DATA_DIR / "osm_rail_trunk.geojson"
OUT_META = DATA_DIR / "osm_meta.json"

ALLOWED_RAIL_FCLASS = {
    "rail": "RAIL",
    "highspeed": "HSR",
    "subway": "SUBWAY",
    "light_rail": "LIGHT_RAIL",
    "monorail": "LIGHT_RAIL",
    "tram": "LIGHT_RAIL",
    "narrow_gauge": "RAIL",
}

ALLOWED_STATION_FCLASS = {
    "railway_station": ("RAIL", 3),
    "railway_halt": ("RAIL", 2),
    "tram_stop": ("LIGHT_RAIL", 2),
}

PROVINCE_ZH_MAP = {
    "anhui": "安徽", "beijing": "北京", "chongqing": "重庆", "fujian": "福建",
    "gansu": "甘肃", "guangdong": "广东", "guangxi": "广西", "guizhou": "贵州",
    "hainan": "海南", "hebei": "河北", "heilongjiang": "黑龙江", "henan": "河南",
    "hong-kong": "香港", "hubei": "湖北", "hunan": "湖南", "inner-mongolia": "内蒙古",
    "jiangsu": "江苏", "jiangxi": "江西", "jilin": "吉林", "liaoning": "辽宁",
    "macau": "澳门", "ningxia": "宁夏", "qinghai": "青海", "shaanxi": "陕西",
    "shandong": "山东", "shanghai": "上海", "shanxi": "山西", "sichuan": "四川",
    "taiwan": "台湾", "tianjin": "天津", "tibet": "西藏", "xinjiang": "新疆",
    "yunnan": "云南", "zhejiang": "浙江",
    "laos": "老挝",
}

LAOS_STATION_ZH = {
    "ບໍ່ເຕັນ 磨丁": ("磨丁站", 4),
    "ບໍ່ເຕັນ": ("磨丁站", 4),
    "ນາເຕີຍ": ("纳堆站", 3),
    "ນາໝໍ້": ("纳磨站", 3),
    "ນາທອງ": ("纳通站", 2),
    "ເມືອງໄຊ": ("孟赛站", 4),
    "ນາຄອກ": ("纳科站", 2),
    "ເມືອງງາ": ("孟阿站", 3),
    "ຫ້ວຍຫານ": ("慧汉站", 2),
    "ຫຼວງພະບາງ": ("琅勃拉邦站", 4),
    "ຊຽງເງີນ": ("香恩站", 2),
    "ພູຄູນ": ("普昆站", 2),
    "ກາສີ": ("嘎西站", 3),
    "ພາຕັ້ງ": ("帕当站", 2),
    "ວັງວຽງ": ("万荣站", 4),
    "ວັງຄີ": ("万基站", 2),
    "ໂພນໂຮງ": ("蓬洪站", 3),
    "ໂພນສູງ": ("蓬宋站", 2),
    "ວຽງຈັນເໜືອ": ("万象北站", 3),
    "ວຽງຈັນ": ("万象站", 5),
    "ທ່ານາແລ້ງ": ("塔纳楞站", 2),
    "ຄໍາສະຫວາດ": ("坎萨瓦站", 3),
}


def resolve_province_name(source_hint: str, region: str) -> str:
    if region == "LA":
        return "老挝"
    if region == "TW":
        return "台湾"
    if region == "HK":
        return "香港"
    if region == "MO":
        return "澳门"
    hint = source_hint.lower()
    for slug, zh in PROVINCE_ZH_MAP.items():
        if slug in hint:
            return zh
    return "中国"


def detect_region(lon: float, lat: float, source_hint: str) -> str:
    hint = source_hint.lower()
    if "laos" in hint:
        return "LA"
    if "taiwan" in hint:
        return "TW"
    if "hong-kong" in hint:
        return "HK"
    if "macau" in hint:
        return "MO"
    if 119.3 <= lon <= 122.2 and 21.8 <= lat <= 25.4:
        return "TW"
    if 113.8 <= lon <= 114.45 and 22.14 <= lat <= 22.57:
        return "HK"
    if 113.52 <= lon <= 113.60 and 22.10 <= lat <= 22.22:
        return "MO"
    return "MAINLAND"


def classify_rail_mode(fclass: str, name: str, region: str) -> str | None:
    mode = ALLOWED_RAIL_FCLASS.get(fclass)
    if not mode:
        return None
    if region == "TW" and (
        fclass == "narrow_gauge"
        or "阿里山" in name
        or "林業" in name
        or "林鐵" in name
        or "林铁" in name
    ):
        return "FOREST_RAIL"
    if mode == "RAIL":
        if any(
            kw in name
            for kw in (
                "高速", "高鐵", "高铁", "客专", "客專", "客运专线",
                "沪蓉", "杭深", "南广", "贵广",
                "中老昆万", "中老铁路", "中老鐵路", "磨万", "ທາງລົດໄຟ ລາວ-ຈີນ",
            )
        ):
            return "HSR"
        if "城际" in name or "城際" in name:
            return "INTERCITY"
    if "捷運" in name or "捷运" in name or "地鐵" in name or "地铁" in name:
        return "SUBWAY"
    if "輕軌" in name or "轻轨" in name:
        return "LIGHT_RAIL"
    return mode


def derive_rail_system(region: str, mode: str, station_name: str, track_name: str) -> str:
    tname = (track_name or "").strip()
    sname = (station_name or "").strip()
    combined = f"{sname} {tname}"

    if region == "HK":
        if mode == "HSR":
            return "广深港高铁"
        if mode == "LIGHT_RAIL":
            return tname or "港铁轻铁"
        return tname or "港铁"

    if region == "MO":
        return tname or "澳门轻轨"

    if mode == "FOREST_RAIL":
        if "烏來" in combined or "乌来" in combined:
            return "乌来台车"
        if "阿里山" in combined:
            return "阿里山林铁"
        if "蹦蹦車" in combined:
            return "太平山蹦蹦车"
        if "糖廠" in combined or "台糖" in combined or "五分車" in combined or "馬公厝" in combined:
            return tname or "台糖铁道"
        return tname or "特色铁道"

    if region == "LA":
        return "中老铁路" if mode == "HSR" else "老挝铁路"

    if mode == "HSR":
        return "台湾高铁" if region == "TW" else "国铁高铁"

    if mode == "LIGHT_RAIL":
        return tname or "轻轨"

    if mode == "SUBWAY":
        if tname:
            return tname
        return "捷运" if region == "TW" else "地铁"

    if mode == "RAIL":
        if region == "TW":
            return f"台铁·{tname}" if tname else "台铁"
        return tname or "国铁"

    return tname or "铁路"


def classify_station_mode(
    fclass: str,
    name: str,
    region: str,
    lon: float,
    lat: float,
    rail_grid: dict[tuple[int, int], list[tuple[float, float, str, str]]],
) -> tuple[str, int, str] | None:
    info = ALLOWED_STATION_FCLASS.get(fclass)
    if not info:
        return None
    default_mode, default_hub = info

    gx, gy = int(lon / 0.005), int(lat / 0.005)
    best_dist = 0.20
    best_mode: str | None = None
    best_track = ""
    for dx in (-1, 0, 1):
        for dy in (-1, 0, 1):
            for rx, ry, rmode, rname in rail_grid.get((gx + dx, gy + dy), ()):
                d = haversine_km(lon, lat, rx, ry)
                if d < best_dist:
                    best_dist = d
                    best_mode = rmode
                    best_track = rname

    mode = default_mode
    hub_lvl = default_hub
    if "烏來" in name or "乌来" in name or "阿里山" in name or "林業" in name or "林鐵" in name or "林铁" in name:
        mode, hub_lvl = "FOREST_RAIL", 2
    elif "高鐵" in name or "高铁" in name:
        mode, hub_lvl = "HSR", 4
    elif "捷運" in name or "捷运" in name or "地鐵" in name or "地铁" in name:
        mode, hub_lvl = "SUBWAY", 2
    elif "輕軌" in name or "轻轨" in name or "輕鐵" in name:
        mode, hub_lvl = "LIGHT_RAIL", 2
    elif best_mode == "FOREST_RAIL":
        mode, hub_lvl = "FOREST_RAIL", 2
    elif best_mode == "HSR":
        mode, hub_lvl = "HSR", 4
    elif best_mode == "SUBWAY":
        mode, hub_lvl = "SUBWAY", 2
    elif best_mode == "LIGHT_RAIL":
        mode, hub_lvl = "LIGHT_RAIL", 2
    elif best_mode == "RAIL":
        mode, hub_lvl = "RAIL", 3

    rail_system = derive_rail_system(region, mode, name, best_track)
    return (mode, hub_lvl, rail_system)


def read_dbf_records(dbf_bytes: bytes) -> list[dict[str, str]]:
    num_records, header_len, record_len = struct.unpack("<IHH", dbf_bytes[4:12])
    fields: list[tuple[str, str, int]] = []
    pos = 32
    while pos < header_len - 1 and dbf_bytes[pos] != 0x0D:
        name = dbf_bytes[pos : pos + 11].split(b"\x00", 1)[0].decode("utf-8", errors="ignore")
        ftype = chr(dbf_bytes[pos + 11])
        flen = dbf_bytes[pos + 16]
        fields.append((name, ftype, flen))
        pos += 32

    records: list[dict[str, str]] = []
    offset = header_len
    for _ in range(num_records):
        rec_bytes = dbf_bytes[offset : offset + record_len]
        offset += record_len
        if not rec_bytes or rec_bytes[0:1] == b"*":
            records.append({})
            continue
        cur = 1
        row: dict[str, str] = {}
        for fname, _, flen in fields:
            val = rec_bytes[cur : cur + flen].decode("utf-8", errors="ignore").strip()
            row[fname] = val
            cur += flen
        records.append(row)
    return records


def read_shp_polylines(shp_bytes: bytes) -> list[list[list[tuple[float, float]]]]:
    geometries: list[list[list[tuple[float, float]]]] = []
    pos = 100
    total = len(shp_bytes)
    while pos + 8 <= total:
        _, content_len_words = struct.unpack(">II", shp_bytes[pos : pos + 8])
        pos += 8
        rec_end = pos + content_len_words * 2
        shape_type = struct.unpack("<I", shp_bytes[pos : pos + 4])[0]
        if shape_type in (3, 13, 23):
            num_parts, num_points = struct.unpack("<II", shp_bytes[pos + 36 : pos + 44])
            parts_start = pos + 44
            parts = list(struct.unpack(f"<{num_parts}I", shp_bytes[parts_start : parts_start + 4 * num_parts]))
            pts_start = parts_start + 4 * num_parts
            raw_pts = struct.unpack(f"<{num_points * 2}d", shp_bytes[pts_start : pts_start + 16 * num_points])
            pts = [(raw_pts[i * 2], raw_pts[i * 2 + 1]) for i in range(num_points)]
            part_lines: list[list[tuple[float, float]]] = []
            for p_idx, start_i in enumerate(parts):
                end_i = parts[p_idx + 1] if p_idx + 1 < len(parts) else num_points
                if end_i - start_i >= 2:
                    part_lines.append(pts[start_i:end_i])
            geometries.append(part_lines)
        else:
            geometries.append([])
        pos = rec_end
    return geometries


def read_shp_points(shp_bytes: bytes) -> list[tuple[float, float] | None]:
    points: list[tuple[float, float] | None] = []
    pos = 100
    total = len(shp_bytes)
    while pos + 8 <= total:
        _, content_len_words = struct.unpack(">II", shp_bytes[pos : pos + 8])
        pos += 8
        rec_end = pos + content_len_words * 2
        shape_type = struct.unpack("<I", shp_bytes[pos : pos + 4])[0]
        if shape_type in (1, 11, 21):
            x, y = struct.unpack("<dd", shp_bytes[pos + 4 : pos + 20])
            points.append((x, y))
        else:
            points.append(None)
        pos = rec_end
    return points


def index_rail_segment(
    rail_grid: dict[tuple[int, int], list[tuple[float, float, str, str]]],
    pts: list[tuple[float, float]],
    mode: str,
    track_name: str,
) -> None:
    for i, (lon, lat) in enumerate(pts):
        rail_grid.setdefault((int(lon / 0.005), int(lat / 0.005)), []).append((lon, lat, mode, track_name))
        if i + 1 < len(pts):
            lon2, lat2 = pts[i + 1]
            dist = haversine_km(lon, lat, lon2, lat2)
            if dist > 0.25:
                steps = min(40, int(dist / 0.15))
                for s in range(1, steps):
                    t = s / steps
                    mx = lon + (lon2 - lon) * t
                    my = lat + (lat2 - lat) * t
                    rail_grid.setdefault((int(mx / 0.005), int(my / 0.005)), []).append((mx, my, mode, track_name))


def normalize_name(name: str) -> str:
    base = name.split("(")[0].strip()
    for suffix in ("車站", "车站", "站"):
        if base.endswith(suffix) and len(base) > len(suffix):
            base = base[: -len(suffix)]
            break
    return base


def process_rails_to_db(
    shp_bytes: bytes,
    dbf_bytes: bytes,
    source_hint: str,
    conn: sqlite3.Connection,
    seen_osm_keys: set[str],
    covered_regions: set[str],
) -> tuple[dict[tuple[int, int], list[tuple[float, float, str, str]]], int]:
    records = read_dbf_records(dbf_bytes)
    geoms = read_shp_polylines(shp_bytes)
    rail_grid: dict[tuple[int, int], list[tuple[float, float, str, str]]] = {}
    seg_rows: list[tuple] = []

    for rec_idx, (rec, part_lines) in enumerate(zip(records, geoms)):
        fclass = rec.get("fclass", "").lower()
        name = (rec.get("name") or "").strip()
        if name == "ທາງລົດໄຟ ລາວ-ຈີນ":
            name = "中老铁路"
        if not part_lines or fclass not in ALLOWED_RAIL_FCLASS:
            continue
        osm_id = (rec.get("osm_id") or "").strip() or f"{source_hint}_{rec_idx}"

        for part_idx, line in enumerate(part_lines):
            lon0, lat0 = line[0]
            reg = detect_region(lon0, lat0, source_hint)
            mode = classify_rail_mode(fclass, name, reg)
            if not mode:
                continue
            covered_regions.add(reg)

            simp_detail = douglas_peucker(line, epsilon=0.00015)
            if len(simp_detail) < 2:
                continue
            index_rail_segment(rail_grid, simp_detail, mode, name)

            osm_key = f"{osm_id}_{part_idx}"
            if osm_key in seen_osm_keys:
                continue
            seen_osm_keys.add(osm_key)

            coords_detail = [[round(x, 6), round(y, 6)] for x, y in simp_detail]
            lons = [p[0] for p in coords_detail]
            lats = [p[1] for p in coords_detail]
            length_km = round(polyline_length_km(simp_detail), 3)
            is_bridge = 1 if (rec.get("bridge") or "").strip().upper() == "T" else 0
            is_tunnel = 1 if (rec.get("tunnel") or "").strip().upper() == "T" else 0

            seg_rows.append(
                (
                    osm_key,
                    name,
                    fclass,
                    mode,
                    reg,
                    min(lons),
                    max(lons),
                    min(lats),
                    max(lats),
                    length_km,
                    is_bridge,
                    is_tunnel,
                    json.dumps(coords_detail, ensure_ascii=False),
                )
            )

    if seg_rows:
        with conn:
            conn.executemany(
                """
                INSERT OR IGNORE INTO osm_rail_segment
                    (osm_key, name, fclass, mode, region, min_lon, max_lon, min_lat, max_lat, length_km, is_bridge, is_tunnel, coords_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                seg_rows,
            )
    return rail_grid, len(seg_rows)


def process_stations_to_db(
    shp_bytes: bytes,
    dbf_bytes: bytes,
    source_hint: str,
    rail_grid: dict[tuple[int, int], list[tuple[float, float, str, str]]],
    conn: sqlite3.Connection,
    existing_base: list[tuple[int, str, str, float, float]],
    seen_by_name: dict[str, list[tuple[float, float]]],
    seq_counter: list[int],
) -> tuple[int, int]:
    records = read_dbf_records(dbf_bytes)
    pts = read_shp_points(shp_bytes)
    updated_cnt = 0
    insert_rows: list[tuple] = []

    for rec, pt in zip(records, pts):
        if pt is None:
            continue
        name = (rec.get("name") or "").strip()
        if not name:
            continue
        fclass = rec.get("fclass", "").lower()
        lon, lat = pt
        reg = detect_region(lon, lat, source_hint)
        info = classify_station_mode(fclass, name, reg, lon, lat, rail_grid)
        if not info:
            continue
        mode, hub_lvl, rail_sys = info
        if reg == "LA" and name in LAOS_STATION_ZH:
            name, custom_hub = LAOS_STATION_ZH[name]
            hub_lvl = max(hub_lvl, custom_hub)
            if name not in ("塔纳楞站", "坎萨瓦站"):
                mode = "HSR"
                rail_sys = "中老铁路"
        lon_r, lat_r = round(lon, 6), round(lat, 6)
        n_norm = normalize_name(name)

        matched_base_id = None
        for eid, ename, ereg, elon, elat in existing_base:
            if ereg != reg:
                continue
            if normalize_name(ename) == n_norm and haversine_km(elon, elat, lon_r, lat_r) < 2.5:
                matched_base_id = eid
                break

        if matched_base_id is not None:
            with conn:
                conn.execute(
                    "UPDATE rail_station SET lon = ?, lat = ? WHERE id = ?",
                    (lon_r, lat_r, matched_base_id),
                )
            updated_cnt += 1
            continue

        prev_pts = seen_by_name.get(n_norm, [])
        if any(haversine_km(px, py, lon_r, lat_r) < 0.25 for px, py in prev_pts):
            continue
        seen_by_name.setdefault(n_norm, []).append((lon_r, lat_r))

        seq_counter[0] += 1
        code = f"OSM_{reg}_{seq_counter[0]:06d}"
        prov = resolve_province_name(source_hint, reg)
        insert_rows.append(
            (
                code,
                name,
                prov,
                prov,
                reg,
                mode,
                rail_sys,
                lon_r,
                lat_r,
                1 if hub_lvl >= 4 else 0,
                hub_lvl,
            )
        )

    if insert_rows:
        with conn:
            conn.executemany(
                """
                INSERT INTO rail_station
                    (code, name, city, province, region_type, transport_mode, rail_system, lon, lat, is_hub, hub_level)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                insert_rows,
            )
    return updated_cnt, len(insert_rows)


def ensure_bt_columns(conn: sqlite3.Connection) -> None:
    cols = {r[1] for r in conn.execute("PRAGMA table_info(osm_rail_segment)").fetchall()}
    with conn:
        if "is_bridge" not in cols:
            conn.execute("ALTER TABLE osm_rail_segment ADD COLUMN is_bridge INTEGER NOT NULL DEFAULT 0")
        if "is_tunnel" not in cols:
            conn.execute("ALTER TABLE osm_rail_segment ADD COLUMN is_tunnel INTEGER NOT NULL DEFAULT 0")


def ensure_tables(conn: sqlite3.Connection) -> None:
    with conn:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS osm_rail_segment (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                osm_key VARCHAR(64) NOT NULL UNIQUE,
                name VARCHAR(128),
                fclass VARCHAR(32),
                mode VARCHAR(32) NOT NULL,
                region VARCHAR(16) NOT NULL,
                min_lon DOUBLE NOT NULL,
                max_lon DOUBLE NOT NULL,
                min_lat DOUBLE NOT NULL,
                max_lat DOUBLE NOT NULL,
                length_km DOUBLE NOT NULL DEFAULT 0,
                is_bridge INTEGER NOT NULL DEFAULT 0,
                is_tunnel INTEGER NOT NULL DEFAULT 0,
                coords_json TEXT NOT NULL
            )
            """
        )
        conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_osm_seg_bbox ON osm_rail_segment(min_lon, max_lon, min_lat, max_lat)"
        )
        conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_osm_seg_region_mode ON osm_rail_segment(region, mode)"
        )
        conn.execute("DELETE FROM osm_rail_segment")
        conn.execute("DELETE FROM rail_station WHERE code LIKE 'OSM_%'")
    ensure_bt_columns(conn)


def backfill_bridge_tunnel(conn: sqlite3.Connection) -> tuple[int, int]:
    """仅扫描本地 Shapefile .dbf，快速回填 osm_rail_segment.is_bridge / is_tunnel。"""
    ensure_bt_columns(conn)
    bt_map: dict[str, tuple[int, int]] = {}
    for zpath in sorted(GEOFABRIK_DIR.glob("*.zip")):
        if zpath.stat().st_size < 1024 or not zipfile.is_zipfile(zpath):
            continue
        with zipfile.ZipFile(zpath, "r") as zf:
            for dbf_name in [n for n in zf.namelist() if "railway" in n.lower() and n.lower().endswith(".dbf")]:
                for rec in read_dbf_records(zf.read(dbf_name)):
                    b = 1 if (rec.get("bridge") or "").strip().upper() == "T" else 0
                    t = 1 if (rec.get("tunnel") or "").strip().upper() == "T" else 0
                    if not b and not t:
                        continue
                    oid = (rec.get("osm_id") or "").strip()
                    if not oid:
                        continue
                    prev = bt_map.get(oid)
                    if prev:
                        bt_map[oid] = (prev[0] | b, prev[1] | t)
                    else:
                        bt_map[oid] = (b, t)

    with conn:
        conn.execute("CREATE TEMP TABLE IF NOT EXISTS _tmp_bt (osm_id TEXT PRIMARY KEY, b INTEGER, t INTEGER)")
        conn.execute("DELETE FROM _tmp_bt")
        conn.executemany(
            "INSERT INTO _tmp_bt (osm_id, b, t) VALUES (?, ?, ?)",
            [(oid, b, t) for oid, (b, t) in bt_map.items()],
        )
        conn.execute("UPDATE osm_rail_segment SET is_bridge = 0, is_tunnel = 0")
        conn.execute(
            """
            UPDATE osm_rail_segment
            SET is_bridge = (SELECT b FROM _tmp_bt WHERE _tmp_bt.osm_id = substr(osm_rail_segment.osm_key, 1, instr(osm_rail_segment.osm_key, '_') - 1)),
                is_tunnel = (SELECT t FROM _tmp_bt WHERE _tmp_bt.osm_id = substr(osm_rail_segment.osm_key, 1, instr(osm_rail_segment.osm_key, '_') - 1))
            WHERE EXISTS (
                SELECT 1 FROM _tmp_bt
                WHERE _tmp_bt.osm_id = substr(osm_rail_segment.osm_key, 1, instr(osm_rail_segment.osm_key, '_') - 1)
            )
            """
        )
        conn.execute("DROP TABLE IF EXISTS _tmp_bt")
    b_cnt, t_cnt = conn.execute(
        "SELECT COALESCE(SUM(is_bridge), 0), COALESCE(SUM(is_tunnel), 0) FROM osm_rail_segment"
    ).fetchone()
    return int(b_cnt), int(t_cnt)


def merge_connected_polylines(lines: list[list[tuple[float, float]]]) -> list[list[tuple[float, float]]]:
    """将共享精确端点（1e-5 度约 1 米）的同属性线段首尾拼接为连续折线，减少 JSON 碎片与断口。"""
    n = len(lines)
    if n <= 1:
        return lines

    def ep_key(pt: tuple[float, float]) -> tuple[int, int]:
        return (round(pt[0] * 100000), round(pt[1] * 100000))

    adj: dict[tuple[int, int], list[int]] = {}
    for idx, pts in enumerate(lines):
        if len(pts) < 2:
            continue
        k0 = ep_key(pts[0])
        k1 = ep_key(pts[-1])
        adj.setdefault(k0, []).append(idx)
        if k1 != k0:
            adj.setdefault(k1, []).append(idx)

    used = [False] * n
    merged: list[list[tuple[float, float]]] = []

    def extend(chain: list[tuple[float, float]], at_end: bool) -> None:
        while True:
            cur_k = ep_key(chain[-1] if at_end else chain[0])
            cands = adj.get(cur_k)
            if not cands:
                return
            nxt = -1
            for ci in cands:
                if not used[ci]:
                    nxt = ci
                    break
            if nxt == -1:
                return
            used[nxt] = True
            seg = lines[nxt]
            if ep_key(seg[0]) == cur_k:
                if at_end:
                    chain.extend(seg[1:])
                else:
                    chain[0:0] = list(reversed(seg[1:]))
            elif ep_key(seg[-1]) == cur_k:
                if at_end:
                    chain.extend(reversed(seg[:-1]))
                else:
                    chain[0:0] = seg[:-1]
            else:
                return

    for idx in range(n):
        if used[idx] or len(lines[idx]) < 2:
            continue
        used[idx] = True
        chain = list(lines[idx])
        extend(chain, True)
        extend(chain, False)
        merged.append(chain)
    return merged


def build_trunk_from_db(conn: sqlite3.Connection) -> int:
    """从 SQLite osm_rail_segment 抽取全国骨干干线，按端点拼接合并后抽稀，生成连续轻量 osm_rail_trunk.geojson。"""
    ensure_bt_columns(conn)
    rows = conn.execute(
        """
        SELECT name, mode, region, is_bridge, is_tunnel, length_km, coords_json
        FROM osm_rail_segment
        WHERE mode IN ('HSR', 'INTERCITY', 'RAIL', 'FOREST_RAIL')
          AND ((name IS NOT NULL AND TRIM(name) != '') OR length_km >= 0.8)
        """
    ).fetchall()

    groups: dict[tuple[str, str, str, int], list[list[tuple[float, float]]]] = {}
    for name, mode, reg, is_b, is_t, length_km, coords_json in rows:
        pts = [(float(p[0]), float(p[1])) for p in json.loads(coords_json)]
        if len(pts) < 2:
            continue
        clean_name = (name or "").strip()
        # 干线视图（Z < 9）中，仅对 >= 1.5 km 的长隧道保留虚线拆分；
        # 短桥/短隧（在 Z8 仅 ~1px）并入主线按端点拼接，既彻底消除断口又避免 15 万条碎 JSON 拖慢前端
        # 精确的每一座桥梁与短隧道在 Z >= 9 的 detail 视口查询中完整呈现
        keep_tunnel = 1 if (int(is_t or 0) == 1 and float(length_km or 0) >= 1.5) else 0
        key = (clean_name, mode, reg, keep_tunnel)
        groups.setdefault(key, []).append(pts)

    trunk_feats: list[dict] = []
    for (name, mode, reg, keep_tunnel), seg_list in groups.items():
        merged_list = merge_connected_polylines(seg_list) if name else seg_list
        for pts in merged_list:
            simp = douglas_peucker(pts, epsilon=0.004)
            if len(simp) < 2:
                simp = [pts[0], pts[-1]]
            props: dict = {"name": name, "mode": mode, "region": reg}
            if keep_tunnel:
                props["t"] = 1
            trunk_feats.append(
                {
                    "type": "Feature",
                    "properties": props,
                    "geometry": {
                        "type": "LineString",
                        "coordinates": [[round(x, 4), round(y, 4)] for x, y in simp],
                    },
                }
            )

    OUT_TRUNK.write_text(
        json.dumps({"type": "FeatureCollection", "features": trunk_feats}, ensure_ascii=False, separators=(",", ":")),
        encoding="utf-8",
    )
    return len(trunk_feats)


def main() -> int:
    parser = argparse.ArgumentParser(description="流式解析 Geofabrik 铁路与车站并写入 SQLite")
    parser.add_argument("--trunk-only", action="store_true", help="仅基于已有 osm_rail_segment 重生成轻量干线视图")
    parser.add_argument("--backfill-bt", action="store_true", help="从本地 .dbf 快速回填桥梁/隧道字段并重生成干线视图")
    parser.add_argument("--only-zip", type=str, default="", help="仅增量替换导入指定 zip（如 laos-latest-free.shp.zip）并更新干线视图")
    args = parser.parse_args()

    GEOFABRIK_DIR.mkdir(parents=True, exist_ok=True)
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    if not DB_PATH.exists():
        print(f"[错误] 数据库不存在，请先运行 build_rail_dataset.py: {DB_PATH}")
        return 1

    conn = sqlite3.connect(DB_PATH)
    try:
        if args.only_zip:
            zpath = GEOFABRIK_DIR / args.only_zip
            if not zpath.exists() or not zipfile.is_zipfile(zpath):
                print(f"[错误] 压缩包不存在或无效: {zpath}")
                return 1
            ensure_bt_columns(conn)
            target_reg = "LA" if "laos" in zpath.name.lower() else detect_region(0, 0, zpath.name)
            with conn:
                conn.execute("DELETE FROM osm_rail_segment WHERE region = ?", (target_reg,))
                conn.execute("DELETE FROM rail_station WHERE region_type = ? AND code LIKE 'OSM_%'", (target_reg,))
                # 将国内段中老昆万线同步归类为 HSR，与老挝段保持视觉连贯
                if target_reg == "LA":
                    conn.execute("UPDATE osm_rail_segment SET mode = 'HSR' WHERE name LIKE '%中老昆万%'")
            seen_osm_keys = {r[0] for r in conn.execute("SELECT osm_key FROM osm_rail_segment").fetchall()}
            covered_regions = {r[0] for r in conn.execute("SELECT DISTINCT region FROM osm_rail_segment").fetchall()}
            existing_base = conn.execute(
                "SELECT id, name, region_type, lon, lat FROM rail_station WHERE region_type = ?", (target_reg,)
            ).fetchall()
            max_seq = conn.execute(
                "SELECT COALESCE(MAX(CAST(substr(code, 5) AS INTEGER)), 0) FROM rail_station WHERE code LIKE 'OSM_%'"
            ).fetchone()[0]
            seq_counter = [int(max_seq)]
            seen_by_name: dict[str, list[tuple[float, float]]] = {}
            with zipfile.ZipFile(zpath, "r") as zf:
                names = zf.namelist()
                merged_grid: dict[tuple[int, int], list[tuple[float, float, str, str]]] = {}
                for shp_name in [n for n in names if "railway" in n.lower() and n.lower().endswith(".shp")]:
                    dbf_name = shp_name[:-4] + ".dbf"
                    if dbf_name not in names:
                        continue
                    grid, seg_cnt = process_rails_to_db(
                        zf.read(shp_name), zf.read(dbf_name), zpath.name, conn, seen_osm_keys, covered_regions
                    )
                    for k, v in grid.items():
                        merged_grid.setdefault(k, []).extend(v)
                    print(f"  -> 轨道 {shp_name}: 入库 {seg_cnt} 段")
                for shp_name in [n for n in names if "transport" in n.lower() and n.lower().endswith(".shp")]:
                    dbf_name = shp_name[:-4] + ".dbf"
                    if dbf_name not in names:
                        continue
                    m_cnt, i_cnt = process_stations_to_db(
                        zf.read(shp_name), zf.read(dbf_name), zpath.name, merged_grid,
                        conn, existing_base, seen_by_name, seq_counter
                    )
                    print(f"  -> 车站 {shp_name}: 校准 {m_cnt} 个、新增 {i_cnt} 个")
            trunk_cnt = build_trunk_from_db(conn)
            detail_total = conn.execute("SELECT COUNT(*) FROM osm_rail_segment").fetchone()[0]
            regs = [r[0] for r in conn.execute("SELECT DISTINCT region FROM osm_rail_segment ORDER BY region")]
            meta = json.loads(OUT_META.read_text(encoding="utf-8")) if OUT_META.exists() else {}
            meta.update({"coveredRegions": regs, "trunkCount": trunk_cnt, "detailCount": detail_total})
            OUT_META.write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
            mb = OUT_TRUNK.stat().st_size / (1024 * 1024)
            print(f"[完成] 增量导入 {zpath.name} 成功，干线 {trunk_cnt} 段（{mb:.2f} MB）")
            return 0

        if args.backfill_bt or args.trunk_only:
            if args.backfill_bt:
                b_cnt, t_cnt = backfill_bridge_tunnel(conn)
                print(f"[回填] 已更新桥梁 {b_cnt} 段、隧道 {t_cnt} 段")
            trunk_cnt = build_trunk_from_db(conn)
            detail_total = conn.execute("SELECT COUNT(*) FROM osm_rail_segment").fetchone()[0]
            regs = [r[0] for r in conn.execute("SELECT DISTINCT region FROM osm_rail_segment ORDER BY region")]
            meta = {}
            if OUT_META.exists():
                try:
                    meta = json.loads(OUT_META.read_text(encoding="utf-8"))
                except json.JSONDecodeError:
                    meta = {}
            meta.update({"coveredRegions": regs, "trunkCount": trunk_cnt, "detailCount": detail_total})
            OUT_META.write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
            mb = OUT_TRUNK.stat().st_size / (1024 * 1024)
            print(f"[完成] 轻量干线视图已更新：{trunk_cnt} 段 -> {OUT_TRUNK.name}（{mb:.2f} MB）")
            return 0

        ensure_tables(conn)
        existing_base = conn.execute(
            "SELECT id, name, region_type, lon, lat FROM rail_station"
        ).fetchall()

        seen_osm_keys: set[str] = set()
        seen_by_name: dict[str, list[tuple[float, float]]] = {}
        covered_regions: set[str] = set()
        seq_counter = [0]
        total_matched = 0
        total_inserted = 0

        for zpath in sorted(GEOFABRIK_DIR.glob("*.zip")):
            if zpath.stat().st_size < 1024 or not zipfile.is_zipfile(zpath):
                print(f"[跳过] 无效压缩包: {zpath.name}")
                continue
            print(f"[解析] {zpath.name}")
            with zipfile.ZipFile(zpath, "r") as zf:
                names = zf.namelist()
                merged_grid: dict[tuple[int, int], list[tuple[float, float, str, str]]] = {}

                for shp_name in [n for n in names if "railway" in n.lower() and n.lower().endswith(".shp")]:
                    dbf_name = shp_name[:-4] + ".dbf"
                    if dbf_name not in names:
                        continue
                    grid, seg_cnt = process_rails_to_db(
                        zf.read(shp_name),
                        zf.read(dbf_name),
                        zpath.name,
                        conn,
                        seen_osm_keys,
                        covered_regions,
                    )
                    for k, v in grid.items():
                        merged_grid.setdefault(k, []).extend(v)
                    print(f"  -> 轨道 {shp_name}: 入库 {seg_cnt} 段")

                for shp_name in [n for n in names if "transport" in n.lower() and n.lower().endswith(".shp")]:
                    dbf_name = shp_name[:-4] + ".dbf"
                    if dbf_name not in names:
                        continue
                    m_cnt, i_cnt = process_stations_to_db(
                        zf.read(shp_name),
                        zf.read(dbf_name),
                        zpath.name,
                        merged_grid,
                        conn,
                        existing_base,
                        seen_by_name,
                        seq_counter,
                    )
                    total_matched += m_cnt
                    total_inserted += i_cnt
                    if m_cnt or i_cnt:
                        print(f"  -> 车站 {shp_name}: 校准 {m_cnt} 个、新增 {i_cnt} 个")

        detail_total = conn.execute("SELECT COUNT(*) FROM osm_rail_segment").fetchone()[0]
        trunk_cnt = build_trunk_from_db(conn)
        meta = {
            "coveredRegions": sorted(covered_regions),
            "trunkCount": trunk_cnt,
            "detailCount": detail_total,
            "osmStationsMatched": total_matched,
            "osmStationsInserted": total_inserted,
        }
        OUT_META.write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")

        mb = OUT_TRUNK.stat().st_size / (1024 * 1024)
        print(
            f"[完成] 覆盖区域 {sorted(covered_regions)}："
            f"干线 {trunk_cnt} 段 -> {OUT_TRUNK.name}（{mb:.2f} MB），"
            f"高精度轨道 {detail_total} 段 -> osm_rail_segment；"
            f"车站校准 {total_matched} 个、新增入库 {total_inserted} 个。"
        )
        return 0
    finally:
        conn.close()


if __name__ == "__main__":
    raise SystemExit(main())
