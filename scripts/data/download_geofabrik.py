#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Geofabrik 远程 ZIP 分片精准下载器（HTTP Range）：
仅拉取每个省级 .shp.zip 末尾目录及内部 gis_osm_railways_free_1 与 gis_osm_transport_free_1
的 .shp/.dbf 4 个文件，重新打包为极简 .shp.zip，相比下载整包节省约 99% 流量。
纯 Python 标准库实现。
"""

import argparse
import io
import sys
import time
import urllib.error
import urllib.request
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

CUSTOM_REGION_URLS = {
    "laos": "https://download.geofabrik.de/asia/laos/laos-latest-free.shp.zip",
}

PRESETS = {
    "hkm": ["hong-kong", "macau"],
    "core": [
        "hebei", "shanghai", "jiangsu", "zhejiang",
        "guangdong", "hubei", "sichuan", "chongqing", "shaanxi",
    ],
    "all": ALL_MAINLAND_HKM,
}


class HttpRangeFile(io.RawIOBase):
    """将支持 HTTP Range 的远程文件包装为可 seek/read 的只读类文件对象，供 zipfile 直接读取。"""

    def __init__(self, opener: urllib.request.OpenerDirector, url: str, total_size: int) -> None:
        self.opener = opener
        self.url = url
        self.total_size = total_size
        self.pos = 0
        self.bytes_fetched = 0
        self.cache_start = 0
        self.cache_data = b""

    def readable(self) -> bool:
        return True

    def seekable(self) -> bool:
        return True

    def tell(self) -> int:
        return self.pos

    def seek(self, offset: int, whence: int = io.SEEK_SET) -> int:
        if whence == io.SEEK_SET:
            self.pos = offset
        elif whence == io.SEEK_CUR:
            self.pos += offset
        elif whence == io.SEEK_END:
            self.pos = self.total_size + offset
        self.pos = max(0, min(self.pos, self.total_size))
        return self.pos

    def prefetch(self, start: int, length: int) -> None:
        end = min(self.total_size - 1, start + length - 1)
        if start > end:
            return
        if self.cache_data and start >= self.cache_start and (end + 1) <= self.cache_start + len(self.cache_data):
            return
        data = self._fetch_range(start, end)
        self.cache_start = start
        self.cache_data = data

    def _fetch_range(self, start: int, end: int) -> bytes:
        last_err: Exception | None = None
        for attempt in range(3):
            req = urllib.request.Request(
                self.url,
                headers={
                    "Range": f"bytes={start}-{end}",
                    "User-Agent": "RailVisualizationSystem/1.0",
                },
            )
            try:
                with self.opener.open(req, timeout=30) as resp:
                    if resp.status not in (200, 206):
                        raise RuntimeError(f"意外状态码 HTTP {resp.status}")
                    chunk = resp.read()
                    self.bytes_fetched += len(chunk)
                    return chunk
            except (urllib.error.URLError, TimeoutError, RuntimeError, OSError) as exc:
                last_err = exc
                time.sleep(1.5 * (attempt + 1))
        raise RuntimeError(f"Range [{start}-{end}] 拉取失败: {last_err}")

    def read(self, size: int = -1) -> bytes:
        if self.pos >= self.total_size or size == 0:
            return b""
        if size < 0:
            size = self.total_size - self.pos
        end = min(self.total_size - 1, self.pos + size - 1)

        if (
            self.cache_data
            and self.pos >= self.cache_start
            and (end + 1) <= self.cache_start + len(self.cache_data)
        ):
            rel = self.pos - self.cache_start
            out = self.cache_data[rel : rel + (end - self.pos + 1)]
            self.pos += len(out)
            return out

        # 未命中缓存时直接拉取所需区间（至少 64KB 对齐减少请求数）
        fetch_end = min(self.total_size - 1, max(end, self.pos + 65535))
        data = self._fetch_range(self.pos, fetch_end)
        self.cache_start = self.pos
        self.cache_data = data
        need = end - self.pos + 1
        out = data[:need]
        self.pos += len(out)
        return out


def build_opener(direct: bool) -> urllib.request.OpenerDirector:
    if direct:
        return urllib.request.build_opener(urllib.request.ProxyHandler({}))
    return urllib.request.build_opener()


def resolve_remote_zip(opener: urllib.request.OpenerDirector, url: str) -> tuple[str, int]:
    req = urllib.request.Request(
        url,
        method="HEAD",
        headers={"User-Agent": "RailVisualizationSystem/1.0"},
    )
    with opener.open(req, timeout=20) as resp:
        final_url = resp.geturl()
        length = int(resp.headers.get("Content-Length", "0"))
        if length <= 0:
            raise RuntimeError("无法获取远程文件大小")
        return final_url, length


def is_target_member(filename: str) -> bool:
    low = filename.lower()
    if not low.endswith((".shp", ".dbf")):
        return False
    return ("railways_free" in low) or ("transport_free" in low)


def download_one(region: str, direct: bool = False) -> tuple[str, bool, str, int, int]:
    target = GEOFABRIK_DIR / f"{region}-latest-free.shp.zip"
    if target.exists() and target.stat().st_size > 10240 and zipfile.is_zipfile(target):
        mb = target.stat().st_size / (1024 * 1024)
        return region, True, f"已存在本地包（{mb:.2f} MB），跳过", 0, 0

    url = CUSTOM_REGION_URLS.get(
        region,
        f"https://download.geofabrik.de/asia/china/{region}/{region}-latest-free.shp.zip",
    )
    opener = build_opener(direct)

    try:
        final_url, total_size = resolve_remote_zip(opener, url)
        rf = HttpRangeFile(opener, final_url, total_size)
        # 预取末尾 64KB（含 EOCD 与绝大多数中央目录）
        tail = min(total_size, 65536)
        rf.prefetch(total_size - tail, tail)

        part = GEOFABRIK_DIR / f"{region}-latest-free.shp.zip.range.tmp"
        with zipfile.ZipFile(rf, "r") as remote_zf:
            members = [info for info in remote_zf.infolist() if is_target_member(info.filename)]
            if not members:
                raise RuntimeError("未找到 railways/transport 目标文件")

            with zipfile.ZipFile(part, "w", compression=zipfile.ZIP_DEFLATED) as local_zf:
                for info in members:
                    # 一次性预取单个压缩成员（局部文件头 + 压缩载荷 + 2KB 冗余）
                    fetch_len = info.compress_size + len(info.filename) + 2048
                    rf.prefetch(info.header_offset, fetch_len)
                    content = remote_zf.read(info.filename)
                    local_zf.writestr(info.filename, content)

        for _ in range(5):
            try:
                if target.exists():
                    target.unlink()
                part.rename(target)
                break
            except PermissionError:
                time.sleep(0.5)

        used_mb = rf.bytes_fetched / (1024 * 1024)
        full_mb = total_size / (1024 * 1024)
        msg = f"精准摘取 {len(members)} 文件（消耗 {used_mb:.2f} MB / 原整包 {full_mb:.1f} MB）"
        return region, True, msg, rf.bytes_fetched, total_size
    except Exception as exc:
        return region, False, f"失败: {exc}", 0, 0


def main() -> int:
    parser = argparse.ArgumentParser(description="HTTP Range 精准下载 Geofabrik 铁路与车站数据")
    parser.add_argument(
        "--preset",
        choices=list(PRESETS.keys()),
        default="all",
        help="预设集合: hkm(香港+澳门), core(核心9省市), all(29省全量覆盖大陆+港澳)",
    )
    parser.add_argument("--regions", nargs="+", help="自定义指定区域 slug（覆盖 --preset）")
    parser.add_argument("--workers", type=int, default=4, help="并发下载线程数（默认 4）")
    parser.add_argument("--direct", action="store_true", help="强制直连，忽略系统代理")
    args = parser.parse_args()

    regions = args.regions if args.regions else PRESETS[args.preset]
    GEOFABRIK_DIR.mkdir(parents=True, exist_ok=True)
    mode_tip = "强制直连" if args.direct else "自动代理/网络"
    print(f"[启动] 准备精准摘取 {len(regions)} 个区域至 {GEOFABRIK_DIR}（并发={args.workers} | {mode_tip}）", flush=True)

    ok_cnt = 0
    total_fetched = 0
    total_orig = 0
    failed: list[tuple[str, str]] = []

    with ThreadPoolExecutor(max_workers=max(1, args.workers)) as pool:
        futures = {pool.submit(download_one, r, args.direct): r for r in regions}
        for fut in as_completed(futures):
            reg, ok, msg, fetched, orig = fut.result()
            tag = "OK" if ok else "FAIL"
            print(f"  [{tag}] {reg:16s} -> {msg}", flush=True)
            if ok:
                ok_cnt += 1
                total_fetched += fetched
                total_orig += orig
            else:
                failed.append((reg, msg))

    fetched_mb = total_fetched / (1024 * 1024)
    orig_mb = total_orig / (1024 * 1024)
    print(
        f"[汇总] 成功 {ok_cnt}/{len(regions)}，失败 {len(failed)} | "
        f"实际消耗流量 {fetched_mb:.2f} MB（原整包合计 {orig_mb:.1f} MB）",
        flush=True,
    )
    if failed:
        for r, m in failed:
            print(f"  失败项: {r} -> {m}", flush=True)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
