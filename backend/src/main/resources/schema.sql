-- 1. 轨道交通站点表（涵盖国铁、城际、地铁、轻轨及港澳台站点）
CREATE TABLE IF NOT EXISTS rail_station (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    code VARCHAR(64) UNIQUE,
    name VARCHAR(128) NOT NULL,
    city VARCHAR(64) NOT NULL,
    province VARCHAR(64) NOT NULL,
    region_type VARCHAR(16) NOT NULL DEFAULT 'MAINLAND', -- MAINLAND / HK / MO / TW
    transport_mode VARCHAR(32) NOT NULL,                  -- HSR / RAIL / INTERCITY / SUBWAY / LIGHT_RAIL / FOREST_RAIL
    rail_system VARCHAR(128),                             -- 站点所属铁路/轨交系统名（如 淡海輕軌綠山線、乌来台车、国铁高铁）
    lon DOUBLE NOT NULL,
    lat DOUBLE NOT NULL,
    is_hub INTEGER NOT NULL DEFAULT 0,
    hub_level INTEGER NOT NULL DEFAULT 1,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_station_name ON rail_station(name);
CREATE INDEX IF NOT EXISTS idx_station_city ON rail_station(city);
CREATE INDEX IF NOT EXISTS idx_station_mode_region ON rail_station(transport_mode, region_type);

-- 2. 轨道交通线路表
CREATE TABLE IF NOT EXISTS rail_line (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    code VARCHAR(64) UNIQUE,
    name VARCHAR(128) NOT NULL,
    transport_mode VARCHAR(32) NOT NULL,                  -- HSR / RAIL / INTERCITY / SUBWAY / LIGHT_RAIL
    region_type VARCHAR(16) NOT NULL DEFAULT 'MAINLAND',  -- MAINLAND / HK / MO / TW
    city VARCHAR(64),
    color VARCHAR(16),
    total_length_km DOUBLE DEFAULT 0,
    geojson TEXT,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_line_mode ON rail_line(transport_mode);
CREATE INDEX IF NOT EXISTS idx_line_region ON rail_line(region_type);

-- 3. 路网运行边表（用于图论寻路、等时圈、枢纽拓扑与中断仿真）
CREATE TABLE IF NOT EXISTS rail_edge (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    line_id INTEGER NOT NULL,
    from_station_id INTEGER NOT NULL,
    to_station_id INTEGER NOT NULL,
    transport_mode VARCHAR(32) NOT NULL,
    distance_km DOUBLE NOT NULL DEFAULT 0,
    duration_min DOUBLE NOT NULL DEFAULT 0,
    bidirectional INTEGER NOT NULL DEFAULT 1,
    geojson TEXT,
    is_blocked INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY (line_id) REFERENCES rail_line(id),
    FOREIGN KEY (from_station_id) REFERENCES rail_station(id),
    FOREIGN KEY (to_station_id) REFERENCES rail_station(id)
);

CREATE INDEX IF NOT EXISTS idx_edge_from_to ON rail_edge(from_station_id, to_station_id);
CREATE INDEX IF NOT EXISTS idx_edge_line ON rail_edge(line_id);

-- 4. 跨制式枢纽换乘边表（如高铁站 <-> 地铁站/轻轨站接驳）
CREATE TABLE IF NOT EXISTS rail_transfer_edge (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    from_station_id INTEGER NOT NULL,
    to_station_id INTEGER NOT NULL,
    transfer_type VARCHAR(32) NOT NULL,                   -- SAME_STATION / CROSS_MODE / PORT_CONNECT
    walk_distance_m INTEGER NOT NULL DEFAULT 200,
    transfer_min DOUBLE NOT NULL DEFAULT 8,
    note VARCHAR(255),
    FOREIGN KEY (from_station_id) REFERENCES rail_station(id),
    FOREIGN KEY (to_station_id) REFERENCES rail_station(id)
);

CREATE INDEX IF NOT EXISTS idx_transfer_from_to ON rail_transfer_edge(from_station_id, to_station_id);

-- 5. 列车车次表
CREATE TABLE IF NOT EXISTS rail_train (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    train_no VARCHAR(32) NOT NULL UNIQUE,
    train_type VARCHAR(16) NOT NULL,                      -- G / D / C / Z / T / K / THSR / TRA
    origin_station_id INTEGER,
    dest_station_id INTEGER,
    total_duration_min INTEGER DEFAULT 0,
    total_distance_km DOUBLE DEFAULT 0,
    region_type VARCHAR(16) NOT NULL DEFAULT 'MAINLAND',
    FOREIGN KEY (origin_station_id) REFERENCES rail_station(id),
    FOREIGN KEY (dest_station_id) REFERENCES rail_station(id)
);

CREATE INDEX IF NOT EXISTS idx_train_no ON rail_train(train_no);

-- 6. 车次经停时刻表
CREATE TABLE IF NOT EXISTS rail_train_stop (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    train_id INTEGER NOT NULL,
    station_id INTEGER NOT NULL,
    stop_seq INTEGER NOT NULL,
    arrive_time VARCHAR(16),
    depart_time VARCHAR(16),
    stay_min INTEGER DEFAULT 0,
    mileage_km DOUBLE DEFAULT 0,
    FOREIGN KEY (train_id) REFERENCES rail_train(id),
    FOREIGN KEY (station_id) REFERENCES rail_station(id)
);

CREATE INDEX IF NOT EXISTS idx_stop_train_seq ON rail_train_stop(train_id, stop_seq);
CREATE INDEX IF NOT EXISTS idx_stop_station ON rail_train_stop(station_id);
CREATE INDEX IF NOT EXISTS idx_train_no ON rail_train(train_no);
CREATE INDEX IF NOT EXISTS idx_train_type ON rail_train(train_type);


-- 7. 全量 OSM 高精度轨道段表（支持 BBox 视口按需查询）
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
);

CREATE INDEX IF NOT EXISTS idx_osm_seg_bbox ON osm_rail_segment(min_lon, max_lon, min_lat, max_lat);
CREATE INDEX IF NOT EXISTS idx_osm_seg_region_mode ON osm_rail_segment(region, mode);


-- 8. 车次相邻站间真实轨道路径缓存表（离线基于 OSM 轨道 A* 预计算）
CREATE TABLE IF NOT EXISTS rail_stop_pair_route (
    from_station_id INTEGER NOT NULL,
    to_station_id INTEGER NOT NULL,
    route_kind VARCHAR(8) NOT NULL,
    coords_json TEXT NOT NULL,
    PRIMARY KEY (from_station_id, to_station_id, route_kind)
);
