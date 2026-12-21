#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
基于全量真实 OSM 站点坐标，重建 rail_transfer_edge 跨制式/枢纽换乘边：
1. CROSS_MODE: 火车站/高铁站 <-> 周边 600m 内真实地铁/轻轨/捷运/港铁站
2. SAME_STATION: 同枢纽不同制式干线站（如台湾高铁 <-> 台铁）周边 500m 互通
3. PORT_CONNECT: 跨境口岸站（大陆 <-> 香港/澳门）周边 1200m 接驳
"""

import math
import sqlite3
from collections import defaultdict
from pathlib import Path

DB_PATH = Path(__file__).resolve().parents[2] / "backend" / "data" / "rail.db"

MAINLINE_MODES = {"HSR", "RAIL", "INTERCITY", "FOREST_RAIL"}
URBAN_MODES = {"SUBWAY", "LIGHT_RAIL"}


def haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    r = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.atan2(math.sqrt(a), math.sqrt(1 - a))


def grid_key(lat: float, lon: float, step: float = 0.015):
    return (int(math.floor(lat / step)), int(math.floor(lon / step)))


def main():
    conn = sqlite3.connect(str(DB_PATH))
    conn.row_factory = sqlite3.Row
    cur = conn.cursor()

    stations = [dict(r) for r in cur.execute("""
        SELECT id, name, city, region_type, transport_mode, rail_system, lon, lat
        FROM rail_station
        WHERE lon IS NOT NULL AND lat IS NOT NULL
    """).fetchall()]

    # 按 0.015° (~1.5km) 建空间网格索引
    grid = defaultdict(list)
    for st in stations:
        grid[grid_key(st["lat"], st["lon"])].append(st)

    def nearby(st):
        gx, gy = grid_key(st["lat"], st["lon"])
        out = []
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                out.extend(grid.get((gx + dx, gy + dy), ()))
        return out

    edges = []
    seen_pairs = set()

    for st in stations:
        mode = st["transport_mode"]
        if mode not in MAINLINE_MODES:
            continue

        urban_cands = []
        same_hub_cands = []
        port_cands = []

        for nb in nearby(st):
            if nb["id"] == st["id"]:
                continue
            d = haversine_m(st["lat"], st["lon"], nb["lat"], nb["lon"])
            if d > 1200:
                continue

            nb_mode = nb["transport_mode"]
            if nb["region_type"] != st["region_type"] and d <= 1200:
                port_cands.append((d, nb))
            elif nb_mode in URBAN_MODES and d <= 600:
                urban_cands.append((d, nb))
            elif nb_mode in MAINLINE_MODES and nb_mode != mode and d <= 500:
                same_hub_cands.append((d, nb))

        # 1. 火车站 <-> 周边 600m 地铁/轻轨（按站名去重，最多 4 条）
        urban_cands.sort(key=lambda x: x[0])
        used_names = set()
        kept_urban = 0
        for d, nb in urban_cands:
            norm_name = nb["name"].strip()
            if norm_name in used_names:
                continue
            pair = (min(st["id"], nb["id"]), max(st["id"], nb["id"]))
            if pair in seen_pairs:
                continue
            seen_pairs.add(pair)
            used_names.add(norm_name)
            dist_m = max(30, int(round(d)))
            walk_min = max(3, int(round(dist_m / 65.0 + 2.0)))
            sys_name = (nb["rail_system"] or "").strip() or nb["transport_mode"]
            note = f"近邻轨交换乘（{sys_name}）"
            edges.append((st["id"], nb["id"], "CROSS_MODE", dist_m, walk_min, note))
            kept_urban += 1
            if kept_urban >= 4:
                break

        # 2. 同枢纽不同制式干线站（最多 2 条）
        same_hub_cands.sort(key=lambda x: x[0])
        for d, nb in same_hub_cands[:2]:
            pair = (min(st["id"], nb["id"]), max(st["id"], nb["id"]))
            if pair in seen_pairs:
                continue
            seen_pairs.add(pair)
            dist_m = max(30, int(round(d)))
            walk_min = max(5, int(round(dist_m / 65.0 + 3.0)))
            note = "同枢纽跨制式换乘"
            edges.append((st["id"], nb["id"], "SAME_STATION", dist_m, walk_min, note))

        # 3. 跨境口岸接驳（最多 2 条）
        port_cands.sort(key=lambda x: x[0])
        for d, nb in port_cands[:2]:
            pair = (min(st["id"], nb["id"]), max(st["id"], nb["id"]))
            if pair in seen_pairs:
                continue
            seen_pairs.add(pair)
            dist_m = max(50, int(round(d)))
            walk_min = max(15, int(round(dist_m / 60.0 + 12.0)))
            note = "跨境口岸通关换乘"
            edges.append((st["id"], nb["id"], "PORT_CONNECT", dist_m, walk_min, note))

    cur.execute("DELETE FROM rail_transfer_edge")
    cur.executemany("""
        INSERT INTO rail_transfer_edge
            (from_station_id, to_station_id, transfer_type, walk_distance_m, transfer_min, note)
        VALUES (?, ?, ?, ?, ?, ?)
    """, edges)
    conn.commit()

    by_type = defaultdict(int)
    for e in edges:
        by_type[e[2]] += 1
    print(f"[DONE] 重建 rail_transfer_edge 完成：共 {len(edges)} 条 -> {dict(by_type)}")

    # 抽样校验重点枢纽
    for kw in ("北京朝阳站", "北京南站", "上海虹桥站", "香港西九龙站", "台北车站"):
        rows = cur.execute("""
            SELECT sf.name AS fn, st.name AS tn, te.walk_distance_m AS dm,
                   te.transfer_min AS tm, te.note
            FROM rail_transfer_edge te
            JOIN rail_station sf ON te.from_station_id = sf.id
            JOIN rail_station st ON te.to_station_id = st.id
            WHERE sf.name LIKE ? OR st.name LIKE ?
            LIMIT 4
        """, (f"%{kw}%", f"%{kw}%")).fetchall()
        print(f"  [{kw}] -> " + "; ".join(f"{r['fn']} <-> {r['tn']} ({r['dm']}m/{r['tm']}m, {r['note']})" for r in rows))

    conn.close()


if __name__ == "__main__":
    main()
