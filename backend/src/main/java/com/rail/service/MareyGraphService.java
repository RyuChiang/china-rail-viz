package com.rail.service;

import com.rail.service.RailGraphIndex.FastEdge;
import com.rail.service.RailGraphIndex.Snapshot;
import com.rail.service.RailGraphIndex.StationNode;
import com.rail.service.RailGraphIndex.StopPoint;
import com.rail.service.RailGraphIndex.TrainInfo;
import com.rail.service.RailGraphIndex.TrainStopRef;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * 专业级列车运行图（马兰图 / Marey's Train Graph）与快慢车越行检测服务
 */
@Service
public class MareyGraphService {

    private final RailGraphIndex graphIndex;
    private final RailQueryService railQueryService;

    public MareyGraphService(RailGraphIndex graphIndex, RailQueryService railQueryService) {
        this.graphIndex = graphIndex;
        this.railQueryService = railQueryService;
    }

    public List<Map<String, Object>> getPresetCorridors() {
        Snapshot g = graphIndex.get();
        String[][] defs = {
                {"jinghu", "京沪高铁（北京南—上海虹桥）", "北京南站", "上海虹桥站"},
                {"jingguang-n", "京广高铁北段（北京西—武汉）", "北京西站", "武汉站"},
                {"jingguang-s", "京广—广深港南段（武汉—香港西九龙）", "武汉站", "香港西九龙站"},
                {"huning", "沪宁高铁走廊（南京南—上海虹桥）", "南京南站", "上海虹桥站"},
                {"chengyu", "成渝高铁走廊（成都东—重庆北）", "成都东站", "重庆北站"},
                {"xicheng", "西成高铁穿秦岭（西安北—成都东）", "西安北站", "成都东站"},
                {"thsr", "台湾高铁全线（南港—左营）", "南港站(高铁)", "左营站(高铁)"},
                {"cnla", "中老铁路国际走廊（昆明南—万象）", "昆明南站", "万象站"}
        };
        List<Map<String, Object>> list = new ArrayList<>();
        for (String[] d : defs) {
            StationNode from = findStationByName(g, d[2]);
            StationNode to = findStationByName(g, d[3]);
            if (from == null || to == null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d[0]);
            m.put("title", d[1]);
            m.put("fromStationId", from.id);
            m.put("fromStationName", from.name);
            m.put("toStationId", to.id);
            m.put("toStationName", to.name);
            list.add(m);
        }
        return list;
    }

