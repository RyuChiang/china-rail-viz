package com.rail.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 内存时刻表与路网压缩图索引（懒加载一次，供联合换乘与等时圈毫秒级查询）
 */
@Component
public class RailGraphIndex {

    private final JdbcTemplate jdbcTemplate;
    private volatile Snapshot snapshot;

    public RailGraphIndex(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Snapshot get() {
        Snapshot s = snapshot;
        if (s != null) {
            return s;
        }
        synchronized (this) {
            if (snapshot == null) {
                snapshot = buildSnapshot();
            }
            return snapshot;
        }
    }

    /**
     * 站点联想（优先返回有车次经停的热门车站）
     */
    public List<Map<String, Object>> suggestStations(String keyword, int limit) {
        Snapshot g = get();
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        List<StationNode> candidates = new ArrayList<>();

        if (kw.isEmpty()) {
            for (int i = 0; i < Math.min(limit, g.hotStations.size()); i++) {
                candidates.add(g.hotStations.get(i));
            }
        } else {
            List<ScoredStation> scored = new ArrayList<>();
            for (StationNode st : g.hotStations) {
                String nameL = st.name.toLowerCase();
                String cityL = st.city.toLowerCase();
                int score = 0;
                if (nameL.equals(kw) || nameL.equals(kw + "站")) {
                    score = 1000;
                } else if (nameL.startsWith(kw)) {
                    score = 700;
                } else if (nameL.contains(kw)) {
                    score = 450;
                } else if (cityL.equals(kw) || cityL.startsWith(kw)) {
                    score = 320;
                } else if (cityL.contains(kw) || st.province.toLowerCase().contains(kw)) {
                    score = 180;
                }
                if (score > 0) {
                    scored.add(new ScoredStation(st, score));
                }
            }
            scored.sort((a, b) -> {
                if (b.score != a.score) return Integer.compare(b.score, a.score);
                return Integer.compare(b.node.trainCount, a.node.trainCount);
            });
            for (int i = 0; i < Math.min(limit, scored.size()); i++) {
                candidates.add(scored.get(i).node);
            }
        }

        List<Map<String, Object>> result = new ArrayList<>(candidates.size());
        for (StationNode st : candidates) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", st.id);
            m.put("name", st.name);
            m.put("city", st.city);
            m.put("province", st.province);
            m.put("regionType", st.regionType);
            m.put("transportMode", st.transportMode);
            m.put("lon", st.lon);
            m.put("lat", st.lat);
            m.put("trainCount", st.trainCount);
            result.add(m);
        }
        return result;
    }

