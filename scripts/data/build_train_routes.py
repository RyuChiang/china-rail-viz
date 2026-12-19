#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
离线基于本地 osm_rail_segment（真实 OSM 铁轨）构建全国+港澳台+老挝铁路拓扑图，
对所有车次的唯一相邻站间区间（约 1.1 万对）运行加权 A* 寻路，
生成贴合真实铁轨的几何轨迹并写入 rail_stop_pair_route 表。
"""

import heapq
import json
import math
import sqlite3
import time
from pathlib import Path

from geo_utils import douglas_peucker

REPO_ROOT = Path(__file__).resolve().parents[2]
DB_PATH = REPO_ROOT / "backend" / "data" / "rail.db"

# 0.002 度（约 200 米）网格焊接，自动桥接双线、道岔与微小 OSM 端点断口
GRID_SCALE = 500.0
SNAP_CELL = 50.0  # 0.02 度（约 2 km）用于车站快速吸附


def fast_km(lon1: float, lat1: float, lon2: float, lat2: float) -> float:
    cos_lat = math.cos(math.radians((lat1 + lat2) * 0.5))
    dx = (lon2 - lon1) * cos_lat * 111.32
    dy = (lat2 - lat1) * 110.57
    return math.hypot(dx, dy)


def build_osm_graph(conn: sqlite3.Connection):
    t0 = time.time()
    rows = conn.execute(
        """
        SELECT mode, coords_json
        FROM osm_rail_segment
        WHERE mode IN ('HSR', 'INTERCITY', 'RAIL')
        """
    ).fetchall()

    cell_to_nid: dict[tuple[int, int], int] = {}
    node_lon: list[float] = []
    node_lat: list[float] = []
    node_has_hsr: list[bool] = []
    node_has_rail: list[bool] = []
    # edge_map[(u, v)] = (dist_km, flags)  flags: bit0=RAIL, bit1=HSR
    edge_map: dict[tuple[int, int], tuple[float, int]] = {}

    def get_node(lon: float, lat: float) -> int:
        key = (round(lon * GRID_SCALE), round(lat * GRID_SCALE))
        nid = cell_to_nid.get(key)
        if nid is None:
            nid = len(node_lon)
            cell_to_nid[key] = nid
            node_lon.append(lon)
            node_lat.append(lat)
            node_has_hsr.append(False)
            node_has_rail.append(False)
        return nid

    for mode, coords_json in rows:
        raw = json.loads(coords_json)
        if len(raw) < 2:
            continue
        pts = [(float(p[0]), float(p[1])) for p in raw]
        if len(pts) > 3:
            pts = douglas_peucker(pts, epsilon=0.0015)
        flag = 2 if mode in ("HSR", "INTERCITY") else 1

        prev_nid = get_node(pts[0][0], pts[0][1])
        if flag == 2:
            node_has_hsr[prev_nid] = True
        else:
            node_has_rail[prev_nid] = True

        for i in range(1, len(pts)):
            cur_nid = get_node(pts[i][0], pts[i][1])
            if flag == 2:
                node_has_hsr[cur_nid] = True
            else:
                node_has_rail[cur_nid] = True
            if cur_nid == prev_nid:
                continue
            u, v = (prev_nid, cur_nid) if prev_nid < cur_nid else (cur_nid, prev_nid)
            d = fast_km(node_lon[u], node_lat[u], node_lon[v], node_lat[v])
            if d > 80.0:
                prev_nid = cur_nid
                continue
            prev_e = edge_map.get((u, v))
            if prev_e is None:
                edge_map[(u, v)] = (d, flag)
            else:
                edge_map[(u, v)] = (min(prev_e[0], d), prev_e[1] | flag)
            prev_nid = cur_nid

    n = len(node_lon)
    adj: list[list[tuple[int, float, int]]] = [[] for _ in range(n)]
    for (u, v), (d, fl) in edge_map.items():
        adj[u].append((v, d, fl))
        adj[v].append((u, d, fl))

    # 过滤掉孤立小碎片（< 15 节点的独立站场/专用线），避免车站吸附到死胡同组件导致寻路失败
    comp_id = [-1] * n
    keep_node = [False] * n
    cid = 0
    for start in range(n):
        if comp_id[start] != -1:
            continue
        stack = [start]
        comp_id[start] = cid
        members = [start]
        while stack:
            u = stack.pop()
            for v, _, _ in adj[u]:
                if comp_id[v] == -1:
                    comp_id[v] = cid
                    stack.append(v)
                    members.append(v)
        if len(members) >= 15:
            for m in members:
                keep_node[m] = True
        cid += 1

    snap_grid: dict[tuple[int, int], list[int]] = {}
    kept_cnt = 0
    for nid in range(n):
        if not keep_node[nid]:
            continue
        kept_cnt += 1
        sx = int(node_lon[nid] * SNAP_CELL)
        sy = int(node_lat[nid] * SNAP_CELL)
        snap_grid.setdefault((sx, sy), []).append(nid)

    print(f"[建图] 完成：{n} 节点（主网可吸附 {kept_cnt}），{len(edge_map)} 边（耗时 {time.time() - t0:.1f}s）")
    return node_lon, node_lat, node_has_hsr, node_has_rail, adj, snap_grid


def snap_station(
    lon: float,
    lat: float,
    prefer_hsr: bool,
    node_lon: list[float],
    node_lat: list[float],
    node_has_hsr: list[bool],
    node_has_rail: list[bool],
    snap_grid: dict[tuple[int, int], list[int]],
) -> int:
    sx = int(lon * SNAP_CELL)
    sy = int(lat * SNAP_CELL)
    best_pref = -1
    best_pref_d = 3.0
    best_any = -1
    best_any_d = 6.0

    for dx in (-2, -1, 0, 1, 2):
        for dy in (-2, -1, 0, 1, 2):
            for nid in snap_grid.get((sx + dx, sy + dy), ()):
                d = fast_km(lon, lat, node_lon[nid], node_lat[nid])
                if d < best_any_d:
                    best_any_d = d
                    best_any = nid
                is_pref = node_has_hsr[nid] if prefer_hsr else node_has_rail[nid]
                if is_pref and d < best_pref_d:
                    best_pref_d = d
                    best_pref = nid
    return best_pref if best_pref != -1 else best_any


def astar_route(
    src: int,
    dst: int,
    prefer_hsr: bool,
    straight_km: float,
    node_lon: list[float],
    node_lat: list[float],
    adj: list[list[tuple[int, float, int]]],
    max_expansions: int = 45000,
) -> list[int] | None:
    if src == dst:
        return [src]

    dst_lon = node_lon[dst]
    dst_lat = node_lat[dst]
    cos_lat = math.cos(math.radians(dst_lat))
    max_cost = max(straight_km * 3.2, straight_km + 150.0)
    pref_bit = 2 if prefer_hsr else 1

    g_score: dict[int, float] = {src: 0.0}
    came_from: dict[int, int] = {}
    h0 = math.hypot((dst_lon - node_lon[src]) * cos_lat * 111.32, (dst_lat - node_lat[src]) * 110.57)
    pq: list[tuple[float, int]] = [(h0, src)]
    expanded = 0

    while pq and expanded < max_expansions:
        f_cur, u = heapq.heappop(pq)
        if u == dst:
            path = [dst]
            cur = dst
            while cur in came_from:
                cur = came_from[cur]
                path.append(cur)
            path.reverse()
            return path

        g_u = g_score[u]
        if f_cur > max_cost * 1.4:
            continue
        expanded += 1

        for v, dist_km, fl in adj[u]:
            mult = 1.0 if (fl & pref_bit) else 1.22
            ng = g_u + dist_km * mult
            if ng > max_cost:
                continue
            old = g_score.get(v)
            if old is None or ng < old:
                g_score[v] = ng
                came_from[v] = u
                hv = math.hypot((dst_lon - node_lon[v]) * cos_lat * 111.32, (dst_lat - node_lat[v]) * 110.57)
                heapq.heappush(pq, (ng + hv, v))

    return None


def main() -> int:
    if not DB_PATH.exists():
        print(f"[错误] 数据库不存在: {DB_PATH}")
        return 1

    conn = sqlite3.connect(DB_PATH)
    try:
        with conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS rail_stop_pair_route (
                    from_station_id INTEGER NOT NULL,
                    to_station_id INTEGER NOT NULL,
                    route_kind VARCHAR(8) NOT NULL,
                    coords_json TEXT NOT NULL,
                    PRIMARY KEY (from_station_id, to_station_id, route_kind)
                )
                """
            )

        node_lon, node_lat, node_has_hsr, node_has_rail, adj, snap_grid = build_osm_graph(conn)

        pairs = conn.execute(
            """
            SELECT DISTINCT
                CASE WHEN s1.station_id < s2.station_id THEN s1.station_id ELSE s2.station_id END AS a,
                CASE WHEN s1.station_id < s2.station_id THEN s2.station_id ELSE s1.station_id END AS b,
                CASE WHEN t.train_type IN ('G','D','C','X','THSR') THEN 'HSR' ELSE 'RAIL' END AS kind
            FROM rail_train_stop s1
            JOIN rail_train_stop s2 ON s1.train_id = s2.train_id AND s2.stop_seq = s1.stop_seq + 1
            JOIN rail_train t ON t.id = s1.train_id
            WHERE s1.station_id != s2.station_id
            """
        ).fetchall()

        st_coords: dict[int, tuple[float, float]] = {
            sid: (float(lon), float(lat))
            for sid, lon, lat in conn.execute("SELECT id, lon, lat FROM rail_station").fetchall()
        }

        snap_cache: dict[tuple[int, bool], int] = {}

        def get_snapped(sid: int, prefer_hsr: bool) -> int:
            key = (sid, prefer_hsr)
            nid = snap_cache.get(key)
            if nid is None:
                lon, lat = st_coords[sid]
                nid = snap_station(lon, lat, prefer_hsr, node_lon, node_lat, node_has_hsr, node_has_rail, snap_grid)
                snap_cache[key] = nid
            return nid

        t1 = time.time()
        ok_rows: list[tuple[int, int, str, str]] = []
        miss_cnt = 0

        for idx, (a, b, kind) in enumerate(pairs, start=1):
            if a not in st_coords or b not in st_coords:
                miss_cnt += 1
                continue
            prefer_hsr = kind == "HSR"
            na = get_snapped(a, prefer_hsr)
            nb = get_snapped(b, prefer_hsr)
            if na == -1 or nb == -1:
                miss_cnt += 1
                continue
            lon_a, lat_a = st_coords[a]
            lon_b, lat_b = st_coords[b]
            straight = fast_km(lon_a, lat_a, lon_b, lat_b)
            if straight < 0.3:
                miss_cnt += 1
                continue

            path_ids = astar_route(na, nb, prefer_hsr, straight, node_lon, node_lat, adj)
            if not path_ids or len(path_ids) < 2:
                miss_cnt += 1
                continue

            pts = [(lon_a, lat_a)]
            for nid in path_ids:
                pts.append((node_lon[nid], node_lat[nid]))
            pts.append((lon_b, lat_b))

            simp = douglas_peucker(pts, epsilon=0.0012)
            if len(simp) < 2:
                simp = [pts[0], pts[-1]]
            coords_json = json.dumps([[round(x, 4), round(y, 4)] for x, y in simp], separators=(",", ":"))
            ok_rows.append((a, b, kind, coords_json))

            if idx % 2000 == 0:
                print(f"[寻路] 进度 {idx}/{len(pairs)}，已贴轨 {len(ok_rows)}，未命中 {miss_cnt}（{time.time() - t1:.1f}s）")

        with conn:
            conn.execute("DELETE FROM rail_stop_pair_route")
            conn.executemany(
                """
                INSERT INTO rail_stop_pair_route (from_station_id, to_station_id, route_kind, coords_json)
                VALUES (?, ?, ?, ?)
                """,
                ok_rows,
            )

        rate = (len(ok_rows) / max(1, len(pairs))) * 100.0
        print(
            f"[完成] 站间真实轨道预计算完成：成功贴轨 {len(ok_rows)}/{len(pairs)}（{rate:.1f}%），"
            f"未命中 {miss_cnt}，总耗时 {time.time() - t1:.1f}s"
        )
        return 0
    finally:
        conn.close()


if __name__ == "__main__":
    raise SystemExit(main())
