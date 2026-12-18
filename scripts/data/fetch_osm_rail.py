#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从 OpenStreetMap Overpass API 拉取指定区域（如港澳台及重点城市）的
轨道交通站点（--mode station）或真实线路几何（--mode geom），
缓存在 scripts/data/raw/ 目录下。纯 Python 标准库实现。
"""

import argparse
import json
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from geo_utils import douglas_peucker

RAW_DIR = Path(__file__).resolve().parent / "raw"

OVERPASS_ENDPOINTS = [
    "https://overpass-api.de/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
]

REGION_BBOXES = {
    "hk": ("香港特别行政区", (22.15, 113.82, 22.58, 114.44)),
    "mo": ("澳门特别行政区", (22.10, 113.52, 22.22, 113.60)),
    "tw": ("台湾省", (21.85, 120.00, 25.35, 122.05)),
    "beijing": ("北京市核心区", (39.75, 116.15, 40.08, 116.65)),
    "shanghai": ("上海市核心区", (31.05, 121.25, 31.38, 121.68)),
    "guangzhou": ("广州市核心区", (22.95, 113.15, 23.32, 113.52)),
    "shenzhen": ("深圳市", (22.45, 113.75, 22.85, 114.60)),
}


def build_station_query(bbox: tuple[float, float, float, float]) -> str:
    s, w, n, e = bbox
    return f"""
[out:json][timeout:45];
(
  node["railway"~"station|halt|subway_entrance"]({s},{w},{n},{e});
);
out center tags;
""".strip()


def build_geom_query(bbox: tuple[float, float, float, float]) -> str:
    s, w, n, e = bbox
    return f"""
[out:json][timeout:60];
(
  relation["route"~"train|subway|light_rail|monorail"]({s},{w},{n},{e});
);
out geom;
""".strip()


def post_overpass(query: str, label: str, timeout_sec: int = 55) -> dict | None:
    data = urllib.parse.urlencode({"data": query}).encode("utf-8")
    for endpoint in OVERPASS_ENDPOINTS:
        print(f"[采集] 正在从 {endpoint} 拉取 {label}...")
        req = urllib.request.Request(
            endpoint,
            data=data,
            headers={
                "User-Agent": "RailVisualizationSystem/1.0 (educational-research)",
                "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=timeout_sec) as resp:
                return json.loads(resp.read().decode("utf-8"))
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as exc:
            print(f"[警告] {endpoint} 拉取 {label} 失败: {exc}")
    return None


def fetch_stations(region_key: str) -> bool:
    label, bbox = REGION_BBOXES[region_key]
    parsed = post_overpass(build_station_query(bbox), f"{label}站点")
    if parsed is None:
        return False
    RAW_DIR.mkdir(parents=True, exist_ok=True)
    out_file = RAW_DIR / f"{region_key}.json"
    out_file.write_text(json.dumps(parsed, ensure_ascii=False), encoding="utf-8")
    print(f"[成功] {label}站点已保存至 {out_file}，共 {len(parsed.get('elements', []))} 条要素")
    return True


def fetch_geoms(regions: list[str]) -> bool:
    geom_file = RAW_DIR / "osm_geoms.json"
    existing: dict[str, list[list[float]]] = {}
    if geom_file.exists():
        try:
            existing = json.loads(geom_file.read_text(encoding="utf-8"))
        except json.JSONDecodeError:
            existing = {}

    ok = 0
    for r in regions:
        label, bbox = REGION_BBOXES[r]
        parsed = post_overpass(build_geom_query(bbox), f"{label}线路几何")
        if parsed is None:
            continue
        ok += 1
        for el in parsed.get("elements", []):
            tags = el.get("tags") or {}
            name = tags.get("name:zh") or tags.get("name")
            if not name:
                continue
            pts: list[tuple[float, float]] = []
            for mem in el.get("members", []):
                if mem.get("type") == "way" and mem.get("geometry"):
                    pts.extend((float(g["lon"]), float(g["lat"])) for g in mem["geometry"])
            if len(pts) >= 2:
                simplified = douglas_peucker(pts, epsilon=0.0008)
                existing[name] = [[round(x, 6), round(y, 6)] for x, y in simplified]

    RAW_DIR.mkdir(parents=True, exist_ok=True)
    geom_file.write_text(json.dumps(existing, ensure_ascii=False), encoding="utf-8")
    print(f"[完成] 已缓存 {len(existing)} 条 OSM 真实线路几何至 {geom_file}（成功区域 {ok}/{len(regions)}）")
    return ok > 0


def main() -> int:
    parser = argparse.ArgumentParser(description="从 OSM Overpass API 拉取轨交原始数据")
    parser.add_argument(
        "--regions",
        nargs="+",
        default=["hk", "mo"],
        choices=list(REGION_BBOXES.keys()),
        help="要采集的区域列表",
    )
    parser.add_argument(
        "--mode",
        choices=["station", "geom"],
        default="station",
        help="station=采集站点坐标, geom=采集线路真实折线几何",
    )
    args = parser.parse_args()

    if args.mode == "geom":
        fetch_geoms(args.regions)
        return 0

    ok_count = sum(1 for r in args.regions if fetch_stations(r))
    print(f"采集结束：成功 {ok_count}/{len(args.regions)} 个区域。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
