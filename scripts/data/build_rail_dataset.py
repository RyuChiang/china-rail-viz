#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
清洗并融合全国（含大陆、香港、澳门、台湾）多制式轨道交通数据，
结合真实地理走廊控制点 + Catmull-Rom 曲线平滑（以及可选 OSM 几何），
生成真实弯曲走向 GeoJSON 并幂等写入 backend/data/rail.db。
"""

import heapq
import json
import sqlite3
from collections import defaultdict
from pathlib import Path

from geo_utils import catmull_rom_smooth, gcj02_to_wgs84, haversine_km, polyline_length_km
from rail_seed_data import EDGE_WAYPOINTS, LINES, STATIONS, TRAINS, TRANSFER_EDGES

REPO_ROOT = Path(__file__).resolve().parents[2]
DB_PATH = REPO_ROOT / "backend" / "data" / "rail.db"
SCHEMA_PATH = REPO_ROOT / "backend" / "src" / "main" / "resources" / "schema.sql"
RAW_DIR = Path(__file__).resolve().parent / "raw"

SPEED_KMH = {
    "HSR": 270.0,
    "INTERCITY": 160.0,
    "RAIL": 105.0,
    "SUBWAY": 38.0,
    "LIGHT_RAIL": 30.0,
}

# 未配置细粒度控制点的短区间仍保留轻微曲折系数
DEFAULT_CIRCUITY = 1.12


def load_osm_station_coords() -> dict[str, tuple[float, float]]:
    """若本地存在 OSM 抓取缓存，提取站点名称 -> (lon, lat) 用于校准参考。"""
    coords: dict[str, tuple[float, float]] = {}
    if not RAW_DIR.exists():
        return coords
    for json_file in RAW_DIR.glob("*.json"):
        if json_file.name == "osm_geoms.json":
            continue
        try:
            data = json.loads(json_file.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            continue
        for el in data.get("elements", []):
            tags = el.get("tags") or {}
            name = tags.get("name:zh") or tags.get("name")
            if not name:
                continue
            lon = el.get("lon") or (el.get("center") or {}).get("lon")
            lat = el.get("lat") or (el.get("center") or {}).get("lat")
            if lon is not None and lat is not None:
                coords[name] = (float(lon), float(lat))
    return coords


def load_osm_edge_geoms() -> dict[str, list[tuple[float, float]]]:
    """若存在 Overpass 抓取的真实线路几何，按线路名映射坐标点列。"""
    geom_file = RAW_DIR / "osm_geoms.json"
    if not geom_file.exists():
        return {}
    try:
        raw = json.loads(geom_file.read_text(encoding="utf-8"))
        return {k: [(float(p[0]), float(p[1])) for p in v] for k, v in raw.items() if len(v) >= 2}
    except (OSError, json.JSONDecodeError):
        return {}


def make_linestring(points: list[tuple[float, float]]) -> str:
    return json.dumps(
        {
            "type": "LineString",
            "coordinates": [[round(lon, 6), round(lat, 6)] for lon, lat in points],
        },
        ensure_ascii=False,
    )


def format_hhmm(total_minutes: int) -> str:
    m = total_minutes % (24 * 60)
    return f"{m // 60:02d}:{m % 60:02d}"


def parse_hhmm(hhmm: str) -> int:
    h, m = hhmm.split(":")
    return int(h) * 60 + int(m)


def build_edge_curve(
    u: str, v: str, pos_map: dict[str, tuple[float, float]]
) -> tuple[list[tuple[float, float]], bool]:
    """构建相邻两站之间的真实地理曲线坐标串，返回 (坐标列表, 是否包含控制点)。"""
    p_start = pos_map[u]
    p_end = pos_map[v]

    waypoints: list[tuple[float, float]] | None = None
    if (u, v) in EDGE_WAYPOINTS:
        waypoints = EDGE_WAYPOINTS[(u, v)]
    elif (v, u) in EDGE_WAYPOINTS:
        waypoints = list(reversed(EDGE_WAYPOINTS[(v, u)]))

    if waypoints:
        ctrl = [p_start] + waypoints + [p_end]
        return catmull_rom_smooth(ctrl, samples_per_seg=4), True

    return [p_start, p_end], False


def shortest_rail_path(adj: dict[str, list[tuple[str, float, float]]], src: str, dst: str) -> tuple[float, float]:
    """在纯运行边图中寻找两站之间耗时最短的里程与分钟数。"""
    dist_map: dict[str, tuple[float, float]] = {src: (0.0, 0.0)}
    pq: list[tuple[float, float, str]] = [(0.0, 0.0, src)]
    while pq:
        cur_min, cur_km, u = heapq.heappop(pq)
        if u == dst:
            return cur_min, cur_km
        if cur_min > dist_map.get(u, (1e18, 1e18))[0]:
            continue
        for v, edge_km, edge_min in adj[u]:
            nxt_min = cur_min + edge_min
            nxt_km = cur_km + edge_km
            if nxt_min < dist_map.get(v, (1e18, 1e18))[0]:
                dist_map[v] = (nxt_min, nxt_km)
                heapq.heappush(pq, (nxt_min, nxt_km, v))
    raise ValueError(f"车次停靠站区间不可达: {src} -> {dst}")


def default_rail_system(region_type: str, mode: str, city: str) -> str:
    if region_type == "HK":
        if mode == "HSR":
            return "广深港高铁"
        if mode == "SUBWAY":
            return "港铁"
        if mode == "LIGHT_RAIL":
            return "港铁轻铁"
        return "港铁"
    if region_type == "MO":
        return "澳门轻轨"
    if region_type == "TW":
        if mode == "HSR":
            return "台湾高铁"
        if mode == "RAIL":
            return "台铁"
        if mode == "SUBWAY":
            return f"{city}捷运"
        if mode == "LIGHT_RAIL":
            return f"{city}轻轨"
        return "台铁"
    if mode == "HSR":
        return "国铁高铁"
    if mode == "RAIL":
        return "国铁"
    if mode == "INTERCITY":
        return "城际铁路"
    if mode == "SUBWAY":
        return f"{city}地铁"
    if mode == "LIGHT_RAIL":
        return f"{city}轻轨"
    return "国铁"


def build_database() -> None:
    DB_PATH.parent.mkdir(parents=True, exist_ok=True)
    osm_coords = load_osm_station_coords()
    osm_geoms = load_osm_edge_geoms()
    if osm_coords:
        print(f"[融合] 检测到本地 OSM 站点缓存，加载 {len(osm_coords)} 个参考站点坐标")
    if osm_geoms:
        print(f"[融合] 检测到本地 OSM 线路几何缓存，加载 {len(osm_geoms)} 条真实线形")

    conn = sqlite3.connect(DB_PATH)
    conn.execute("PRAGMA foreign_keys = ON;")
    try:
        conn.executescript(SCHEMA_PATH.read_text(encoding="utf-8"))
        cols = {row[1] for row in conn.execute("PRAGMA table_info(rail_station)")}
        if "rail_system" not in cols:
            conn.execute("ALTER TABLE rail_station ADD COLUMN rail_system VARCHAR(128);")

        with conn:
            for tbl in [
                "rail_train_stop",
                "rail_train",
                "rail_transfer_edge",
                "rail_edge",
                "rail_line",
                "rail_station",
            ]:
                conn.execute(f"DELETE FROM {tbl};")
            conn.execute("DELETE FROM sqlite_sequence;")

        station_id_map: dict[str, int] = {}
        station_pos_map: dict[str, tuple[float, float]] = {}
        station_meta_map: dict[str, tuple[str, str, str]] = {}

        # 1. 插入站点（中国大陆基准点执行 GCJ-02 -> WGS-84 纠偏，与天地图零偏移对齐）
        with conn:
            for code, name, city, province, region_type, mode, lon, lat, is_hub, hub_level in STATIONS:
                if region_type == "MAINLAND":
                    lon, lat = gcj02_to_wgs84(lon, lat)
                clean_name = name.split("(")[0]
                if clean_name in osm_coords:
                    olon, olat = osm_coords[clean_name]
                    if haversine_km(lon, lat, olon, olat) < 1.5:
                        lon, lat = olon, olat

                rail_sys = default_rail_system(region_type, mode, city)
                cur = conn.execute(
                    """
                    INSERT INTO rail_station
                        (code, name, city, province, region_type, transport_mode, rail_system, lon, lat, is_hub, hub_level)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        code,
                        name,
                        city,
                        province,
                        region_type,
                        mode,
                        rail_sys,
                        round(lon, 6),
                        round(lat, 6),
                        is_hub,
                        hub_level,
                    ),
                )
                station_id_map[code] = cur.lastrowid
                station_pos_map[code] = (lon, lat)
                station_meta_map[code] = (city, region_type, mode)

        # 2. 插入线路与真实曲线运行边
        adj: dict[str, list[tuple[str, float, float]]] = defaultdict(list)
        edge_count = 0
        total_line_vertices = 0
        with conn:
            for code, name, mode, region_type, city, color, stop_codes in LINES:
                total_km = 0.0
                segments = []
                line_points: list[tuple[float, float]] = []
                speed = SPEED_KMH[mode]

                for i in range(len(stop_codes) - 1):
                    u, v = stop_codes[i], stop_codes[i + 1]
                    curve_pts, has_wp = build_edge_curve(u, v, station_pos_map)
                    raw_len = polyline_length_km(curve_pts)
                    seg_km = round(max(1.2, raw_len * (1.03 if has_wp else DEFAULT_CIRCUITY)), 2)
                    seg_min = round(max(2.0, seg_km / speed * 60.0), 1)
                    total_km += seg_km
                    segments.append((u, v, seg_km, seg_min, make_linestring(curve_pts)))

                    if not line_points:
                        line_points.extend(curve_pts)
                    else:
                        line_points.extend(curve_pts[1:])

                # 若本地有同名 OSM 真实折线且点数更丰富，优先作为整线显示几何
                if name in osm_geoms and len(osm_geoms[name]) > len(line_points):
                    line_points = osm_geoms[name]

                total_line_vertices += len(line_points)
                cur = conn.execute(
                    """
                    INSERT INTO rail_line
                        (code, name, transport_mode, region_type, city, color, total_length_km, geojson, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE')
                    """,
                    (code, name, mode, region_type, city, color, round(total_km, 2), make_linestring(line_points)),
                )
                line_id = cur.lastrowid

                for u, v, seg_km, seg_min, seg_geo in segments:
                    conn.execute(
                        """
                        INSERT INTO rail_edge
                            (line_id, from_station_id, to_station_id, transport_mode, distance_km, duration_min, bidirectional, geojson, is_blocked)
                        VALUES (?, ?, ?, ?, ?, ?, 1, ?, 0)
                        """,
                        (line_id, station_id_map[u], station_id_map[v], mode, seg_km, seg_min, seg_geo),
                    )
                    adj[u].append((v, seg_km, seg_min))
                    adj[v].append((u, seg_km, seg_min))
                    edge_count += 1

        # 3. 插入显式换乘边 + 自动补充同城 800m 内跨制式接驳边
        transfer_pairs: set[tuple[str, str]] = set()
        transfer_count = 0
        with conn:
            for u, v, t_type, walk_m, t_min, note in TRANSFER_EDGES:
                conn.execute(
                    """
                    INSERT INTO rail_transfer_edge
                        (from_station_id, to_station_id, transfer_type, walk_distance_m, transfer_min, note)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    (station_id_map[u], station_id_map[v], t_type, walk_m, t_min, note),
                )
                transfer_pairs.add((u, v))
                transfer_pairs.add((v, u))
                transfer_count += 1

            codes = list(station_pos_map.keys())
            for i in range(len(codes)):
                for j in range(i + 1, len(codes)):
                    u, v = codes[i], codes[j]
                    if (u, v) in transfer_pairs:
                        continue
                    city_u, reg_u, mode_u = station_meta_map[u]
                    city_v, reg_v, mode_v = station_meta_map[v]
                    if reg_u != reg_v or mode_u == mode_v:
                        continue
                    dist_m = int(round(haversine_km(*station_pos_map[u], *station_pos_map[v]) * 1000))
                    if dist_m <= 800:
                        est_min = max(4.0, round(dist_m / 65.0 + 3.0, 1))
                        conn.execute(
                            """
                            INSERT INTO rail_transfer_edge
                                (from_station_id, to_station_id, transfer_type, walk_distance_m, transfer_min, note)
                            VALUES (?, ?, 'CROSS_MODE', ?, ?, ?)
                            """,
                            (station_id_map[u], station_id_map[v], dist_m, est_min, f"{city_u}跨制式近距接驳"),
                        )
                        transfer_pairs.add((u, v))
                        transfer_pairs.add((v, u))
                        transfer_count += 1

        # 4. 插入车次与经停时刻表
        stop_count = 0
        with conn:
            for train_no, train_type, region_type, start_time, stop_codes in TRAINS:
                cur_min = parse_hhmm(start_time)
                cum_km = 0.0
                stop_rows = []
                for idx, scode in enumerate(stop_codes, start=1):
                    if idx == 1:
                        arr_str = start_time
                        dep_str = start_time
                        stay = 0
                    else:
                        seg_min, seg_km = shortest_rail_path(adj, stop_codes[idx - 2], scode)
                        cur_min += int(round(seg_min))
                        cum_km += seg_km
                        arr_str = format_hhmm(cur_min)
                        if idx == len(stop_codes):
                            stay = 0
                            dep_str = arr_str
                        else:
                            stay = 3 if train_type in ("G", "D", "C", "THSR") else 6
                            cur_min += stay
                            dep_str = format_hhmm(cur_min)
                    stop_rows.append((station_id_map[scode], idx, arr_str, dep_str, stay, round(cum_km, 1)))

                total_dur = cur_min - parse_hhmm(start_time)
                cur = conn.execute(
                    """
                    INSERT INTO rail_train
                        (train_no, train_type, origin_station_id, dest_station_id, total_duration_min, total_distance_km, region_type)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        train_no,
                        train_type,
                        station_id_map[stop_codes[0]],
                        station_id_map[stop_codes[-1]],
                        total_dur,
                        round(cum_km, 1),
                        region_type,
                    ),
                )
                train_id = cur.lastrowid
                for st_id, seq, arr_s, dep_s, stay_m, m_km in stop_rows:
                    conn.execute(
                        """
                        INSERT INTO rail_train_stop
                            (train_id, station_id, stop_seq, arrive_time, depart_time, stay_min, mileage_km)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """,
                        (train_id, st_id, seq, arr_s, dep_s, stay_m, m_km),
                    )
                    stop_count += 1

        print(
            f"[完成] 成功写入 {DB_PATH}："
            f"站点 {len(STATIONS)}、线路 {len(LINES)}（曲线总顶点数 {total_line_vertices}）、"
            f"运行边 {edge_count}、换乘边 {transfer_count}、车次 {len(TRAINS)}、经停记录 {stop_count}"
        )
    finally:
        conn.close()


if __name__ == "__main__":
    build_database()
