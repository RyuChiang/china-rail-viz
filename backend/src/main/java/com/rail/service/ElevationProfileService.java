package com.rail.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rail.service.DemTileClient.TileKey;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 列车路线海拔地形纵剖面 + 桥隧超级工程透视分析服务
 */
@Service
public class ElevationProfileService {

    private final RailQueryService railQueryService;
    private final DemTileClient demTileClient;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public ElevationProfileService(
            RailQueryService railQueryService,
            DemTileClient demTileClient,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper) {
        this.railQueryService = railQueryService;
        this.demTileClient = demTileClient;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> buildTrainProfile(String trainNo) {
        Map<String, Object> train = railQueryService.getTrainDetail(trainNo);
        if (train == null) return null;

        List<Map<String, Object>> stops = (List<Map<String, Object>>) train.getOrDefault("stops", List.of());
        List<double[]> rawCoords = (List<double[]>) train.getOrDefault("routeCoords", List.of());
        if (rawCoords.size() < 2) {
            rawCoords = new ArrayList<>();
            for (Map<String, Object> s : stops) {
                rawCoords.add(new double[]{((Number) s.get("lon")).doubleValue(), ((Number) s.get("lat")).doubleValue()});
            }
        }
        if (rawCoords.size() < 2) return null;

        // 1. 计算原始折线累计里程
        double[] rawCumKm = new double[rawCoords.size()];
        rawCumKm[0] = 0.0;
        for (int i = 1; i < rawCoords.size(); i++) {
            double[] p0 = rawCoords.get(i - 1);
            double[] p1 = rawCoords.get(i);
            rawCumKm[i] = rawCumKm[i - 1] + RailGraphIndex.haversineKm(p0[1], p0[0], p1[1], p1[0]);
        }
        double totalKm = Math.max(1.0, rawCumKm[rawCumKm.length - 1]);

        // 2. 等弧长重采样（约 360 个点）
        double stepKm = Math.max(0.4, Math.min(3.8, totalKm / 360.0));
        int sampleCount = Math.max(20, (int) Math.ceil(totalKm / stepKm) + 1);
        double[] sampleKm = new double[sampleCount];
        double[] sampleLon = new double[sampleCount];
        double[] sampleLat = new double[sampleCount];

        int segPtr = 0;
        for (int i = 0; i < sampleCount; i++) {
            double targetKm = Math.min(totalKm, i * (totalKm / (sampleCount - 1)));
            sampleKm[i] = targetKm;
            while (segPtr < rawCumKm.length - 2 && rawCumKm[segPtr + 1] < targetKm) {
                segPtr++;
            }
            double k0 = rawCumKm[segPtr];
            double k1 = rawCumKm[segPtr + 1];
            double[] c0 = rawCoords.get(segPtr);
            double[] c1 = rawCoords.get(segPtr + 1);
            double t = (k1 - k0) > 1e-6 ? (targetKm - k0) / (k1 - k0) : 0.0;
            t = Math.max(0.0, Math.min(1.0, t));
            sampleLon[i] = c0[0] + t * (c1[0] - c0[0]);
            sampleLat[i] = c0[1] + t * (c1[1] - c0[1]);
        }

        // 3. DEM 海拔并发预热与双线性采样
        int demZoom = totalKm <= 420 ? 8 : 7;
        Set<TileKey> neededTiles = new HashSet<>();
        for (int i = 0; i < sampleCount; i++) {
            neededTiles.add(DemTileClient.toTileKey(demZoom, sampleLon[i], sampleLat[i]));
        }
        boolean demAvailable = demTileClient.prefetchTiles(demZoom, neededTiles);

        double[] terrainElev = new double[sampleCount];
        double lastValid = 40.0;
        for (int i = 0; i < sampleCount; i++) {
            double e = demTileClient.sampleElevation(demZoom, sampleLon[i], sampleLat[i]);
            if (Double.isNaN(e)) {
                e = lastValid;
            } else {
                lastValid = e;
            }
            terrainElev[i] = e;
        }

        // 4. 匹配沿线真实 OSM 桥梁与隧道
        Map<Long, List<BtPoint>> btGrid = loadNearbyBridgeTunnelGrid(sampleLon, sampleLat);
        String[] pointTypes = new String[sampleCount];
        String[] pointNames = new String[sampleCount];
        for (int i = 0; i < sampleCount; i++) {
            BtPoint hit = matchNearestBt(btGrid, sampleLon[i], sampleLat[i]);
            if (hit != null) {
                pointTypes[i] = hit.isTunnel ? "TUNNEL" : "BRIDGE";
                pointNames[i] = hit.name;
            } else {
                pointTypes[i] = "GROUND";
                pointNames[i] = "";
            }
        }
        // 填补单点间隙（防止长隧道/大桥中间某采样点刚好擦过线段间隙而断开）
        for (int i = 1; i < sampleCount - 1; i++) {
            if ("GROUND".equals(pointTypes[i]) && pointTypes[i - 1].equals(pointTypes[i + 1])
                    && !"GROUND".equals(pointTypes[i - 1])) {
                pointTypes[i] = pointTypes[i - 1];
                pointNames[i] = !pointNames[i - 1].isEmpty() ? pointNames[i - 1] : pointNames[i + 1];
            }
        }

        // 5. 拟合铁轨轨面高程（穿山隧道平缓穿越山体，跨谷大桥平直飞越河谷）并汇总桥隧工程段
        double[] trackElev = new double[sampleCount];
        for (int i = 0; i < sampleCount; i++) {
            double prev = terrainElev[Math.max(0, i - 1)];
            double next = terrainElev[Math.min(sampleCount - 1, i + 1)];
            trackElev[i] = (prev + terrainElev[i] * 2.0 + next) / 4.0;
        }

        List<Map<String, Object>> structures = new ArrayList<>();
        double totalBridgeKm = 0.0;
        double totalTunnelKm = 0.0;

        int idx = 0;
        while (idx < sampleCount) {
            String tp = pointTypes[idx];
            if ("GROUND".equals(tp)) {
                idx++;
                continue;
            }
            int end = idx;
            String bestName = pointNames[idx];
            while (end + 1 < sampleCount && tp.equals(pointTypes[end + 1])) {
                end++;
                if (bestName.isEmpty() && !pointNames[end].isEmpty()) {
                    bestName = pointNames[end];
                }
            }

            int portalIn = Math.max(0, idx - 1);
            int portalOut = Math.min(sampleCount - 1, end + 1);
            double startKm = sampleKm[portalIn];
            double endKm = sampleKm[portalOut];
            double lenKm = Math.max(stepKm * 0.6, endKm - startKm);
            double eIn = trackElev[portalIn];
            double eOut = trackElev[portalOut];
            double maxDiff = 0.0;

            for (int k = idx; k <= end; k++) {
                double ratio = (endKm - startKm) > 1e-6 ? (sampleKm[k] - startKm) / (endKm - startKm) : 0.5;
                double linear = eIn + ratio * (eOut - eIn);
                if ("TUNNEL".equals(tp)) {
                    trackElev[k] = Math.min(terrainElev[k] - 4.0, linear);
                    maxDiff = Math.max(maxDiff, terrainElev[k] - trackElev[k]);
                } else {
                    trackElev[k] = Math.max(terrainElev[k] + 5.0, linear);
                    maxDiff = Math.max(maxDiff, trackElev[k] - terrainElev[k]);
                }
            }

            if ("TUNNEL".equals(tp)) totalTunnelKm += lenKm;
            else totalBridgeKm += lenKm;

            Map<String, Object> sp = new LinkedHashMap<>();
            sp.put("type", tp);
            sp.put("name", bestName.isEmpty() ? ("TUNNEL".equals(tp) ? "山地隧道" : "高架/跨河大桥") : bestName);
            sp.put("startKm", round1(startKm));
            sp.put("endKm", round1(endKm));
            sp.put("lengthKm", round1(lenKm));
            sp.put("maxReliefM", Math.round(maxDiff));
            sp.put("lon", round4(sampleLon[(idx + end) / 2]));
            sp.put("lat", round4(sampleLat[(idx + end) / 2]));
            structures.add(sp);

            idx = end + 1;
        }

        // 6. 组装采样序列与停靠站里程锚点
        double maxTerrain = -9999, minTerrain = 99999;
        List<Map<String, Object>> samples = new ArrayList<>(sampleCount);
        for (int i = 0; i < sampleCount; i++) {
            maxTerrain = Math.max(maxTerrain, terrainElev[i]);
            minTerrain = Math.min(minTerrain, terrainElev[i]);
            Map<String, Object> pt = new LinkedHashMap<>();
            pt.put("km", round1(sampleKm[i]));
            pt.put("lon", round4(sampleLon[i]));
            pt.put("lat", round4(sampleLat[i]));
            pt.put("terrainM", Math.round(terrainElev[i]));
            pt.put("trackM", Math.round(trackElev[i]));
            pt.put("type", pointTypes[i]);
            if (!pointNames[i].isEmpty()) {
                pt.put("name", pointNames[i]);
            }
            samples.add(pt);
        }

        List<Map<String, Object>> stopAnchors = matchStopAnchors(stops, sampleKm, sampleLon, sampleLat, trackElev);

        structures.sort(Comparator.comparingDouble((Map<String, Object> m) -> ((Number) m.get("lengthKm")).doubleValue()).reversed());
        List<Map<String, Object>> topStructures = structures.size() > 20 ? new ArrayList<>(structures.subList(0, 20)) : structures;

        double clampedBridge = Math.min(totalKm, totalBridgeKm);
        double clampedTunnel = Math.min(Math.max(0.0, totalKm - clampedBridge), totalTunnelKm);
        double btRatio = Math.min(98.5, ((clampedBridge + clampedTunnel) / totalKm) * 100.0);

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalKm", round1(totalKm));
        stats.put("maxElevationM", Math.round(maxTerrain));
        stats.put("minElevationM", Math.round(minTerrain));
        stats.put("bridgeKm", round1(clampedBridge));
        stats.put("tunnelKm", round1(clampedTunnel));
        stats.put("bridgeTunnelRatio", round1(btRatio));
        stats.put("structureCount", structures.size());
        stats.put("demAvailable", demAvailable);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("trainNo", train.get("trainNo"));
        out.put("trainType", train.get("trainType"));
        out.put("originStationName", train.get("originStationName"));
        out.put("destStationName", train.get("destStationName"));
        out.put("stats", stats);
        out.put("samples", samples);
        out.put("stops", stopAnchors);
        out.put("topStructures", topStructures);
        return out;
    }

    private Map<Long, List<BtPoint>> loadNearbyBridgeTunnelGrid(double[] lons, double[] lats) {
        Map<Long, List<BtPoint>> grid = new HashMap<>();
        int chunk = 45;
        String modeFilter = "AND mode NOT IN ('SUBWAY', 'LIGHT_RAIL')";
        String sql = "SELECT name, is_bridge AS isBridge, is_tunnel AS isTunnel, coords_json AS coordsJson "
                + "FROM osm_rail_segment WHERE (is_bridge = 1 OR is_tunnel = 1) " + modeFilter
                + " AND max_lon >= ? AND min_lon <= ? AND max_lat >= ? AND min_lat <= ? LIMIT 4000";

        Set<Long> seenSegHash = new HashSet<>();
        for (int start = 0; start < lons.length; start += chunk) {
            int end = Math.min(lons.length - 1, start + chunk);
            double minLon = 999, maxLon = -999, minLat = 999, maxLat = -999;
            for (int i = start; i <= end; i++) {
                minLon = Math.min(minLon, lons[i]);
                maxLon = Math.max(maxLon, lons[i]);
                minLat = Math.min(minLat, lats[i]);
                maxLat = Math.max(maxLat, lats[i]);
            }
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    sql, minLon - 0.02, maxLon + 0.02, minLat - 0.02, maxLat + 0.02);
            for (Map<String, Object> r : rows) {
                String cj = (String) r.get("coordsJson");
                if (cj == null || !seenSegHash.add((long) cj.hashCode())) continue;
                boolean isTunnel = ((Number) r.get("isTunnel")).intValue() == 1;
                String name = r.get("name") == null ? "" : r.get("name").toString().trim();
                indexSegmentPoints(grid, cj, isTunnel, name);
            }
        }
        return grid;
    }