    public Map<String, Object> buildMareyGraph(
            long fromStationId, long toStationId, String direction, boolean hsrOnly) {

        Snapshot g = graphIndex.get();
        StationNode startNode = g.stations().get(fromStationId);
        StationNode endNode = g.stations().get(toStationId);
        Map<String, Object> res = new LinkedHashMap<>();

        if (startNode == null || endNode == null || fromStationId == toStationId) {
            res.put("message", "请选择有效的走廊起点站与终点站");
            res.put("stations", List.of());
            res.put("trains", List.of());
            res.put("overtakes", List.of());
            return res;
        }

        // 1. 提取有序走廊车站轴线
        List<Long> axisIds = extractCorridorAxis(g, fromStationId, toStationId, hsrOnly);
        if (axisIds.size() < 2) {
            res.put("message", "该起终点之间未找到连续列车运行走廊");
            res.put("stations", List.of());
            res.put("trains", List.of());
            res.put("overtakes", List.of());
            return res;
        }

        // 2. 基于真实贴轨路径计算各站累计里程
        double[] axisKm = computeAxisKm(g, axisIds);
        double totalKm = axisKm[axisKm.length - 1];
        Map<Long, Integer> stationToIdx = new HashMap<>(axisIds.size() * 2);
        List<Map<String, Object>> axisStations = new ArrayList<>(axisIds.size());
        for (int i = 0; i < axisIds.size(); i++) {
            long sid = axisIds.get(i);
            stationToIdx.put(sid, i);
            StationNode st = g.stations().get(sid);
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("index", i);
            sm.put("stationId", sid);
            sm.put("name", st.name);
            sm.put("city", st.city);
            sm.put("lon", st.lon);
            sm.put("lat", st.lat);
            sm.put("km", Math.round(axisKm[i] * 10.0) / 10.0);
            axisStations.add(sm);
        }

        // 走廊地图总览轨迹
        List<double[]> corridorCoords = railQueryService.buildRouteCoordsByStationIds(
                axisIds, g.stationCoords(), "G");

        // 3. 扫描全网车次，投影到走廊时间-里程坐标系
        String dirFilter = direction == null ? "ALL" : direction.trim().toUpperCase();
        double minCoverKm = Math.min(45.0, totalKm * 0.14);
        List<ProjectedTrain> downTrains = new ArrayList<>();
        List<ProjectedTrain> upTrains = new ArrayList<>();

        for (Map.Entry<Long, List<StopPoint>> entry : g.trainStops().entrySet()) {
            TrainInfo info = g.trains().get(entry.getKey());
            if (hsrOnly && !info.isHsr()) continue;
            List<StopPoint> stops = entry.getValue();

            List<AxisHit> hits = new ArrayList<>();
            for (StopPoint sp : stops) {
                Integer axIdx = stationToIdx.get(sp.stationId());
                if (axIdx != null) {
                    hits.add(new AxisHit(axIdx, axisKm[axIdx], sp));
                }
            }
            if (hits.size() < 2) continue;

            // 提取最长单调子段
            int firstIdx = hits.get(0).axisIdx;
            int lastIdx = hits.get(hits.size() - 1).axisIdx;
            if (firstIdx == lastIdx) continue;
            boolean isDown = lastIdx > firstIdx;
            if ("DOWN".equals(dirFilter) && !isDown) continue;
            if ("UP".equals(dirFilter) && isDown) continue;

            List<AxisHit> mono = new ArrayList<>();
            int prevAx = -1;
            for (AxisHit h : hits) {
                if (mono.isEmpty() || (isDown && h.axisIdx > prevAx) || (!isDown && h.axisIdx < prevAx)) {
                    mono.add(h);
                    prevAx = h.axisIdx;
                }
            }
            if (mono.size() < 2) continue;
            double spanKm = Math.abs(mono.get(mono.size() - 1).km - mono.get(0).km);
            if (axisIds.size() > 3 && spanKm < minCoverKm) continue;

            int baseDayShift = (mono.get(0).sp.depMin() / 1440) * 1440;
            List<double[]> pts = new ArrayList<>(mono.size() * 2);
            for (int k = 0; k < mono.size(); k++) {
                AxisHit h = mono.get(k);
                int arr = h.sp.arrMin() - baseDayShift;
                int dep = h.sp.depMin() - baseDayShift;
                double km = Math.round(h.km * 10.0) / 10.0;
                if (k > 0) {
                    pts.add(new double[]{arr, km});
                }
                if (k < mono.size() - 1 && (k == 0 || dep > arr)) {
                    pts.add(new double[]{dep, km});
                } else if (k == 0) {
                    pts.add(new double[]{dep, km});
                }
            }
            if (pts.size() < 2) continue;
            ProjectedTrain pt = new ProjectedTrain(info, isDown ? "DOWN" : "UP", mono, pts, baseDayShift);
            if (isDown) downTrains.add(pt);
            else upTrains.add(pt);
        }

        Comparator<ProjectedTrain> byStart = Comparator.comparingDouble(t -> t.points.get(0)[0]);
        downTrains.sort(byStart);
        upTrains.sort(byStart);

        // 4. 检测快慢车越行事件（Overtaking）
        List<Map<String, Object>> overtakes = new ArrayList<>();
        if (!"UP".equals(dirFilter)) {
            overtakes.addAll(detectOvertakes(downTrains, axisStations, true));
        }
        if (!"DOWN".equals(dirFilter)) {
            overtakes.addAll(detectOvertakes(upTrains, axisStations, false));
        }
        overtakes.sort(Comparator.comparingInt(o -> ((Number) o.get("timeMin")).intValue()));
        if (overtakes.size() > 120) {
            overtakes = new ArrayList<>(overtakes.subList(0, 120));
        }

        List<Map<String, Object>> trainDtos = new ArrayList<>(downTrains.size() + upTrains.size());
        int[] hourlyCounts = new int[24];
        for (ProjectedTrain t : downTrains) {
            trainDtos.add(toTrainDto(t));
            int hr = ((int) Math.max(0, t.points.get(0)[0]) / 60) % 24;
            hourlyCounts[hr]++;
        }
        for (ProjectedTrain t : upTrains) {
            trainDtos.add(toTrainDto(t));
            int hr = ((int) Math.max(0, t.points.get(0)[0]) / 60) % 24;
            hourlyCounts[hr]++;
        }

        int peakHour = 0;
        int peakCount = 0;
        for (int h = 0; h < 24; h++) {
            if (hourlyCounts[h] > peakCount) {
                peakCount = hourlyCounts[h];
                peakHour = h;
            }
        }
        int minHeadway = computeMinHeadway(downTrains);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalKm", Math.round(totalKm * 10.0) / 10.0);
        summary.put("stationCount", axisStations.size());
        summary.put("downTrainCount", downTrains.size());
        summary.put("upTrainCount", upTrains.size());
        summary.put("totalTrains", trainDtos.size());
        summary.put("overtakeCount", overtakes.size());
        summary.put("peakHour", String.format("%02d:00-%02d:00", peakHour, (peakHour + 1) % 24));
        summary.put("peakHourTrains", peakCount);
        summary.put("minHeadwayMin", minHeadway);

        res.put("fromStationName", startNode.name);
        res.put("toStationName", endNode.name);
        res.put("corridorCoords", corridorCoords);
        res.put("summary", summary);
        res.put("stations", axisStations);
        res.put("trains", trainDtos);
        res.put("overtakes", overtakes);
        return res;
    }