    private Snapshot buildSnapshot() {
        Map<Long, StationNode> stations = new HashMap<>();
        Map<Long, double[]> stationCoords = new HashMap<>();

        List<Map<String, Object>> stRows = jdbcTemplate.queryForList("""
                SELECT DISTINCT s.id, s.name, s.city, s.province,
                       s.region_type AS regionType,
                       s.transport_mode AS transportMode,
                       s.lon, s.lat
                FROM rail_station s
                WHERE EXISTS (SELECT 1 FROM rail_train_stop ts WHERE ts.station_id = s.id)
                   OR EXISTS (SELECT 1 FROM rail_transfer_edge te WHERE te.from_station_id = s.id OR te.to_station_id = s.id)
                """);
        for (Map<String, Object> r : stRows) {
            long id = ((Number) r.get("id")).longValue();
            double lon = ((Number) r.get("lon")).doubleValue();
            double lat = ((Number) r.get("lat")).doubleValue();
            StationNode node = new StationNode(
                    id,
                    str(r.get("name")),
                    str(r.get("city")),
                    str(r.get("province")),
                    str(r.get("regionType")),
                    str(r.get("transportMode")),
                    lon, lat
            );
            stations.put(id, node);
            stationCoords.put(id, new double[]{lon, lat});
        }

        Map<Long, TrainInfo> trains = new HashMap<>();
        List<Map<String, Object>> trRows = jdbcTemplate.queryForList("""
                SELECT id, train_no AS trainNo, train_type AS trainType, region_type AS regionType
                FROM rail_train
                """);
        for (Map<String, Object> r : trRows) {
            long id = ((Number) r.get("id")).longValue();
            String type = str(r.get("trainType"));
            trains.put(id, new TrainInfo(id, str(r.get("trainNo")), type, str(r.get("regionType")), isHsrType(type)));
        }

        Map<Long, List<StopPoint>> trainStops = new HashMap<>();
        Map<Long, List<TrainStopRef>> stationToTrains = new HashMap<>();

        List<Map<String, Object>> stopRows = jdbcTemplate.queryForList("""
                SELECT train_id AS trainId, station_id AS stationId, stop_seq AS stopSeq,
                       arrive_time AS arriveTime, depart_time AS departTime, mileage_km AS mileageKm
                FROM rail_train_stop
                ORDER BY train_id ASC, stop_seq ASC
                """);

        long curTrainId = -1;
        int dayOffset = 0;
        int prevMin = -1;
        List<StopPoint> curList = null;

        for (Map<String, Object> r : stopRows) {
            long tid = ((Number) r.get("trainId")).longValue();
            long sid = ((Number) r.get("stationId")).longValue();
            if (!trains.containsKey(tid) || !stations.containsKey(sid)) {
                continue;
            }
            if (tid != curTrainId) {
                curTrainId = tid;
                dayOffset = 0;
                prevMin = -1;
                curList = new ArrayList<>();
                trainStops.put(tid, curList);
            }
            String arrStr = str(r.get("arriveTime"));
            String depStr = str(r.get("departTime"));
            int rawArr = parseHHMM(arrStr);
            int rawDep = parseHHMM(depStr);
            if (rawArr < 0 && rawDep >= 0) rawArr = rawDep;
            if (rawDep < 0 && rawArr >= 0) rawDep = rawArr;
            if (rawArr < 0) {
                rawArr = prevMin >= 0 ? prevMin : 0;
                rawDep = rawArr;
            }

            // 若时间字符串本身已包含 +1/+2 跨日标记（>=1440），直接采用；否则沿用累计 dayOffset
            int arrMin = rawArr >= 1440 ? rawArr : (rawArr + dayOffset);
            if (prevMin >= 0 && arrMin + 10 < prevMin) {
                dayOffset += 1440;
                arrMin += 1440;
            }
            if (rawArr >= 1440) {
                dayOffset = Math.max(dayOffset, (rawArr / 1440) * 1440);
            }

            int depMin = rawDep >= 1440 ? rawDep : (rawDep + dayOffset);
            if (depMin < arrMin) {
                dayOffset += 1440;
                depMin += 1440;
            }
            if (rawDep >= 1440) {
                dayOffset = Math.max(dayOffset, (rawDep / 1440) * 1440);
            }
            prevMin = depMin;

            double mileage = r.get("mileageKm") == null ? 0.0 : ((Number) r.get("mileageKm")).doubleValue();
            int idx = curList.size();
            curList.add(new StopPoint(sid, arrStr, depStr, arrMin, depMin, mileage));
            stationToTrains.computeIfAbsent(sid, k -> new ArrayList<>()).add(new TrainStopRef(tid, idx));
            stations.get(sid).trainCount++;
        }

        // 显式换乘边 + 同城隐式换乘边
        Map<Long, List<TransferLink>> transferMap = new HashMap<>();
        Set<Long> explicitPairs = new HashSet<>();
        List<Map<String, Object>> teRows = jdbcTemplate.queryForList("""
                SELECT from_station_id AS fromId, to_station_id AS toId,
                       transfer_min AS transferMin, walk_distance_m AS walkDist, note
                FROM rail_transfer_edge
                """);
        for (Map<String, Object> r : teRows) {
            long u = ((Number) r.get("fromId")).longValue();
            long v = ((Number) r.get("toId")).longValue();
            if (!stations.containsKey(u) || !stations.containsKey(v) || u == v) continue;
            int min = Math.max(15, (int) Math.round(((Number) r.get("transferMin")).doubleValue()));
            String note = str(r.get("note"));
            if (note.isEmpty()) note = "站内/枢纽换乘";
            transferMap.computeIfAbsent(u, k -> new ArrayList<>()).add(new TransferLink(v, min, note, false));
            transferMap.computeIfAbsent(v, k -> new ArrayList<>()).add(new TransferLink(u, min, note, false));
            explicitPairs.add(pairKey(u, v));
        }

        Map<String, List<StationNode>> cityGroups = new HashMap<>();
        for (StationNode st : stations.values()) {
            if (st.trainCount > 0 && !st.city.isEmpty() && !"未知".equals(st.city)) {
                cityGroups.computeIfAbsent(st.regionType + "|" + st.city, k -> new ArrayList<>()).add(st);
            }
        }
        for (List<StationNode> group : cityGroups.values()) {
            if (group.size() < 2) continue;
            group.sort((a, b) -> Integer.compare(b.trainCount, a.trainCount));
            int cap = Math.min(group.size(), 10);
            for (int i = 0; i < cap; i++) {
                StationNode a = group.get(i);
                for (int j = i + 1; j < cap; j++) {
                    StationNode b = group.get(j);
                    if (explicitPairs.contains(pairKey(a.id, b.id))) continue;
                    double km = haversineKm(a.lat, a.lon, b.lat, b.lon);
                    if (km > 35.0) continue;
                    int tMin = Math.max(45, (int) Math.round(28 + km * 2.5));
                    String note = String.format("同城换乘（约 %.1f km）", km);
                    transferMap.computeIfAbsent(a.id, k -> new ArrayList<>()).add(new TransferLink(b.id, tMin, note, true));
                    transferMap.computeIfAbsent(b.id, k -> new ArrayList<>()).add(new TransferLink(a.id, tMin, note, true));
                }
            }
        }

        // 构建站间最快直达压缩图（全车型 + 高铁动车）
        Map<Long, Map<Long, FastEdge>> allFast = new HashMap<>();
        Map<Long, Map<Long, FastEdge>> hsrFast = new HashMap<>();

        for (Map.Entry<Long, List<StopPoint>> entry : trainStops.entrySet()) {
            TrainInfo info = trains.get(entry.getKey());
            List<StopPoint> pts = entry.getValue();
            int n = pts.size();
            for (int i = 0; i < n - 1; i++) {
                StopPoint p1 = pts.get(i);
                Map<Long, FastEdge> allRow = allFast.computeIfAbsent(p1.stationId, k -> new HashMap<>());
                Map<Long, FastEdge> hsrRow = info.isHsr ? hsrFast.computeIfAbsent(p1.stationId, k -> new HashMap<>()) : null;
                for (int j = i + 1; j < n; j++) {
                    StopPoint p2 = pts.get(j);
                    int dur = p2.arrMin - p1.depMin;
                    if (dur < 1 || dur > 4320) continue;
                    FastEdge prev = allRow.get(p2.stationId);
                    if (prev == null || dur < prev.durationMin) {
                        allRow.put(p2.stationId, new FastEdge(p2.stationId, dur, info.trainNo, info.trainType));
                    }
                    if (hsrRow != null) {
                        FastEdge prevH = hsrRow.get(p2.stationId);
                        if (prevH == null || dur < prevH.durationMin) {
                            hsrRow.put(p2.stationId, new FastEdge(p2.stationId, dur, info.trainNo, info.trainType));
                        }
                    }
                }
            }
        }

        Map<Long, List<FastEdge>> fastAllAdj = flattenAdj(allFast);
        Map<Long, List<FastEdge>> fastHsrAdj = flattenAdj(hsrFast);

        List<StationNode> hotStations = new ArrayList<>(stations.values());
        hotStations.removeIf(st -> st.trainCount == 0);
        hotStations.sort(Comparator.comparingInt((StationNode s) -> s.trainCount).reversed()
                .thenComparingLong(s -> s.id));

        return new Snapshot(stations, stationCoords, hotStations, trains, trainStops,
                stationToTrains, transferMap, fastAllAdj, fastHsrAdj);
    }

