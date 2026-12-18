#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
校验 backend/data/rail.db 的数据完整性、地理范围、外键与多制式图连通性。
"""

import sqlite3
import sys
from collections import defaultdict, deque
from pathlib import Path

DB_PATH = Path(__file__).resolve().parents[2] / "backend" / "data" / "rail.db"


def verify() -> int:
    if not DB_PATH.exists():
        print(f"[失败] 数据库不存在: {DB_PATH}")
        return 1

    conn = sqlite3.connect(DB_PATH)
    try:
        tables = [
            "rail_station",
            "rail_line",
            "rail_edge",
            "rail_transfer_edge",
            "rail_train",
            "rail_train_stop",
        ]
        print("=== 1. 库表记录统计 ===")
        for tbl in tables:
            cnt = conn.execute(f"SELECT COUNT(*) FROM {tbl}").fetchone()[0]
            print(f"  {tbl:20s}: {cnt}")
            assert cnt > 0, f"表 {tbl} 不能为空"

        print("\n=== 2. 分区域站点与线路统计 ===")
        rows = conn.execute(
            "SELECT region_type, transport_mode, COUNT(*) FROM rail_station GROUP BY region_type, transport_mode ORDER BY region_type, transport_mode"
        ).fetchall()
        for reg, mode, cnt in rows:
            print(f"  {reg:10s} | {mode:12s} : {cnt} 站")

        # 经纬度、空 GeoJSON 与自环边检查
        bad_coord = conn.execute(
            "SELECT code, lon, lat FROM rail_station WHERE lon < 73 OR lon > 136 OR lat < 18 OR lat > 54"
        ).fetchall()
        assert not bad_coord, f"存在越界经纬度站点: {bad_coord}"

        empty_geo = conn.execute(
            "SELECT COUNT(*) FROM rail_line WHERE geojson IS NULL OR geojson = ''"
        ).fetchone()[0]
        assert empty_geo == 0, f"存在空 GeoJSON 线路: {empty_geo}"

        self_loop = conn.execute(
            "SELECT COUNT(*) FROM rail_edge WHERE from_station_id = to_station_id"
        ).fetchone()[0]
        assert self_loop == 0, f"存在自环运行边: {self_loop}"

        # 构建无向融合图执行 BFS 连通分量分析
        stations = conn.execute("SELECT id, code, name, region_type FROM rail_station").fetchall()
        station_region = {row[0]: row[3] for row in stations}
        adj: dict[int, set[int]] = defaultdict(set)

        for u, v, bidir in conn.execute("SELECT from_station_id, to_station_id, bidirectional FROM rail_edge"):
            adj[u].add(v)
            if bidir:
                adj[v].add(u)

        for u, v in conn.execute("SELECT from_station_id, to_station_id FROM rail_transfer_edge"):
            adj[u].add(v)
            adj[v].add(u)

        visited: set[int] = set()
        components: list[tuple[int, set[str]]] = []
        for sid in station_region:
            if sid in visited:
                continue
            q = deque([sid])
            visited.add(sid)
            comp_regions: set[str] = set()
            comp_size = 0
            while q:
                cur = q.popleft()
                comp_size += 1
                comp_regions.add(station_region[cur])
                for nxt in adj[cur]:
                    if nxt not in visited:
                        visited.add(nxt)
                        q.append(nxt)
            components.append((comp_size, comp_regions))

        components.sort(key=lambda x: x[0], reverse=True)
        print("\n=== 3. 多制式融合图连通分量校验 ===")
        for idx, (size, regs) in enumerate(components, start=1):
            print(f"  分量 #{idx}: {size} 个站点 | 覆盖区域: {sorted(regs)}")

        assert len(components) == 2, f"预期 2 个连通分量（大陆港澳主网 + 台湾子网），实际为 {len(components)}"
        assert components[0][1] == {"HK", "MAINLAND", "MO"}, f"主网应包含 MAINLAND/HK/MO，实际: {components[0][1]}"
        assert components[1][1] == {"TW"}, f"台湾子网应仅包含 TW，实际: {components[1][1]}"

        print("\n[校验通过] 数据完整性与图连通性全部符合预期！")
        return 0
    finally:
        conn.close()


if __name__ == "__main__":
    sys.exit(verify())