    private void indexSegmentPoints(Map<Long, List<BtPoint>> grid, String coordsJson, boolean isTunnel, String name) {
        try {
            JsonNode arr = objectMapper.readTree(coordsJson);
            if (arr == null || !arr.isArray() || arr.size() < 2) return;
            for (int i = 0; i < arr.size() - 1; i++) {
                double lon0 = arr.get(i).get(0).asDouble();
                double lat0 = arr.get(i).get(1).asDouble();
                double lon1 = arr.get(i + 1).get(0).asDouble();
                double lat1 = arr.get(i + 1).get(1).asDouble();
                double segKm = RailGraphIndex.haversineKm(lat0, lon0, lat1, lon1);
                int steps = Math.max(1, (int) Math.ceil(segKm / 0.25));
                for (int s = 0; s <= steps; s++) {
                    double t = (double) s / steps;
                    double lon = lon0 + t * (lon1 - lon0);
                    double lat = lat0 + t * (lat1 - lat0);
                    grid.computeIfAbsent(gridKey(lat, lon), k -> new ArrayList<>())
                            .add(new BtPoint(lon, lat, isTunnel, name));
                }
            }
        } catch (Exception ignored) {
        }
    }

    private BtPoint matchNearestBt(Map<Long, List<BtPoint>> grid, double lon, double lat) {
        int gx = (int) Math.floor(lat / 0.01);
        int gy = (int) Math.floor(lon / 0.01);
        BtPoint best = null;
        double bestKm = 0.14; // 140m 容差匹配轨道上的桥隧段
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                long key = (((long) (gx + dx)) << 32) ^ ((gy + dy) & 0xffffffffL);
                for (BtPoint p : grid.getOrDefault(key, List.of())) {
                    double d = RailGraphIndex.haversineKm(lat, lon, p.lat, p.lon);
                    if (d < bestKm) {
                        bestKm = d;
                        best = p;
                    }
                }
            }
        }
        return best;
    }

    private List<Map<String, Object>> matchStopAnchors(
            List<Map<String, Object>> stops, double[] km, double[] lon, double[] lat, double[] elev) {
        List<Map<String, Object>> out = new ArrayList<>(stops.size());
        int lastIdx = 0;
        for (Map<String, Object> s : stops) {
            double sLon = ((Number) s.get("lon")).doubleValue();
            double sLat = ((Number) s.get("lat")).doubleValue();
            int bestIdx = lastIdx;
            double bestDist = Double.MAX_VALUE;
            for (int i = lastIdx; i < km.length; i++) {
                double d = RailGraphIndex.haversineKm(sLat, sLon, lat[i], lon[i]);
                if (d < bestDist) {
                    bestDist = d;
                    bestIdx = i;
                }
            }
            lastIdx = bestIdx;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("stationId", s.get("stationId"));
            m.put("stationName", s.get("stationName"));
            m.put("km", round1(km[bestIdx]));
            m.put("elevationM", Math.round(elev[bestIdx]));
            m.put("arriveTime", s.get("arriveTime"));
            m.put("departTime", s.get("departTime"));
            out.add(m);
        }
        return out;
    }

    private static long gridKey(double lat, double lon) {
        int gx = (int) Math.floor(lat / 0.01);
        int gy = (int) Math.floor(lon / 0.01);
        return (((long) gx) << 32) ^ (gy & 0xffffffffL);
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private record BtPoint(double lon, double lat, boolean isTunnel, String name) {}
}