    private List<Map<String, Object>> detectOvertakes(
            List<ProjectedTrain> trains, List<Map<String, Object>> axisStations, boolean isDown) {

        List<Map<String, Object>> events = new ArrayList<>();
        Set<String> dedup = new HashSet<>();

        for (int i = 0; i < trains.size(); i++) {
            ProjectedTrain slow = trains.get(i);
            for (int j = 0; j < trains.size(); j++) {
                if (i == j) continue;
                ProjectedTrain fast = trains.get(j);

                // 1) 站内停车待避越行：slow 在某站停靠 >= 4 分钟，fast 在此期间通过/越过且后续更快
                for (int sIdx = 1; sIdx < slow.hits.size() - 1; sIdx++) {
                    AxisHit sh = slow.hits.get(sIdx);
                    int sArr = sh.sp.arrMin() - slow.baseShift;
                    int sDep = sh.sp.depMin() - slow.baseShift;
                    if (sDep - sArr < 4) continue;

                    Double fPass = interpolateTimeAtKm(fast, sh.km, isDown);
                    if (fPass == null) continue;
                    if (fPass > sArr + 0.5 && fPass < sDep - 0.5) {
                        // 校验越行前后相对先后翻转
                        double prevKm = slow.hits.get(sIdx - 1).km;
                        double nextKm = slow.hits.get(sIdx + 1).km;
                        Double fPrev = interpolateTimeAtKm(fast, prevKm, isDown);
                        Double fNext = interpolateTimeAtKm(fast, nextKm, isDown);
                        int sPrev = slow.hits.get(sIdx - 1).sp.depMin() - slow.baseShift;
                        int sNext = slow.hits.get(sIdx + 1).sp.arrMin() - slow.baseShift;
                        if (fPrev != null && fNext != null && fPrev >= sPrev - 1 && fNext <= sNext - 1) {
                            String key = fast.info.trainNo() + "|" + slow.info.trainNo();
                            if (dedup.add(key)) {
                                events.add(buildOvertakeDto(
                                        (int) Math.round(fPass), sh.km, axisStations.get(sh.axisIdx),
                                        fast.info.trainNo(), slow.info.trainNo(),
                                        isDown ? "DOWN" : "UP", sDep - sArr));
                            }
                            break;
                        }
                    }
                }
            }
        }
        return events;
    }

    private Double interpolateTimeAtKm(ProjectedTrain pt, double targetKm, boolean isDown) {
        List<AxisHit> hits = pt.hits;
        double minKm = Math.min(hits.get(0).km, hits.get(hits.size() - 1).km);
        double maxKm = Math.max(hits.get(0).km, hits.get(hits.size() - 1).km);
        if (targetKm < minKm - 0.1 || targetKm > maxKm + 0.1) return null;

        for (int i = 0; i < hits.size(); i++) {
            AxisHit h = hits.get(i);
            if (Math.abs(h.km - targetKm) < 0.2) {
                int arr = h.sp.arrMin() - pt.baseShift;
                int dep = h.sp.depMin() - pt.baseShift;
                return (arr + dep) / 2.0;
            }
            if (i < hits.size() - 1) {
                AxisHit h2 = hits.get(i + 1);
                boolean between = isDown ? (targetKm > h.km && targetKm < h2.km) : (targetKm < h.km && targetKm > h2.km);
                if (between) {
                    double ratio = (targetKm - h.km) / (h2.km - h.km);
                    int t1 = h.sp.depMin() - pt.baseShift;
                    int t2 = h2.sp.arrMin() - pt.baseShift;
                    return t1 + ratio * (t2 - t1);
                }
            }
        }
        return null;
    }

