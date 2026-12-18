#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
多线程断点续传下载 Geofabrik 中国大陆各省及港澳 Shapefile 数据包（*-latest-free.shp.zip）。
存放于 scripts/data/raw/geofabrik/。纯 Python 标准库 + curl.exe。
"""

import argparse
import subprocess
import sys
import zipfile
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

GEOFABRIK_DIR = Path(__file__).resolve().parent / "raw" / "geofabrik"

# 29 个不重叠省级包（guangdong 含港澳；hebei 含京津，避免重复）
ALL_MAINLAND_HKM = [
    "anhui", "chongqing", "fujian", "gansu", "guangdong", "guangxi",
    "guizhou", "hainan", "hebei", "heilongjiang", "henan", "hubei",
    "hunan", "inner-mongolia", "jiangsu", "jiangxi", "jilin", "liaoning",
    "ningxia", "qinghai", "shaanxi", "shandong", "shanghai", "shanxi",
    "sichuan", "tibet", "xinjiang", "yunnan", "zhejiang",
]

PRESETS = {
    "hkm": ["hong-kong", "macau"],
    "core": [
        "hong-kong", "macau", "beijing", "tianjin", "shanghai",
        "guangdong", "jiangsu", "zhejiang", "sichuan", "chongqing", "hubei",
    ],
    "all": ALL_MAINLAND_HKM,
}


def download_one(region: str) -> tuple[str, bool, str]:
    url = f"https://download.geofabrik.de/asia/china/{region}/{region}-latest-free.shp.zip"
    target = GEOFABRIK_DIR / f"{region}-latest-free.shp.zip"
    part = GEOFABRIK_DIR / f"{region}-latest-free.shp.zip.part"

    if target.exists() and target.stat().st_size > 1024 and zipfile.is_zipfile(target):
        mb = target.stat().st_size / (1024 * 1024)
        return region, True, f"已存在完整压缩包（{mb:.1f} MB），跳过"

    cmd = [
        "curl.exe",
        "-sS",
        "-L",
        "-C", "-",
        "--retry", "3",
        "--retry-delay", "3",
        "--connect-timeout", "20",
        "-o", str(part),
        url,
    ]
    res = subprocess.run(cmd, capture_output=True, text=True)
    if res.returncode != 0:
        err = (res.stderr or "").strip() or f"exit={res.returncode}"
        return region, False, f"curl 失败: {err}"

    if not part.exists() or part.stat().st_size < 1024 or not zipfile.is_zipfile(part):
        return region, False, "下载文件校验失败（非有效 zip）"

    if target.exists():
        target.unlink()
    part.rename(target)
    mb = target.stat().st_size / (1024 * 1024)
    return region, True, f"下载完成（{mb:.1f} MB）"


def main() -> int:
    parser = argparse.ArgumentParser(description="下载 Geofabrik 中国省级与港澳 OSM Shapefile")
    parser.add_argument(
        "--preset",
        choices=list(PRESETS.keys()),
        default="hkm",
        help="预设集合: hkm(香港+澳门), core(重点省市), all(29省全量覆盖大陆+港澳)",
    )
    parser.add_argument("--regions", nargs="+", help="自定义指定区域 slug（覆盖 --preset）")
    parser.add_argument("--workers", type=int, default=4, help="并发下载线程数（默认 4）")
    args = parser.parse_args()

    regions = args.regions if args.regions else PRESETS[args.preset]
    GEOFABRIK_DIR.mkdir(parents=True, exist_ok=True)
    print(f"[启动] 准备下载 {len(regions)} 个区域至 {GEOFABRIK_DIR}（并发={args.workers}）")

    ok_cnt = 0
    failed: list[tuple[str, str]] = []
    with ThreadPoolExecutor(max_workers=max(1, args.workers)) as pool:
        futures = {pool.submit(download_one, r): r for r in regions}
        for fut in as_completed(futures):
            reg, ok, msg = fut.result()
            tag = "OK" if ok else "FAIL"
            print(f"  [{tag}] {reg:16s} -> {msg}")
            if ok:
                ok_cnt += 1
            else:
                failed.append((reg, msg))

    print(f"[汇总] 成功 {ok_cnt}/{len(regions)}，失败 {len(failed)}")
    if failed:
        for r, m in failed:
            print(f"  失败项: {r} -> {m}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
