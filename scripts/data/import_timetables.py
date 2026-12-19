#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
全量拉取并导入中国国铁（GTFS）与台铁（TRA ODS 官方开放数据）车次与经停时刻表至 SQLite：
1. 中国国铁：通过 HTTP Range 仅摘取 GitHub wensimehrp/chinese-railway-gtfs 最新 Release 中的文本文件
   （跳过 ~108 MB 的 shapes.txt，实际仅消耗约 1.5 MB 流量），涵盖全国 G/D/C/Z/T/K/S/Y/普客及跨境列车。
2. 台湾铁路（台铁）：拉取台铁官方开放数据平台当日 JSON 时刻表（~2 MB）与车站坐标表（~70 KB），
   涵盖自强、太鲁阁、普悠玛、莒光、区间快、区间车（保留现有台湾高铁示例车次）。
"""

import argparse
import csv
import datetime
import json
import re
import sqlite3
import time
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

from download_geofabrik import HttpRangeFile, resolve_remote_zip
from geo_utils import haversine_km

REPO_ROOT = Path(__file__).resolve().parents[2]
DB_PATH = REPO_ROOT / "backend" / "data" / "rail.db"
RAW_DIR = Path(__file__).resolve().parent / "raw" / "timetables"
CN_GTFS_DIR = RAW_DIR / "cn_gtfs"
TRA_SCHED_PATH = RAW_DIR / "tra_schedule.json"
TRA_STATIONS_PATH = RAW_DIR / "tra_stations.json"
THSR_SCHED_PATH = RAW_DIR / "thsr_schedule.json"

TRA_LIST_URL = "https://ods.railway.gov.tw/tra-ods-web/ods/download/dataResource/railway_schedule/JSON/list"
TRA_STATIONS_URL = "https://ods.railway.gov.tw/tra-ods-web/ods/download/dataResource/0518b833e8964d53bfea3f7691aea0ee"
THSR_SEARCH_URL = "https://www.thsrc.com.tw/TimeTable/Search"
CN_GTFS_LATEST_API = "https://api.github.com/repos/wensimehrp/chinese-railway-gtfs/releases/latest"

TRAD_TO_SIMP = str.maketrans({
    "臺": "台", "東": "东", "西": "西", "南": "南", "北": "北",
    "車": "车", "站": "站", "鐵": "铁", "龍": "龙", "灣": "湾",
    "義": "义", "鳳": "凤", "豐": "丰", "萬": "万", "華": "华",
    "開": "开", "關": "关", "門": "门", "陽": "阳", "陰": "阴",
    "頭": "头", "嶺": "岭", "營": "营", "橋": "桥", "樹": "树",
    "縣": "县", "鎮": "镇", "區": "区", "場": "场", "港": "港",
    "雙": "双", "溪": "溪", "蘭": "兰", "蓮": "莲", "崗": "岗",
    "員": "员", "慶": "庆", "興": "兴", "廣": "广", "羅": "罗",
    "蘇": "苏", "澳": "澳", "礁": "礁", "龜": "龟", "頂": "顶",
    "蘆": "芦", "鶯": "莺", "壢": "坜", "楊": "杨", "湖": "湖",
    "鹽": "盐", "內": "内", "壢": "坜", "邊": "边", "裡": "里",
    "烏": "乌", "員": "员", "濁": "浊", "斗": "斗", "林": "林",
    "恆": "恒", "枋": "枋", "寮": "寮", "瀧": "泷", "知": "知",
    "池": "池", "瑞": "瑞", "穗": "穗", "壽": "寿", "榮": "荣",
    "崇": "崇", "漢": "汉", "武": "武", "廠": "厂", "寶": "宝",
    "園": "园", "雲": "云",
})


def norm_station_name(name: str) -> str:
    s = (name or "").strip().translate(TRAD_TO_SIMP)
    s = re.sub(r"[（(].*?[）)]", "", s).strip()
    for suf in ("火车站", "车站", "站"):
        if s.endswith(suf) and len(s) > len(suf):
            s = s[: -len(suf)]
            break
    return s


def download_sources(refresh: bool = False) -> None:
    RAW_DIR.mkdir(parents=True, exist_ok=True)
    CN_GTFS_DIR.mkdir(parents=True, exist_ok=True)
    opener = urllib.request.build_opener()

    # 1. 国铁 GTFS（HTTP Range 跳过 shapes.txt）
    if refresh or not (CN_GTFS_DIR / "stop_times.txt").exists() or not (CN_GTFS_DIR / "trips.txt").exists():
        print("[下载] 获取中国国铁最新 GTFS Release 元信息...")
        req = urllib.request.Request(CN_GTFS_LATEST_API, headers={"User-Agent": "RailViz/1.0"})
        rel = json.loads(opener.open(req, timeout=20).read().decode("utf-8"))
        assets = [a for a in rel.get("assets", []) if a["name"] == "output_gtfs.zip"]
        if not assets:
            raise RuntimeError("未在最新 Release 中找到 output_gtfs.zip")
        final_url, total_size = resolve_remote_zip(opener, assets[0]["browser_download_url"])
        rf = HttpRangeFile(opener, final_url, total_size)
        rf.prefetch(max(0, total_size - 65536), min(total_size, 65536))
        with zipfile.ZipFile(rf, "r") as zf:
            for info in zf.infolist():
                if info.filename.lower() == "shapes.txt":
                    continue
                (CN_GTFS_DIR / info.filename).write_bytes(zf.read(info))
        print(f"[下载] 国铁 GTFS ({rel.get('tag_name')}) 完成，消耗 {rf.bytes_fetched / 1024 / 1024:.2f} MB")

    # 2. 台铁官方每日 JSON 时刻表
    if refresh or not TRA_SCHED_PATH.exists():
        print("[下载] 获取台铁 ODS 每日时刻表列表...")
        req = urllib.request.Request(TRA_LIST_URL, headers={"User-Agent": "RailViz/1.0"})
        html = opener.open(req, timeout=20).read().decode("utf-8", "ignore")
        pairs = re.findall(r'href="([^"]*exceptionDataResource/[^"]+)"[^>]*>([^<]+)<', html)
        if not pairs:
            raise RuntimeError("未在台铁 ODS 页面解析到时刻表下载链接")
        href, title = pairs[0]
        if href.startswith("/"):
            href = "https://ods.railway.gov.tw" + href
        data = opener.open(urllib.request.Request(href, headers={"User-Agent": "RailViz/1.0"}), timeout=30).read()
        TRA_SCHED_PATH.write_bytes(data)
        print(f"[下载] 台铁时刻表 {title.strip()} 完成（{len(data) / 1024 / 1024:.2f} MB）")

    # 3. 台铁官方车站坐标表
    if refresh or not TRA_STATIONS_PATH.exists():
        print("[下载] 获取台铁官方车站坐标表...")
        data = opener.open(
            urllib.request.Request(TRA_STATIONS_URL, headers={"User-Agent": "RailViz/1.0"}), timeout=20
        ).read()
        TRA_STATIONS_PATH.write_bytes(data)
        print(f"[下载] 台铁车站表完成（{len(data) / 1024:.1f} KB）")

    # 4. 台湾高铁官方当日全量时刻表（含南下/北上与区间车）
    download_thsr(opener, refresh=refresh)


def download_thsr(opener: urllib.request.OpenerDirector, refresh: bool = False) -> None:
    if not refresh and THSR_SCHED_PATH.exists():
        return
    print("[下载] 获取台湾高铁官方全量时刻表...")
    date_str = (datetime.date.today() + datetime.timedelta(days=1)).strftime("%Y/%m/%d")
    od_pairs = [
        ("NanGang", "ZuoYing"),
        ("ZuoYing", "NanGang"),
        ("NanGang", "TaiZhong"),
        ("TaiZhong", "NanGang"),
    ]
    by_no: dict[str, dict] = {}
    for idx, (s_st, e_st) in enumerate(od_pairs):
        if idx > 0:
            time.sleep(1.0)
        body = urllib.parse.urlencode(
            {
                "SearchType": "S",
                "Lang": "TW",
                "StartStation": s_st,
                "EndStation": e_st,
                "OutWardSearchDate": date_str,
                "OutWardSearchTime": "05:00",
                "ReturnSearchDate": date_str,
                "ReturnSearchTime": "05:00",
            }
        ).encode("utf-8")
        obj = None
        for attempt in range(3):
            try:
                req = urllib.request.Request(
                    THSR_SEARCH_URL,
                    data=body,
                    headers={
                        "User-Agent": "Mozilla/5.0",
                        "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
                    },
                )
                obj = json.loads(opener.open(req, timeout=35).read().decode("utf-8", "ignore"))
                break
            except Exception as exc:
                if attempt == 2:
                    print(f"[警告] 台湾高铁 {s_st}->{e_st} 拉取失败: {exc}")
                else:
                    time.sleep(2.0 * (attempt + 1))
        if not obj:
            continue
        items = obj.get("data", {}).get("DepartureTable", {}).get("TrainItem", []) or []
        for it in items:
            tno = str(it.get("TrainNumber") or "").strip()
            if tno and tno not in by_no:
                by_no[tno] = it
    if not by_no:
        raise RuntimeError("未能获取到任何台湾高铁车次")
    THSR_SCHED_PATH.write_text(json.dumps(list(by_no.values()), ensure_ascii=False), encoding="utf-8")
    print(f"[下载] 台湾高铁时刻表完成（{len(by_no)} 趟，{THSR_SCHED_PATH.stat().st_size / 1024:.1f} KB）")


class StationMatcher:
    """将 GTFS / TRA 停靠站精准映射到 rail_station 表，缺失站点自动补录。"""

    def __init__(self, conn: sqlite3.Connection) -> None:
        self.conn = conn
        self.by_norm: dict[str, list[dict]] = {}
        self.grid: dict[tuple[int, int], list[dict]] = {}
        self.coords_by_id: dict[int, tuple[float, float]] = {}
        self.new_stations: list[tuple] = []

        rows = conn.execute(
            """
            SELECT id, code, name, region_type, transport_mode, lon, lat, hub_level
            FROM rail_station
            """
        ).fetchall()
        for sid, code, name, reg, mode, lon, lat, hub_lvl in rows:
            rec = {
                "id": sid,
                "code": code or "",
                "name": name or "",
                "norm": norm_station_name(name or ""),
                "region": reg or "MAINLAND",
                "mode": mode or "RAIL",
                "lon": float(lon),
                "lat": float(lat),
                "hub": int(hub_lvl or 1),
                "is_seed": 0 if str(code or "").startswith("OSM_") else 1,
            }
            self._index(rec)

    def _index(self, rec: dict) -> None:
        self.coords_by_id[rec["id"]] = (rec["lon"], rec["lat"])
        if rec["norm"]:
            self.by_norm.setdefault(rec["norm"], []).append(rec)
        gx, gy = int(rec["lon"] / 0.05), int(rec["lat"] / 0.05)
        self.grid.setdefault((gx, gy), []).append(rec)

    @staticmethod
    def _mode_score(mode: str) -> int:
        if mode in ("HSR", "RAIL", "INTERCITY"):
            return 2
        return 0

    def match_or_create(
        self,
        raw_name: str,
        lon: float,
        lat: float,
        region: str,
        code_prefix: str,
        ext_code: str,
        rail_system: str,
    ) -> int:
        norm = norm_station_name(raw_name)
        allowed_regs = {region}
        if region == "MAINLAND":
            allowed_regs.update({"HK", "LA"})

        # 1. 优先按规范化站名 + 距离匹配（5 km 内）
        best = None
        best_rank = (-1, -1, -1, 1e9)
        for cand in self.by_norm.get(norm, []):
            if cand["region"] not in allowed_regs:
                continue
            dist = haversine_km(lon, lat, cand["lon"], cand["lat"]) if (lon and lat) else 0.0
            if lon and lat and dist > 6.0:
                continue
            rank = (self._mode_score(cand["mode"]), cand["is_seed"], cand["hub"], -dist)
            if best is None or rank > best_rank:
                best = cand
                best_rank = rank
        if best is not None:
            return best["id"]

        # 2. 次选：无坐标时按规范化站名直接匹配任意同区干线站
        if not lon or not lat:
            for cand in self.by_norm.get(norm, []):
                if cand["region"] in allowed_regs and self._mode_score(cand["mode"]) > 0:
                    return cand["id"]

        # 3. 空间邻近干线站（1.2 km 内）
        if lon and lat:
            gx, gy = int(lon / 0.05), int(lat / 0.05)
            near_best = None
            near_dist = 1.2
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1):
                    for cand in self.grid.get((gx + dx, gy + dy), ()):
                        if cand["region"] not in allowed_regs or self._mode_score(cand["mode"]) == 0:
                            continue
                        dist = haversine_km(lon, lat, cand["lon"], cand["lat"])
                        if dist < near_dist:
                            near_dist = dist
                            near_best = cand
            if near_best is not None:
                return near_best["id"]

        # 4. 未命中则补录新站（立即插入获取真实 id）
        display_name = raw_name.strip()
        if display_name and not display_name.endswith("站"):
            display_name += "站"
        st_code = f"{code_prefix}_{ext_code}"
        prov = "台湾" if region == "TW" else ("香港" if region == "HK" else ("老挝" if region == "LA" else "中国"))
        city = display_name[:-1] if display_name.endswith("站") else display_name
        cur = self.conn.execute(
            """
            INSERT OR IGNORE INTO rail_station
                (code, name, city, province, region_type, transport_mode, rail_system, lon, lat, is_hub, hub_level)
            VALUES (?, ?, ?, ?, ?, 'RAIL', ?, ?, ?, 0, 2)
            """,
            (st_code, display_name, city, prov, region, rail_system, round(lon, 6), round(lat, 6)),
        )
        sid = cur.lastrowid
        if not sid:
            row = self.conn.execute("SELECT id FROM rail_station WHERE code = ?", (st_code,)).fetchone()
            sid = row[0]
        rec = {
            "id": sid,
            "code": st_code,
            "name": display_name,
            "norm": norm,
            "region": region,
            "mode": "RAIL",
            "lon": float(lon),
            "lat": float(lat),
            "hub": 2,
            "is_seed": 0,
        }
        self._index(rec)
        return sid


def parse_hms_to_min(t_str: str) -> int:
    parts = (t_str or "00:00:00").strip().split(":")
    h = int(parts[0])
    m = int(parts[1]) if len(parts) > 1 else 0
    return h * 60 + m


def fmt_min_hm(total_min: int) -> str:
    day = total_min // 1440
    rem = total_min % 1440
    hm = f"{rem // 60:02d}:{rem % 60:02d}"
    return f"{hm}+{day}" if day > 0 else hm


def detect_cn_train_type(train_no: str) -> str:
    if not train_no:
        return "P"
    c = train_no[0].upper()
    # 2026-11-25 新版车次编排：高速/动车 X/G/T/K/D/C/S；普速 Z/N(原T)/V(原K及普快普慢)/Y(旅游)
    if c in ("X", "G", "D", "C", "S", "Z", "N", "V", "T", "K", "Y"):
        return c
    return "P"


def load_cn_gtfs_trains(matcher: StationMatcher) -> tuple[list[tuple], list[list[tuple]]]:
    stops_meta: dict[str, tuple[str, float, float, str]] = {}
    with (CN_GTFS_DIR / "stops.txt").open("r", encoding="utf-8-sig") as f:
        for row in csv.DictReader(f):
            sid = row["stop_id"].strip()
            sname = row["stop_name"].strip()
            try:
                lat = float(row["stop_lat"])
                lon = float(row["stop_lon"])
            except (TypeError, ValueError):
                lat, lon = 0.0, 0.0
            if 113.8 <= lon <= 114.45 and 22.14 <= lat <= 22.57:
                reg = "HK"
            elif 100.5 <= lon <= 103.5 and 17.5 <= lat <= 21.15:
                reg = "LA"
            else:
                reg = "MAINLAND"
            stops_meta[sid] = (sname, lon, lat, reg)

    trip_info: dict[str, tuple[str, str]] = {}
    seen_train_no: set[str] = set()
    with (CN_GTFS_DIR / "trips.txt").open("r", encoding="utf-8-sig") as f:
        for row in csv.DictReader(f):
            tno = (row.get("trip_short_name") or row.get("route_id") or "").strip().upper()
            tid = (row.get("trip_id") or "").strip()
            if not tno or not tid or tno in seen_train_no:
                continue
            seen_train_no.add(tno)
            trip_info[tid] = (tno, detect_cn_train_type(tno))

    trip_stops: dict[str, list[tuple[int, str, int, int]]] = {}
    with (CN_GTFS_DIR / "stop_times.txt").open("r", encoding="utf-8-sig") as f:
        for row in csv.DictReader(f):
            tid = row["trip_id"].strip()
            if tid not in trip_info:
                continue
            seq = int(row["stop_sequence"])
            st_id = row["stop_id"].strip()
            arr_m = parse_hms_to_min(row["arrival_time"])
            dep_m = parse_hms_to_min(row["departure_time"])
            trip_stops.setdefault(tid, []).append((seq, st_id, arr_m, dep_m))

    trains_out: list[tuple] = []
    stops_out: list[list[tuple]] = []

    for tid, (train_no, train_type) in trip_info.items():
        raw_stops = trip_stops.get(tid)
        if not raw_stops or len(raw_stops) < 2:
            continue
        raw_stops.sort(key=lambda x: x[0])

        resolved_stops: list[tuple] = []
        regions_seen: set[str] = set()
        cum_km = 0.0
        prev_coord: tuple[float, float] | None = None

        for idx, (_, ext_sid, arr_m, dep_m) in enumerate(raw_stops, start=1):
            meta = stops_meta.get(ext_sid)
            if not meta:
                continue
            sname, lon, lat, reg = meta
            regions_seen.add(reg)
            db_sid = matcher.match_or_create(sname, lon, lat, reg, "CR", ext_sid, "国铁")
            cur_coord = matcher.coords_by_id.get(db_sid, (lon, lat))
            if prev_coord is not None and cur_coord[0] and prev_coord[0]:
                cum_km += haversine_km(prev_coord[0], prev_coord[1], cur_coord[0], cur_coord[1]) * 1.15
            prev_coord = cur_coord
            stay = max(0, dep_m - arr_m) if 1 < idx < len(raw_stops) else 0
            resolved_stops.append((idx, db_sid, fmt_min_hm(arr_m), fmt_min_hm(dep_m), stay, round(cum_km, 1), arr_m, dep_m))

        if len(resolved_stops) < 2:
            continue

        origin_id = resolved_stops[0][1]
        dest_id = resolved_stops[-1][1]
        start_m = resolved_stops[0][7]
        end_m = resolved_stops[-1][6]
        total_dur = max(1, end_m - start_m)
        total_km = round(cum_km, 1)
        if "HK" in regions_seen:
            region_type = "HK"
        elif "LA" in regions_seen:
            region_type = "LA"
        else:
            region_type = "MAINLAND"

        trains_out.append((train_no, train_type, origin_id, dest_id, total_dur, total_km, region_type))
        stops_out.append([(s[0], s[1], s[2], s[3], s[4], s[5]) for s in resolved_stops])

    return trains_out, stops_out


def load_tra_trains(matcher: StationMatcher) -> tuple[list[tuple], list[list[tuple]]]:
    st_list = json.loads(TRA_STATIONS_PATH.read_text(encoding="utf-8-sig"))
    tra_st_meta: dict[str, tuple[str, float, float]] = {}
    for item in st_list:
        code = str(item.get("stationCode") or "").strip()
        name = str(item.get("stationName") or item.get("name") or "").strip()
        gps = str(item.get("gps") or "").strip().split()
        lat, lon = 0.0, 0.0
        if len(gps) == 2:
            try:
                lat, lon = float(gps[0]), float(gps[1])
            except ValueError:
                pass
        if code and name:
            tra_st_meta[code] = (name, lon, lat)

    sched = json.loads(TRA_SCHED_PATH.read_text(encoding="utf-8-sig"))
    tlist = sched.get("TrainInfos", []) if isinstance(sched, dict) else sched

    trains_out: list[tuple] = []
    stops_out: list[list[tuple]] = []
    seen_train_no: set[str] = set()

    for item in tlist:
        raw_no = str(item.get("Train") or "").strip()
        time_infos = item.get("TimeInfos") or []
        if not raw_no or len(time_infos) < 2:
            continue
        train_no = f"TRA-{raw_no}"
        if train_no in seen_train_no:
            continue
        seen_train_no.add(train_no)

        time_infos_sorted = sorted(time_infos, key=lambda x: int(x.get("Order") or 0))
        resolved_stops: list[tuple] = []
        cum_km = 0.0
        prev_coord: tuple[float, float] | None = None
        day_offset = 0
        prev_m = -1

        for idx, ti in enumerate(time_infos_sorted, start=1):
            st_code = str(ti.get("Station") or "").strip()
            meta = tra_st_meta.get(st_code)
            if not meta:
                continue
            sname, lon, lat = meta
            db_sid = matcher.match_or_create(sname, lon, lat, "TW", "TRA", st_code, "台铁")
            cur_coord = matcher.coords_by_id.get(db_sid, (lon, lat))
            if prev_coord is not None and cur_coord[0] and prev_coord[0]:
                cum_km += haversine_km(prev_coord[0], prev_coord[1], cur_coord[0], cur_coord[1]) * 1.15
            prev_coord = cur_coord

            arr_m = parse_hms_to_min(ti.get("ARRTime") or ti.get("DEPTime") or "00:00:00") + day_offset * 1440
            if prev_m >= 0 and arr_m + 60 < prev_m:
                day_offset += 1
                arr_m += 1440
            dep_m = parse_hms_to_min(ti.get("DEPTime") or ti.get("ARRTime") or "00:00:00") + day_offset * 1440
            if dep_m < arr_m:
                if arr_m - dep_m > 720:
                    day_offset += 1
                    dep_m += 1440
                else:
                    dep_m = arr_m
            prev_m = dep_m
            stay = max(0, dep_m - arr_m) if 1 < idx < len(time_infos_sorted) else 0
            resolved_stops.append((idx, db_sid, fmt_min_hm(arr_m), fmt_min_hm(dep_m), stay, round(cum_km, 1), arr_m, dep_m))

        if len(resolved_stops) < 2:
            continue

        origin_id = resolved_stops[0][1]
        dest_id = resolved_stops[-1][1]
        total_dur = max(1, resolved_stops[-1][6] - resolved_stops[0][7])
        total_km = round(cum_km, 1)
        trains_out.append((train_no, "TRA", origin_id, dest_id, total_dur, total_km, "TW"))
        stops_out.append([(s[0], s[1], s[2], s[3], s[4], s[5]) for s in resolved_stops])

    return trains_out, stops_out


def load_thsr_trains(matcher: StationMatcher) -> tuple[list[tuple], list[list[tuple]]]:
    if not THSR_SCHED_PATH.exists():
        return [], []
    items = json.loads(THSR_SCHED_PATH.read_text(encoding="utf-8-sig"))

    # 精确索引台湾高铁 12 座标准车站（优先种子 HSR 站，其次 OSM HSR 站）
    hsr_by_norm: dict[str, tuple[int, float, float]] = {}
    for sid, code, name, lon, lat in matcher.conn.execute(
        """
        SELECT id, code, name, lon, lat
        FROM rail_station
        WHERE region_type = 'TW' AND transport_mode = 'HSR'
        ORDER BY CASE WHEN code LIKE 'TW_HSR_%' THEN 0 ELSE 1 END, hub_level DESC, id ASC
        """
    ).fetchall():
        n = norm_station_name(name or "")
        if n and n not in hsr_by_norm:
            hsr_by_norm[n] = (sid, float(lon), float(lat))

    trains_out: list[tuple] = []
    stops_out: list[list[tuple]] = []

    for it in items:
        raw_no = str(it.get("TrainNumber") or "").strip()
        st_infos = [s for s in (it.get("StationInfo") or []) if s.get("Show") and s.get("DepartureTime")]
        if not raw_no or len(st_infos) < 2:
            continue

        train_no = f"THSR-{raw_no}"
        resolved_stops: list[tuple] = []
        cum_km = 0.0
        prev_coord: tuple[float, float] | None = None
        day_offset = 0
        prev_m = -1

        for idx, si in enumerate(st_infos, start=1):
            sname = str(si.get("StationName") or "").strip()
            norm = norm_station_name(sname)
            found = hsr_by_norm.get(norm)
            if not found:
                continue
            db_sid, lon, lat = found
            if prev_coord is not None:
                cum_km += haversine_km(prev_coord[0], prev_coord[1], lon, lat) * 1.08
            prev_coord = (lon, lat)

            dep_m = parse_hms_to_min(str(si.get("DepartureTime") or "00:00")) + day_offset * 1440
            if prev_m >= 0 and dep_m + 60 < prev_m:
                day_offset += 1
                dep_m += 1440
            arr_m = max(0, dep_m - 2) if 1 < idx < len(st_infos) else dep_m
            prev_m = dep_m
            stay = 2 if 1 < idx < len(st_infos) else 0
            resolved_stops.append((idx, db_sid, fmt_min_hm(arr_m), fmt_min_hm(dep_m), stay, round(cum_km, 1), arr_m, dep_m))

        if len(resolved_stops) < 2:
            continue

        origin_id = resolved_stops[0][1]
        dest_id = resolved_stops[-1][1]
        total_dur = max(1, resolved_stops[-1][6] - resolved_stops[0][7])
        trains_out.append((train_no, "THSR", origin_id, dest_id, total_dur, round(cum_km, 1), "TW"))
        stops_out.append([(s[0], s[1], s[2], s[3], s[4], s[5]) for s in resolved_stops])

    return trains_out, stops_out


def main() -> int:
    parser = argparse.ArgumentParser(description="拉取并导入全国国铁 + 台铁 + 台湾高铁全量车次与经停时刻表")
    parser.add_argument("--refresh", action="store_true", help="强制重新下载最新时刻表源文件")
    parser.add_argument("--thsr-only", action="store_true", help="仅增量更新台湾高铁（THSR）全量车次")
    args = parser.parse_args()

    if not DB_PATH.exists():
        print(f"[错误] 数据库不存在: {DB_PATH}")
        return 1

    conn = sqlite3.connect(DB_PATH)
    try:
        with conn:
            conn.execute("CREATE INDEX IF NOT EXISTS idx_train_no ON rail_train(train_no)")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_train_type ON rail_train(train_type)")

        if args.thsr_only:
            RAW_DIR.mkdir(parents=True, exist_ok=True)
            download_thsr(urllib.request.build_opener(), refresh=args.refresh)
            matcher = StationMatcher(conn)
            thsr_trains, thsr_stops = load_thsr_trains(matcher)
            with conn:
                conn.execute("DELETE FROM rail_train_stop WHERE train_id IN (SELECT id FROM rail_train WHERE train_type = 'THSR')")
                conn.execute("DELETE FROM rail_train WHERE train_type = 'THSR'")
                stop_batch: list[tuple] = []
                for t_row, s_list in zip(thsr_trains, thsr_stops):
                    cur = conn.execute(
                        """
                        INSERT OR IGNORE INTO rail_train
                            (train_no, train_type, origin_station_id, dest_station_id, total_duration_min, total_distance_km, region_type)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """,
                        t_row,
                    )
                    tid = cur.lastrowid
                    if not tid:
                        continue
                    for stop_seq, sid, arr_t, dep_t, stay_m, mile_km in s_list:
                        stop_batch.append((tid, sid, stop_seq, arr_t, dep_t, stay_m, mile_km))
                conn.executemany(
                    """
                    INSERT INTO rail_train_stop
                        (train_id, station_id, stop_seq, arrive_time, depart_time, stay_min, mileage_km)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    stop_batch,
                )
            print(f"[完成] 台湾高铁增量更新成功：{len(thsr_trains)} 趟车次，{len(stop_batch)} 条经停记录")
            return 0

        download_sources(refresh=args.refresh)

        matcher = StationMatcher(conn)
        print("[解析] 正在解析中国国铁 GTFS 时刻表...")
        cn_trains, cn_stops = load_cn_gtfs_trains(matcher)
        print(f"  -> 中国国铁解析完成：{len(cn_trains)} 趟车次，{sum(len(x) for x in cn_stops)} 条经停记录")

        print("[解析] 正在解析台铁官方 JSON 时刻表...")
        tra_trains, tra_stops = load_tra_trains(matcher)
        print(f"  -> 台铁解析完成：{len(tra_trains)} 趟车次，{sum(len(x) for x in tra_stops)} 条经停记录")

        print("[解析] 正在解析台湾高铁官方时刻表...")
        thsr_trains, thsr_stops = load_thsr_trains(matcher)
        print(f"  -> 台湾高铁解析完成：{len(thsr_trains)} 趟车次，{sum(len(x) for x in thsr_stops)} 条经停记录")

        all_trains = cn_trains + tra_trains + thsr_trains
        all_stops = cn_stops + tra_stops + thsr_stops

        with conn:
            conn.execute("DELETE FROM rail_train_stop")
            conn.execute("DELETE FROM rail_train")

            stop_batch: list[tuple] = []
            for t_row, s_list in zip(all_trains, all_stops):
                cur = conn.execute(
                    """
                    INSERT OR IGNORE INTO rail_train
                        (train_no, train_type, origin_station_id, dest_station_id, total_duration_min, total_distance_km, region_type)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    t_row,
                )
                train_id = cur.lastrowid
                if not train_id:
                    continue
                for stop_seq, sid, arr_t, dep_t, stay_m, mile_km in s_list:
                    stop_batch.append((train_id, sid, stop_seq, arr_t, dep_t, stay_m, mile_km))

            conn.executemany(
                """
                INSERT INTO rail_train_stop
                    (train_id, station_id, stop_seq, arrive_time, depart_time, stay_min, mileage_km)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                stop_batch,
            )

        t_total = conn.execute("SELECT COUNT(*) FROM rail_train").fetchone()[0]
        s_total = conn.execute("SELECT COUNT(*) FROM rail_train_stop").fetchone()[0]
        st_total = conn.execute("SELECT COUNT(*) FROM rail_station").fetchone()[0]
        by_type = conn.execute("SELECT train_type, COUNT(*) FROM rail_train GROUP BY train_type ORDER BY COUNT(*) DESC").fetchall()
        print(f"[完成] 入库成功：车次 {t_total} 趟、经停 {s_total} 条、车站总数 {st_total} 座")
        print(f"       车型分布：{by_type}")
        return 0
    finally:
        conn.close()


if __name__ == "__main__":
    raise SystemExit(main())