    private Map<String, Object> buildOvertakeDto(
            int timeMin, double km, Map<String, Object> st,
            String fastNo, String slowNo, String dir, int dwellMin) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("timeMin", timeMin);
        m.put("timeStr", formatClock(timeMin));
        m.put("km", Math.round(km * 10.0) / 10.0);
        m.put("stationId", st.get("stationId"));
        m.put("stationName", st.get("name"));
        m.put("lon", st.get("lon"));
        m.put("lat", st.get("lat"));
        m.put("fastTrainNo", fastNo);
        m.put("slowTrainNo", slowNo);
        m.put("direction", dir);
        m.put("dwellMin", dwellMin);
        return m;
    }

    private List<Long> extractCorridorAxis(Snapshot g, long fromId, long toId, boolean hsrOnly) {
        // 寻找同时停靠 fromId -> toId 的同通道直达列车
        int minDur = Integer.MAX_VALUE;
        List<List<Long>> candidateSeqs = new ArrayList<>();
        List<Integer> candidateDurs = new ArrayList<>();

        for (TrainStopRef ref : g.stationToTrains().getOrDefault(fromId, List.of())) {
            TrainInfo info = g.trains().get(ref.trainId());
            if (hsrOnly && !info.isHsr()) continue;
            List<StopPoint> stops = g.trainStops().get(ref.trainId());
            for (int j = ref.stopIndex() + 1; j < stops.size(); j++) {
                if (stops.get(j).stationId() == toId) {
                    int dur = stops.get(j).arrMin() - stops.get(ref.stopIndex()).depMin();
                    if (dur > 0 && dur <= 4320) {
                        minDur = Math.min(minDur, dur);
                        List<Long> seq = new ArrayList<>(j - ref.stopIndex() + 1);
                        for (int k = ref.stopIndex(); k <= j; k++) {
                            seq.add(stops.get(k).stationId());
                        }
                        candidateSeqs.add(seq);
                        candidateDurs.add(dur);
                    }
                    break;
                }
            }
        }

        if (!candidateSeqs.isEmpty()) {
            int maxAllowed = (int) Math.round(minDur * 1.68) + 25;
            List<List<Long>> corridorSeqs = new ArrayList<>();
            for (int i = 0; i < candidateSeqs.size(); i++) {
                if (candidateDurs.get(i) <= maxAllowed) {
                    corridorSeqs.add(candidateSeqs.get(i));
                }
            }
            corridorSeqs.sort((a, b) -> Integer.compare(b.size(), a.size()));
            List<Long> axis = new ArrayList<>(corridorSeqs.get(0));
            Set<Long> inAxis = new HashSet<>(axis);

            // 将同走廊其他列车的中间停站按锚点顺序插入骨架
            int limit = Math.min(30, corridorSeqs.size());
            for (int c = 1; c < limit; c++) {
                List<Long> seq = corridorSeqs.get(c);
                int prevAxisPos = 0;
                int idx = 0;
                while (idx < seq.size()) {
                    long sid = seq.get(idx);
                    int pos = axis.indexOf(sid);
                    if (pos >= 0) {
                        prevAxisPos = pos;
                        idx++;
                    } else {
                        int nextSeq = idx + 1;
                        int nextAxisPos = -1;
                        while (nextSeq < seq.size()) {
                            nextAxisPos = axis.indexOf(seq.get(nextSeq));
                            if (nextAxisPos >= 0) break;
                            nextSeq++;
                        }
                        if (nextAxisPos > prevAxisPos && nextAxisPos - prevAxisPos <= 3) {
                            int insertAt = prevAxisPos + 1;
                            for (int m = idx; m < nextSeq; m++) {
                                long midId = seq.get(m);
                                if (isGeographicallyBetween(g, axis.get(prevAxisPos), axis.get(nextAxisPos), midId)
                                        && inAxis.add(midId)) {
                                    axis.add(insertAt++, midId);
                                    nextAxisPos++;
                                }
                            }
                            prevAxisPos = nextAxisPos;
                        }
                        idx = nextSeq;
                    }
                }
            }
            return axis;
        }

        // 若无单车全程直达，退化为压缩图最短路径节点序列
        return shortestStationChain(g, fromId, toId, hsrOnly);
    }

    private boolean isGeographicallyBetween(Snapshot g, long aId, long bId, long mId) {
        StationNode a = g.stations().get(aId);
        StationNode b = g.stations().get(bId);
        StationNode m = g.stations().get(mId);
        if (a == null || b == null || m == null) return false;
        double ab = RailGraphIndex.haversineKm(a.lat, a.lon, b.lat, b.lon);
        double am = RailGraphIndex.haversineKm(a.lat, a.lon, m.lat, m.lon);
        double mb = RailGraphIndex.haversineKm(m.lat, m.lon, b.lat, b.lon);
        return (am + mb) <= ab * 1.28 + 8.0;
    }

    private List<Long> shortestStationChain(Snapshot g, long fromId, long toId, boolean hsrOnly) {
        Map<Long, List<FastEdge>> adj = hsrOnly ? g.fastHsrAdj() : g.fastAllAdj();
        Map<Long, Integer> dist = new HashMap<>();
        Map<Long, Long> prev = new HashMap<>();
        PriorityQueue<long[]> pq = new PriorityQueue<>(Comparator.comparingLong(x -> x[1]));
        dist.put(fromId, 0);
        pq.add(new long[]{fromId, 0});
        while (!pq.isEmpty()) {
            long[] cur = pq.poll();
            long u = cur[0];
            int d = (int) cur[1];
            if (u == toId) break;
            if (d > dist.getOrDefault(u, Integer.MAX_VALUE)) continue;
            for (FastEdge e : adj.getOrDefault(u, List.of())) {
                int nd = d + e.durationMin();
                if (nd < dist.getOrDefault(e.toStationId(), Integer.MAX_VALUE)) {
                    dist.put(e.toStationId(), nd);
                    prev.put(e.toStationId(), u);
                    pq.add(new long[]{e.toStationId(), nd});
                }
            }
        }
        if (!prev.containsKey(toId)) return List.of();
        List<Long> chain = new ArrayList<>();
        long cur = toId;
        while (cur != fromId) {
            chain.add(cur);
            cur = prev.get(cur);
        }
        chain.add(fromId);
        Collections.reverse(chain);
        return chain;
    }

    private double[] computeAxisKm(Snapshot g, List<Long> axisIds) {
        double[] km = new double[axisIds.size()];
        km[0] = 0.0;
        for (int i = 0; i < axisIds.size() - 1; i++) {
            long u = axisIds.get(i);
            long v = axisIds.get(i + 1);
            List<double[]> seg = railQueryService.buildRouteCoordsByStationIds(
                    List.of(u, v), g.stationCoords(), "G");
            double d = 0.0;
            if (seg.size() >= 2) {
                for (int k = 0; k < seg.size() - 1; k++) {
                    d += RailGraphIndex.haversineKm(seg.get(k)[1], seg.get(k)[0], seg.get(k + 1)[1], seg.get(k + 1)[0]);
                }
            } else {
                StationNode su = g.stations().get(u);
                StationNode sv = g.stations().get(v);
                d = RailGraphIndex.haversineKm(su.lat, su.lon, sv.lat, sv.lon);
            }
            km[i + 1] = km[i] + Math.max(0.5, d);
        }
        return km;
    }

    private int computeMinHeadway(List<ProjectedTrain> downTrains) {
        if (downTrains.size() < 2) return 0;
        int minH = Integer.MAX_VALUE;
        for (int i = 1; i < downTrains.size(); i++) {
            if (Math.abs(downTrains.get(i).points.get(0)[1] - downTrains.get(i - 1).points.get(0)[1]) < 1.0) {
                int diff = (int) Math.round(downTrains.get(i).points.get(0)[0] - downTrains.get(i - 1).points.get(0)[0]);
                if (diff >= 2 && diff < minH) minH = diff;
            }
        }
        return minH == Integer.MAX_VALUE ? 0 : minH;
    }

    private Map<String, Object> toTrainDto(ProjectedTrain pt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("trainNo", pt.info.trainNo());
        m.put("trainType", pt.info.trainType());
        m.put("direction", pt.direction);
        m.put("points", pt.points);
        return m;
    }

    private StationNode findStationByName(Snapshot g, String target) {
        StationNode best = null;
        for (StationNode st : g.hotStations()) {
            if (st.name.equals(target)) return st;
            if (best == null && st.name.contains(target.replace("站", ""))) {
                best = st;
            }
        }
        return best;
    }

    private static String formatClock(int min) {
        int m = ((min % 1440) + 1440) % 1440;
        return String.format("%02d:%02d", m / 60, m % 60);
    }

    private record AxisHit(int axisIdx, double km, StopPoint sp) {}
    private record ProjectedTrain(TrainInfo info, String direction, List<AxisHit> hits, List<double[]> points, int baseShift) {}
}