    private Map<Long, List<FastEdge>> flattenAdj(Map<Long, Map<Long, FastEdge>> raw) {
        Map<Long, List<FastEdge>> out = new HashMap<>(raw.size() * 2);
        for (Map.Entry<Long, Map<Long, FastEdge>> e : raw.entrySet()) {
            out.put(e.getKey(), new ArrayList<>(e.getValue().values()));
        }
        return out;
    }

    public static boolean isHsrType(String type) {
        if (type == null) return false;
        String t = type.toUpperCase();
        return t.equals("G") || t.equals("D") || t.equals("C") || t.equals("S") || t.equals("X") || t.equals("THSR");
    }

    public static int parseHHMM(String s) {
        if (s == null || s.isBlank() || s.startsWith("-")) return -1;
        String text = s.trim();
        int extraDays = 0;
        int plusIdx = text.indexOf('+');
        if (plusIdx > 0) {
            try {
                extraDays = Integer.parseInt(text.substring(plusIdx + 1).trim());
            } catch (NumberFormatException ignored) {
                extraDays = 0;
            }
            text = text.substring(0, plusIdx).trim();
        }
        String[] parts = text.split(":");
        if (parts.length < 2) return -1;
        try {
            int h = Integer.parseInt(parts[0].trim());
            int m = Integer.parseInt(parts[1].trim());
            return extraDays * 1440 + h * 60 + m;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private static long pairKey(long a, long b) {
        long min = Math.min(a, b);
        long max = Math.max(a, b);
        return (min << 32) ^ max;
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString().trim();
    }

    public static final class StationNode {
        public final long id;
        public final String name;
        public final String city;
        public final String province;
        public final String regionType;
        public final String transportMode;
        public final double lon;
        public final double lat;
        public int trainCount;

        public StationNode(long id, String name, String city, String province,
                           String regionType, String transportMode, double lon, double lat) {
            this.id = id;
            this.name = name;
            this.city = city;
            this.province = province;
            this.regionType = regionType;
            this.transportMode = transportMode;
            this.lon = lon;
            this.lat = lat;
        }
    }

    private record ScoredStation(StationNode node, int score) {}
    public record TrainInfo(long id, String trainNo, String trainType, String regionType, boolean isHsr) {}
    public record StopPoint(long stationId, String arrStr, String depStr, int arrMin, int depMin, double mileageKm) {}
    public record TrainStopRef(long trainId, int stopIndex) {}
    public record TransferLink(long targetStationId, int transferMin, String note, boolean cityTransfer) {}
    public record FastEdge(long toStationId, int durationMin, String trainNo, String trainType) {}

    public record Snapshot(
            Map<Long, StationNode> stations,
            Map<Long, double[]> stationCoords,
            List<StationNode> hotStations,
            Map<Long, TrainInfo> trains,
            Map<Long, List<StopPoint>> trainStops,
            Map<Long, List<TrainStopRef>> stationToTrains,
            Map<Long, List<TransferLink>> transferMap,
            Map<Long, List<FastEdge>> fastAllAdj,
            Map<Long, List<FastEdge>> fastHsrAdj
    ) {}
}
