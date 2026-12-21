package com.rail.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 路网统计看板数据聚合与基础数据导出服务
 */
@Service
public class DashboardStatsService {

    private final JdbcTemplate jdbcTemplate;
    private volatile Map<String, Object> dashboardCache;

    public DashboardStatsService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Map<String, Object> getDashboardStats(boolean refresh) {
        if (!refresh && dashboardCache != null) {
            return dashboardCache;
        }
        Map<String, Object> data = new LinkedHashMap<>();

        // 1. 最繁忙车站 Top15（按经停车次数）
        List<Map<String, Object>> busyStations = jdbcTemplate.queryForList("""
                SELECT s.id AS stationId, s.name, s.city, s.region_type AS regionType,
                       COUNT(DISTINCT ts.train_id) AS trainCount
                FROM rail_train_stop ts
                JOIN rail_station s ON ts.station_id = s.id
                GROUP BY s.id
                ORDER BY trainCount DESC
                LIMIT 15
                """);
        data.put("busyStations", busyStations);

        // 2. 车型结构分布
        List<Map<String, Object>> trainTypes = jdbcTemplate.queryForList("""
                SELECT train_type AS trainType, COUNT(*) AS cnt
                FROM rail_train
                GROUP BY train_type
                ORDER BY cnt DESC
                """);
        data.put("trainTypes", trainTypes);

        // 3. 各区域站点分布
        List<Map<String, Object>> regionStations = jdbcTemplate.queryForList("""
                SELECT region_type AS regionType, COUNT(*) AS stationCount
                FROM rail_station
                GROUP BY region_type
                ORDER BY stationCount DESC
                """);
        data.put("regionStations", regionStations);

        // 4. OSM 各制式轨道里程与桥隧里程统计
        List<Map<String, Object>> modeLengths = jdbcTemplate.queryForList("""
                SELECT mode,
                       ROUND(SUM(length_km), 1) AS totalKm,
                       ROUND(SUM(CASE WHEN is_bridge = 1 THEN length_km ELSE 0 END), 1) AS bridgeKm,
                       ROUND(SUM(CASE WHEN is_tunnel = 1 THEN length_km ELSE 0 END), 1) AS tunnelKm,
                       COUNT(*) AS segmentCount
                FROM osm_rail_segment
                GROUP BY mode
                ORDER BY totalKm DESC
                """);
        data.put("modeLengths", modeLengths);

        // 5. 各区域轨道里程与桥隧统计
        List<Map<String, Object>> regionLengths = jdbcTemplate.queryForList("""
                SELECT region,
                       ROUND(SUM(length_km), 1) AS totalKm,
                       ROUND(SUM(CASE WHEN is_bridge = 1 THEN length_km ELSE 0 END), 1) AS bridgeKm,
                       ROUND(SUM(CASE WHEN is_tunnel = 1 THEN length_km ELSE 0 END), 1) AS tunnelKm
                FROM osm_rail_segment
                GROUP BY region
                ORDER BY totalKm DESC
                """);
        data.put("regionLengths", regionLengths);

        dashboardCache = data;
        return data;
    }

    /**
     * 按区域导出站点 CSV（UTF-8 with BOM，Excel 打开无乱码）
     */
    public String exportStationsCsv(String regionType) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, code, name, city, province, region_type, transport_mode, rail_system, lon, lat
                FROM rail_station
                WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        if (regionType != null && !regionType.isBlank()) {
            sql.append(" AND region_type = ?");
            params.add(regionType.trim().toUpperCase());
        }
        sql.append(" ORDER BY region_type, province, city, id");

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql.toString(), params.toArray());
        StringBuilder sb = new StringBuilder("\uFEFF");
        sb.append("ID,编码,站名,城市,省份,区域,制式,所属系统,经度,纬度\n");
        for (Map<String, Object> r : rows) {
            sb.append(csvCell(r.get("id"))).append(',')
              .append(csvCell(r.get("code"))).append(',')
              .append(csvCell(r.get("name"))).append(',')
              .append(csvCell(r.get("city"))).append(',')
              .append(csvCell(r.get("province"))).append(',')
              .append(csvCell(r.get("region_type"))).append(',')
              .append(csvCell(r.get("transport_mode"))).append(',')
              .append(csvCell(r.get("rail_system"))).append(',')
              .append(csvCell(r.get("lon"))).append(',')
              .append(csvCell(r.get("lat"))).append('\n');
        }
        return sb.toString();
    }

    private static String csvCell(Object val) {
        if (val == null) return "";
        String s = val.toString().replace("\"", "\"\"");
        if (s.contains(",") || s.contains("\n") || s.contains("\"")) {
            return "\"" + s + "\"";
        }
        return s;
    }
}
