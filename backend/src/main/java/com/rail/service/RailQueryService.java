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
     * 按车次号、起终点或经停站关键词检索车次（返回当前筛选条件下的真实总数 + 前 100 条明细）
     */
    public Map<String, Object> searchTrains(String keyword, String trainType, String regionType) {
        StringBuilder where = new StringBuilder("""
                FROM rail_train t
                LEFT JOIN rail_station so ON t.origin_station_id = so.id
                LEFT JOIN rail_station sd ON t.dest_station_id = sd.id
                WHERE 1=1
                """);

        List<Object> params = new ArrayList<>();
        String kwTrim = keyword == null ? "" : keyword.trim();
        if (!kwTrim.isEmpty()) {
            String like = "%" + kwTrim + "%";
            where.append("""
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
            String[] parts = trainType.split(",");
            List<String> types = new ArrayList<>();
            for (String p : parts) {
                String trimmed = p.trim();
                if (!trimmed.isEmpty()) {
                    types.add(trimmed);
                }
            }
            if (types.size() == 1) {
                where.append(" AND t.train_type = ?");
                params.add(types.get(0));
            } else if (types.size() > 1) {
                where.append(" AND t.train_type IN (");
                for (int i = 0; i < types.size(); i++) {
                    if (i > 0) where.append(',');
                    where.append('?');
                    params.add(types.get(i));
                }
                where.append(')');
            }
        }
        if (regionType != null && !regionType.isBlank()) {
            where.append(" AND t.region_type = ?");
            params.add(regionType.trim());
        }

        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) " + where, Long.class, params.toArray());

        StringBuilder listSql = new StringBuilder("""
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
                """).append(where);

        List<Object> listParams = new ArrayList<>(params);
        if (!kwTrim.isEmpty()) {
            listSql.append("""
                     ORDER BY CASE
                         WHEN UPPER(t.train_no) = UPPER(?) THEN 0
                         WHEN UPPER(t.train_no) LIKE UPPER(?) THEN 1
                         ELSE 2
                     END, t.total_distance_km DESC, t.train_no ASC
                     LIMIT 100
                    """);
            listParams.add(kwTrim);
            listParams.add(kwTrim + "%");
        } else {
            listSql.append(" ORDER BY t.total_distance_km DESC, t.id ASC LIMIT 100");
        }

        List<Map<String, Object>> items = jdbcTemplate.queryForList(listSql.toString(), listParams.toArray());
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("total", total == null ? items.size() : total);
        res.put("items", items);
        return res;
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
        train.put("routeCoords", buildTrainRouteCoords(stops, (String) train.get("trainType")));
        return train;
    }

    private List<double[]> buildTrainRouteCoords(List<Map<String, Object>> stops, String trainType) {
        if (stops.size() < 2) {
            return List.of();
        }
        List<Long> stationIds = new ArrayList<>(stops.size());
        Map<Long, double[]> stationCoords = new HashMap<>(stops.size() * 2);
        for (Map<String, Object> stop : stops) {
            long id = ((Number) stop.get("stationId")).longValue();
            double lon = ((Number) stop.get("lon")).doubleValue();
            double lat = ((Number) stop.get("lat")).doubleValue();
            stationIds.add(id);
            stationCoords.put(id, new double[]{lon, lat});
        }
        return buildRouteCoordsByStationIds(stationIds, stationCoords, trainType);
    }

    /**
     * 根据有序经停站 ID 列表拼接真实贴轨折线坐标（优先 rail_stop_pair_route 缓存，其次 seed edge，最后直线兜底）
     */
    public List<double[]> buildRouteCoordsByStationIds(
            List<Long> stationIds,
            Map<Long, double[]> stationCoords,
            String trainType) {
        if (stationIds == null || stationIds.size() < 2) {
            return List.of();
        }
        String preferKind = ("G".equalsIgnoreCase(trainType)
                || "D".equalsIgnoreCase(trainType)
                || "C".equalsIgnoreCase(trainType)
                || "S".equalsIgnoreCase(trainType)
                || "X".equalsIgnoreCase(trainType)
                || "THSR".equalsIgnoreCase(trainType)) ? "HSR" : "RAIL";
        String altKind = "HSR".equals(preferKind) ? "RAIL" : "HSR";

        // 1. 优先查询预计算的 OSM 真实站间轨道表（毫秒级）
        Map<String, List<double[]>> cachedPairs = loadCachedPairRoutesByIds(stationIds);
        boolean needEdgeFallback = false;
        for (int i = 0; i < stationIds.size() - 1; i++) {
            long src = stationIds.get(i);
            long dst = stationIds.get(i + 1);
            long a = Math.min(src, dst);
            long b = Math.max(src, dst);
            if (!cachedPairs.containsKey(a + "_" + b + "_" + preferKind)
                    && !cachedPairs.containsKey(a + "_" + b + "_" + altKind)) {
                needEdgeFallback = true;
                break;
            }
        }

        Map<Long, List<EdgeSeg>> adj = needEdgeFallback ? loadSeedEdgeGraph() : Map.of();

        List<double[]> route = new ArrayList<>();
        for (int i = 0; i < stationIds.size() - 1; i++) {
            long src = stationIds.get(i);
            long dst = stationIds.get(i + 1);
            long a = Math.min(src, dst);
            long b = Math.max(src, dst);

            List<double[]> segCoords = cachedPairs.get(a + "_" + b + "_" + preferKind);
            if (segCoords == null) {
                segCoords = cachedPairs.get(a + "_" + b + "_" + altKind);
            }
            if (segCoords != null && segCoords.size() >= 2) {
                if (src > dst) {
                    List<double[]> rev = new ArrayList<>(segCoords);
                    Collections.reverse(rev);
                    segCoords = rev;
                }
            } else {
                segCoords = adj.isEmpty() ? List.of() : shortestEdgeCoords(adj, src, dst);
                if (segCoords.isEmpty()) {
                    double[] p1 = stationCoords.get(src);
                    double[] p2 = stationCoords.get(dst);
                    if (p1 != null && p2 != null) {
                        segCoords = List.of(new double[]{p1[0], p1[1]}, new double[]{p2[0], p2[1]});
                    }
                }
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

    private Map<String, List<double[]>> loadCachedPairRoutesByIds(List<Long> stationIds) {
        Map<String, List<double[]>> map = new HashMap<>();
        try {
            StringBuilder where = new StringBuilder();
            List<Object> params = new ArrayList<>();
            for (int i = 0; i < stationIds.size() - 1; i++) {
                long src = stationIds.get(i);
                long dst = stationIds.get(i + 1);
                if (i > 0) {
                    where.append(" OR ");
                }
                where.append("(from_station_id = ? AND to_station_id = ?)");
                params.add(Math.min(src, dst));
                params.add(Math.max(src, dst));
            }
            String sql = "SELECT from_station_id AS fromId, to_station_id AS toId, route_kind AS kind, coords_json AS coordsJson "
                    + "FROM rail_stop_pair_route WHERE " + where;
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, params.toArray());
            for (Map<String, Object> r : rows) {
                long a = ((Number) r.get("fromId")).longValue();
                long b = ((Number) r.get("toId")).longValue();
                String kind = (String) r.get("kind");
                List<double[]> pts = parseCoordsArray((String) r.get("coordsJson"));
                if (pts.size() >= 2) {
                    map.put(a + "_" + b + "_" + kind, pts);
                }
            }
        } catch (Exception ignored) {
            // 尚未预计算该表时平滑降级
        }
        return map;
    }

    private Map<Long, List<EdgeSeg>> loadSeedEdgeGraph() {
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
        return adj;
    }

    private List<double[]> parseCoordsArray(String coordsJson) {
        if (coordsJson == null || coordsJson.isBlank()) {
            return List.of();
        }
        try {
            JsonNode arr = objectMapper.readTree(coordsJson);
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
     * 按站名、城市、制式或区域检索站点（返回当前筛选条件下的真实总数 + 前 100 条明细）
     */
    public Map<String, Object> searchStations(String keyword, String transportMode, String regionType) {
        StringBuilder where = new StringBuilder("FROM rail_station WHERE 1=1");

        List<Object> params = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim() + "%";
            where.append(" AND (name LIKE ? OR city LIKE ? OR province LIKE ? OR UPPER(code) LIKE UPPER(?))");
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }
        if (transportMode != null && !transportMode.isBlank()) {
            where.append(" AND transport_mode = ?");
            params.add(transportMode.trim());
        }
        if (regionType != null && !regionType.isBlank()) {
            where.append(" AND region_type = ?");
            params.add(regionType.trim());
        }

        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) " + where, Long.class, params.toArray());
        String listSql = """
                SELECT id, code, name, city, province,
                       region_type AS regionType,
                       transport_mode AS transportMode,
                       rail_system AS railSystem,
                       lon, lat,
                       is_hub AS isHub,
                       hub_level AS hubLevel
                """ + where + " ORDER BY hub_level DESC, is_hub DESC, id ASC LIMIT 100";

        List<Map<String, Object>> items = jdbcTemplate.queryForList(listSql, params.toArray());
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("total", total == null ? items.size() : total);
        res.put("items", items);
        return res;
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
                LIMIT 200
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
