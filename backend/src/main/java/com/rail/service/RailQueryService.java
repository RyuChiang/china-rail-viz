package com.rail.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * 路网矢量数据、车次经停时刻与站点反查服务
 */
@Service
public class RailQueryService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public RailQueryService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 获取全网线路、站点与跨制式换乘边
     */
    public Map<String, Object> getNetworkData() {
        List<Map<String, Object>> lines = jdbcTemplate.queryForList("""
                SELECT id, code, name,
                       transport_mode AS transportMode,
                       region_type AS regionType,
                       city, color,
                       total_length_km AS totalLengthKm,
                       geojson
                FROM rail_line
                WHERE status = 'ACTIVE'
                ORDER BY id ASC
                """);

        List<Map<String, Object>> stations = jdbcTemplate.queryForList("""
                SELECT id, code, name, city, province,
                       region_type AS regionType,
                       transport_mode AS transportMode,
                       rail_system AS railSystem,
                       lon, lat,
                       is_hub AS isHub,
                       hub_level AS hubLevel
                FROM rail_station
                ORDER BY hub_level DESC, id ASC
                """);

        List<Map<String, Object>> transferEdges = jdbcTemplate.queryForList("""
                SELECT te.id,
                       te.from_station_id AS fromStationId,
                       te.to_station_id AS toStationId,
                       sf.name AS fromName,
                       sf.lon AS fromLon,
                       sf.lat AS fromLat,
                       st.name AS toName,
                       st.lon AS toLon,
                       st.lat AS toLat,
                       te.transfer_type AS transferType,
                       te.walk_distance_m AS walkDistanceM,
                       te.transfer_min AS transferMin,
                       te.note
                FROM rail_transfer_edge te
                JOIN rail_station sf ON te.from_station_id = sf.id
                JOIN rail_station st ON te.to_station_id = st.id
                ORDER BY te.id ASC
                """);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("lines", lines);
        result.put("stations", stations);
        result.put("transferEdges", transferEdges);
        return result;
    }

    /**
     * 按车次号、起终点或经停站关键词检索车次
     */
    public List<Map<String, Object>> searchTrains(String keyword, String trainType, String regionType) {
        StringBuilder sql = new StringBuilder("""
                SELECT t.id,
                       t.train_no AS trainNo,
                       t.train_type AS trainType,
                       t.total_duration_min AS totalDurationMin,
                       t.total_distance_km AS totalDistanceKm,
                       t.region_type AS regionType,
                       so.id AS originStationId,
                       so.name AS originStationName,
                       so.city AS originCity,
                       sd.id AS destStationId,
                       sd.name AS destStationName,
                       sd.city AS destCity
                FROM rail_train t
                LEFT JOIN rail_station so ON t.origin_station_id = so.id
                LEFT JOIN rail_station sd ON t.dest_station_id = sd.id
                WHERE 1=1
                """);

        List<Object> params = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim() + "%";
            sql.append("""
                     AND (
                         UPPER(t.train_no) LIKE UPPER(?)
                         OR so.name LIKE ?
                         OR so.city LIKE ?
                         OR sd.name LIKE ?
                         OR sd.city LIKE ?
                         OR EXISTS (
                             SELECT 1 FROM rail_train_stop ts
                             JOIN rail_station s ON ts.station_id = s.id
                             WHERE ts.train_id = t.id
                               AND (s.name LIKE ? OR s.city LIKE ?)
                         )
                     )
                    """);
            for (int i = 0; i < 7; i++) {
                params.add(like);
            }
        }
        if (trainType != null && !trainType.isBlank()) {
            sql.append(" AND t.train_type = ?");
            params.add(trainType.trim());
        }
        if (regionType != null && !regionType.isBlank()) {
            sql.append(" AND t.region_type = ?");
            params.add(regionType.trim());
        }
        sql.append(" ORDER BY t.id ASC");

        return jdbcTemplate.queryForList(sql.toString(), params.toArray());
    }

    /**
     * 查询车次详情与完整经停时刻表
     */
    public Map<String, Object> getTrainDetail(String trainNo) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList("""
                SELECT t.id,
                       t.train_no AS trainNo,
                       t.train_type AS trainType,
                       t.total_duration_min AS totalDurationMin,
                       t.total_distance_km AS totalDistanceKm,
                       t.region_type AS regionType,
                       so.id AS originStationId,
                       so.name AS originStationName,
                       so.city AS originCity,
                       sd.id AS destStationId,
                       sd.name AS destStationName,
                       sd.city AS destCity
                FROM rail_train t
                LEFT JOIN rail_station so ON t.origin_station_id = so.id
                LEFT JOIN rail_station sd ON t.dest_station_id = sd.id
                WHERE UPPER(t.train_no) = UPPER(?)
                """, trainNo.trim());

        if (list.isEmpty()) {
            return null;
        }
        Map<String, Object> train = new LinkedHashMap<>(list.get(0));
        Long trainId = ((Number) train.get("id")).longValue();

        List<Map<String, Object>> stops = jdbcTemplate.queryForList("""
                SELECT ts.stop_seq AS stopSeq,
                       s.id AS stationId,
                       s.code AS stationCode,
                       s.name AS stationName,
                       s.city,
                       s.province,
                       s.region_type AS regionType,
                       s.transport_mode AS transportMode,
                       s.lon,
                       s.lat,
                       ts.arrive_time AS arriveTime,
                       ts.depart_time AS departTime,
                       ts.stay_min AS stayMin,
                       ts.mileage_km AS mileageKm
                FROM rail_train_stop ts
                JOIN rail_station s ON ts.station_id = s.id
                WHERE ts.train_id = ?
                ORDER BY ts.stop_seq ASC
                """, trainId);

        train.put("stops", stops);
        train.put("routeCoords", buildTrainRouteCoords(stops));
        return train;
    }

    private List<double[]> buildTrainRouteCoords(List<Map<String, Object>> stops) {
        if (stops.size() < 2) {
            return List.of();
        }
        List<Map<String, Object>> edges = jdbcTemplate.queryForList("""
                SELECT from_station_id AS fromId,
                       to_station_id AS toId,
                       duration_min AS durationMin,
                       bidirectional,
                       geojson
                FROM rail_edge
                WHERE is_blocked = 0
                """);

        Map<Long, List<EdgeSeg>> adj = new HashMap<>();
        for (Map<String, Object> e : edges) {
            long u = ((Number) e.get("fromId")).longValue();
            long v = ((Number) e.get("toId")).longValue();
            double dur = ((Number) e.get("durationMin")).doubleValue();
            boolean bidir = ((Number) e.get("bidirectional")).intValue() == 1;
            List<double[]> coords = parseLineCoords((String) e.get("geojson"));
            adj.computeIfAbsent(u, k -> new ArrayList<>()).add(new EdgeSeg(v, dur, coords));
            if (bidir) {
                List<double[]> rev = new ArrayList<>(coords);
                Collections.reverse(rev);
                adj.computeIfAbsent(v, k -> new ArrayList<>()).add(new EdgeSeg(u, dur, rev));
            }
        }

        List<double[]> route = new ArrayList<>();
        for (int i = 0; i < stops.size() - 1; i++) {
            long src = ((Number) stops.get(i).get("stationId")).longValue();
            long dst = ((Number) stops.get(i + 1).get("stationId")).longValue();
            List<double[]> segCoords = shortestEdgeCoords(adj, src, dst);
            if (segCoords.isEmpty()) {
                double lon1 = ((Number) stops.get(i).get("lon")).doubleValue();
                double lat1 = ((Number) stops.get(i).get("lat")).doubleValue();
                double lon2 = ((Number) stops.get(i + 1).get("lon")).doubleValue();
                double lat2 = ((Number) stops.get(i + 1).get("lat")).doubleValue();
                segCoords = List.of(new double[]{lon1, lat1}, new double[]{lon2, lat2});
            }
            for (int k = 0; k < segCoords.size(); k++) {
                if (k == 0 && !route.isEmpty()) {
                    continue;
                }
                route.add(segCoords.get(k));
            }
        }
        return route;
    }

    private List<double[]> shortestEdgeCoords(Map<Long, List<EdgeSeg>> adj, long src, long dst) {
        Map<Long, Double> dist = new HashMap<>();
        Map<Long, Long> prevNode = new HashMap<>();
        Map<Long, EdgeSeg> prevEdge = new HashMap<>();
        PriorityQueue<long[]> pq = new PriorityQueue<>(Comparator.comparingDouble(a -> Double.longBitsToDouble(a[1])));

        dist.put(src, 0.0);
        pq.add(new long[]{src, Double.doubleToLongBits(0.0)});

        while (!pq.isEmpty()) {
            long[] top = pq.poll();
            long u = top[0];
            double d = Double.longBitsToDouble(top[1]);
            if (u == dst) {
                break;
            }
            if (d > dist.getOrDefault(u, Double.MAX_VALUE)) {
                continue;
            }
            for (EdgeSeg seg : adj.getOrDefault(u, List.of())) {
                double nd = d + seg.durationMin;
                if (nd < dist.getOrDefault(seg.toId, Double.MAX_VALUE)) {
                    dist.put(seg.toId, nd);
                    prevNode.put(seg.toId, u);
                    prevEdge.put(seg.toId, seg);
                    pq.add(new long[]{seg.toId, Double.doubleToLongBits(nd)});
                }
            }
        }

        if (!prevEdge.containsKey(dst)) {
            return List.of();
        }
        List<EdgeSeg> pathEdges = new ArrayList<>();
        long cur = dst;
        while (cur != src) {
            EdgeSeg seg = prevEdge.get(cur);
            pathEdges.add(seg);
            cur = prevNode.get(cur);
        }
        Collections.reverse(pathEdges);

        List<double[]> coords = new ArrayList<>();
        for (EdgeSeg seg : pathEdges) {
            for (int i = 0; i < seg.coords.size(); i++) {
                if (i == 0 && !coords.isEmpty()) {
                    continue;
                }
                coords.add(seg.coords.get(i));
            }
        }
        return coords;
    }

    private List<double[]> parseLineCoords(String geojson) {
        if (geojson == null || geojson.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(geojson);
            JsonNode arr = root.get("coordinates");
            if (arr == null || !arr.isArray()) {
                return List.of();
            }
            List<double[]> pts = new ArrayList<>(arr.size());
            for (JsonNode pt : arr) {
                if (pt.isArray() && pt.size() >= 2) {
                    pts.add(new double[]{pt.get(0).asDouble(), pt.get(1).asDouble()});
                }
            }
            return pts;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private record EdgeSeg(long toId, double durationMin, List<double[]> coords) {}

    /**
     * 按站名、城市、制式或区域检索站点
     */
    public List<Map<String, Object>> searchStations(String keyword, String transportMode, String regionType) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, code, name, city, province,
                       region_type AS regionType,
                       transport_mode AS transportMode,
                       rail_system AS railSystem,
                       lon, lat,
                       is_hub AS isHub,
                       hub_level AS hubLevel
                FROM rail_station
                WHERE 1=1
                """);

        List<Object> params = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim() + "%";
            sql.append(" AND (name LIKE ? OR city LIKE ? OR province LIKE ? OR UPPER(code) LIKE UPPER(?))");
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }
        if (transportMode != null && !transportMode.isBlank()) {
            sql.append(" AND transport_mode = ?");
            params.add(transportMode.trim());
        }
        if (regionType != null && !regionType.isBlank()) {
            sql.append(" AND region_type = ?");
            params.add(regionType.trim());
        }
        sql.append(" ORDER BY hub_level DESC, is_hub DESC, id ASC LIMIT 100");

        return jdbcTemplate.queryForList(sql.toString(), params.toArray());
    }

    /**
     * 查询站点详情、所属线路、跨制式换乘接驳以及经停车次
     */
    public Map<String, Object> getStationDetail(long stationId) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList("""
                SELECT id, code, name, city, province,
                       region_type AS regionType,
                       transport_mode AS transportMode,
                       rail_system AS railSystem,
                       lon, lat,
                       is_hub AS isHub,
                       hub_level AS hubLevel
                FROM rail_station
                WHERE id = ?
                """, stationId);

        if (list.isEmpty()) {
            return null;
        }
        Map<String, Object> station = new LinkedHashMap<>(list.get(0));

        List<Map<String, Object>> lines = jdbcTemplate.queryForList("""
                SELECT DISTINCT l.id, l.code, l.name,
                       l.transport_mode AS transportMode,
                       l.region_type AS regionType,
                       l.city, l.color,
                       l.total_length_km AS totalLengthKm
                FROM rail_edge e
                JOIN rail_line l ON e.line_id = l.id
                WHERE e.from_station_id = ? OR e.to_station_id = ?
                ORDER BY l.id ASC
                """, stationId, stationId);

        List<Map<String, Object>> transfers = jdbcTemplate.queryForList("""
                SELECT te.id,
                       CASE WHEN te.from_station_id = ? THEN st.id ELSE sf.id END AS targetStationId,
                       CASE WHEN te.from_station_id = ? THEN st.name ELSE sf.name END AS targetStationName,
                       CASE WHEN te.from_station_id = ? THEN st.city ELSE sf.city END AS targetCity,
                       CASE WHEN te.from_station_id = ? THEN st.transport_mode ELSE sf.transport_mode END AS targetMode,
                       CASE WHEN te.from_station_id = ? THEN st.lon ELSE sf.lon END AS targetLon,
                       CASE WHEN te.from_station_id = ? THEN st.lat ELSE sf.lat END AS targetLat,
                       te.transfer_type AS transferType,
                       te.walk_distance_m AS walkDistanceM,
                       te.transfer_min AS transferMin,
                       te.note
                FROM rail_transfer_edge te
                JOIN rail_station sf ON te.from_station_id = sf.id
                JOIN rail_station st ON te.to_station_id = st.id
                WHERE te.from_station_id = ? OR te.to_station_id = ?
                ORDER BY te.transfer_min ASC
                """, stationId, stationId, stationId, stationId, stationId, stationId, stationId, stationId);

        List<Map<String, Object>> trains = jdbcTemplate.queryForList("""
                SELECT t.id,
                       t.train_no AS trainNo,
                       t.train_type AS trainType,
                       t.region_type AS regionType,
                       so.name AS originStationName,
                       sd.name AS destStationName,
                       ts.stop_seq AS stopSeq,
                       ts.arrive_time AS arriveTime,
                       ts.depart_time AS departTime,
                       ts.stay_min AS stayMin
                FROM rail_train_stop ts
                JOIN rail_train t ON ts.train_id = t.id
                LEFT JOIN rail_station so ON t.origin_station_id = so.id
                LEFT JOIN rail_station sd ON t.dest_station_id = sd.id
                WHERE ts.station_id = ?
                ORDER BY ts.depart_time ASC, t.train_no ASC
                """, stationId);

        station.put("lines", lines);
        station.put("transfers", transfers);
        station.put("trains", trains);
        return station;
    }

    /**
     * 按空间包围盒（BBox）查询当前视口内的高精度 OSM 轨道，直接拼接为 GeoJSON FeatureCollection
     */
    public String queryOsmSegmentsInBbox(
            double minLon, double minLat, double maxLon, double maxLat, boolean includeUrban, int limit) {
        try {
            String modeFilter = includeUrban ? "" : "AND mode NOT IN ('SUBWAY', 'LIGHT_RAIL')";
            String sql = """
                    SELECT name, fclass, mode, region,
                           COALESCE(is_bridge, 0) AS isBridge,
                           COALESCE(is_tunnel, 0) AS isTunnel,
                           coords_json AS coordsJson
                    FROM osm_rail_segment
                    WHERE max_lon >= ? AND min_lon <= ?
                      AND max_lat >= ? AND min_lat <= ?
                      %s
                    ORDER BY CASE WHEN name IS NOT NULL AND TRIM(name) != '' THEN 0 ELSE 1 END,
                             length_km DESC
                    LIMIT ?
                    """.formatted(modeFilter);
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    sql, minLon, maxLon, minLat, maxLat, limit);

            StringBuilder sb = new StringBuilder(Math.max(256, rows.size() * 190));
            sb.append("{\"type\":\"FeatureCollection\",\"features\":[");
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> row = rows.get(i);
                if (i > 0) {
                    sb.append(',');
                }
                String name = escapeJson((String) row.get("name"));
                String fclass = escapeJson((String) row.get("fclass"));
                String mode = escapeJson((String) row.get("mode"));
                String region = escapeJson((String) row.get("region"));
                int isBridge = ((Number) row.get("isBridge")).intValue();
                int isTunnel = ((Number) row.get("isTunnel")).intValue();
                String coordsJson = (String) row.get("coordsJson");
                if (coordsJson == null || coordsJson.isBlank()) {
                    coordsJson = "[]";
                }
                sb.append("{\"type\":\"Feature\",\"properties\":{\"name\":\"").append(name)
                  .append("\",\"fclass\":\"").append(fclass)
                  .append("\",\"mode\":\"").append(mode)
                  .append("\",\"region\":\"").append(region).append('"');
                if (isBridge == 1) {
                    sb.append(",\"b\":1");
                }
                if (isTunnel == 1) {
                    sb.append(",\"t\":1");
                }
                sb.append("},\"geometry\":{\"type\":\"LineString\",\"coordinates\":")
                  .append(coordsJson).append("}}");
            }
            sb.append("]}");
            return sb.toString();
        } catch (Exception ignored) {
            return "{\"type\":\"FeatureCollection\",\"features\":[]}";
        }
    }

    private String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\r", "")
                .replace("\n", "");
    }
}
