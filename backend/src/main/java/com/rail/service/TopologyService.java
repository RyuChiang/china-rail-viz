package com.rail.service;

import com.rail.service.RailGraphIndex.FastEdge;
import com.rail.service.RailGraphIndex.Snapshot;
import com.rail.service.RailGraphIndex.StationNode;
import com.rail.service.RailGraphIndex.StopPoint;
import com.rail.service.RailGraphIndex.TrainInfo;
import com.rail.service.RailGraphIndex.TrainStopRef;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * 路网枢纽拓扑评估（度中心性 + Brandes 介数中心性）与枢纽中断仿真服务
 */
@Service
public class TopologyService {

    private final RailGraphIndex graphIndex;
    private final RailQueryService railQueryService;
    private volatile Map<Long, Double> betweennessCache;

    public TopologyService(RailGraphIndex graphIndex, RailQueryService railQueryService) {
        this.graphIndex = graphIndex;
        this.railQueryService = railQueryService;
    }

    /**
     * 计算全国或指定区域的核心枢纽拓扑排行
     */
    public Map<String, Object> evaluateHubs(String regionType, int topN) {
        Snapshot g = graphIndex.get();
        Map<Long, Double> bcMap = getOrComputeBetweenness(g);
        String reg = regionType == null ? "" : regionType.trim().toUpperCase();

        List<Map<String, Object>> hubs = new ArrayList<>();
        int maxTrains = 1;
        int maxDegree = 1;
        double maxBc = 1e-6;

        for (StationNode st : g.hotStations()) {
            if (!reg.isEmpty() && !reg.equalsIgnoreCase(st.regionType)) continue;
            int deg = g.fastAllAdj().getOrDefault(st.id, List.of()).size();
            double bc = bcMap.getOrDefault(st.id, 0.0);
            if (st.trainCount > maxTrains) maxTrains = st.trainCount;
            if (deg > maxDegree) maxDegree = deg;
            if (bc > maxBc) maxBc = bc;
        }

        for (StationNode st : g.hotStations()) {
            if (!reg.isEmpty() && !reg.equalsIgnoreCase(st.regionType)) continue;
            int deg = g.fastAllAdj().getOrDefault(st.id, List.of()).size();
            double bc = bcMap.getOrDefault(st.id, 0.0);
            double normTrain = (double) st.trainCount / maxTrains;
            double normDeg = (double) deg / maxDegree;
            double normBc = bc / maxBc;
            double score = Math.round((normTrain * 0.45 + normDeg * 0.30 + normBc * 0.25) * 1000.0) / 10.0;

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("stationId", st.id);
            item.put("name", st.name);
            item.put("city", st.city);
            item.put("province", st.province);
            item.put("regionType", st.regionType);
            item.put("lon", st.lon);
            item.put("lat", st.lat);
            item.put("trainCount", st.trainCount);
            item.put("degree", deg);
            item.put("betweenness", Math.round(normBc * 1000.0) / 10.0);
            item.put("score", score);
            hubs.add(item);
        }

        hubs.sort((a, b) -> Double.compare(((Number) b.get("score")).doubleValue(), ((Number) a.get("score")).doubleValue()));
        int limit = Math.max(5, Math.min(80, topN));
        if (hubs.size() > limit) {
            hubs = new ArrayList<>(hubs.subList(0, limit));
        }
        for (int i = 0; i < hubs.size(); i++) {
            hubs.get(i).put("rank", i + 1);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("regionType", reg);
        res.put("hubs", hubs);
        res.put("totalEvaluated", g.hotStations().size());
        return res;
    }

    /**
     * 模拟指定枢纽站中断，评估受波及车次并对比起终点中断前后的绕行替代方案
     */
    public Map<String, Object> simulateDisruption(
            long blockedStationId, Long fromStationId, Long toStationId) {

        Snapshot g = graphIndex.get();
        StationNode blocked = g.stations().get(blockedStationId);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("blockedStation", stationSummary(blocked));

        if (blocked == null) {
            res.put("message", "未找到对应封锁站点");
            return res;
        }

        // 1. 统计受影响的经停车次及波及车站数
        List<TrainStopRef> refs = g.stationToTrains().getOrDefault(blockedStationId, List.of());
        Set<Long> affectedTrainIds = new HashSet<>();
        Set<Long> affectedNeighbors = new HashSet<>();
        List<Map<String, Object>> sampleTrains = new ArrayList<>();

        for (TrainStopRef ref : refs) {
            if (!affectedTrainIds.add(ref.trainId())) continue;
            TrainInfo info = g.trains().get(ref.trainId());
            List<StopPoint> stops = g.trainStops().get(ref.trainId());
            if (stops == null || stops.size() < 2) continue;
            for (StopPoint sp : stops) {
                if (sp.stationId() != blockedStationId) {
                    affectedNeighbors.add(sp.stationId());
                }
            }
            if (sampleTrains.size() < 15) {
                StationNode oSt = g.stations().get(stops.get(0).stationId());
                StationNode dSt = g.stations().get(stops.get(stops.size() - 1).stationId());
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("trainNo", info.trainNo());
                tm.put("trainType", info.trainType());
                tm.put("originName", oSt == null ? "" : oSt.name);
                tm.put("destName", dSt == null ? "" : dSt.name);
                sampleTrains.add(tm);
            }
        }

        res.put("affectedTrainCount", affectedTrainIds.size());
        res.put("affectedStationCount", affectedNeighbors.size());
        res.put("sampleAffectedTrains", sampleTrains);

        // 2. 若指定起终点，对比正常最短路径 vs 封锁后绕行路径
        if (fromStationId != null && toStationId != null && !fromStationId.equals(toStationId)) {
            StationNode fromSt = g.stations().get(fromStationId);
            StationNode toSt = g.stations().get(toStationId);
            res.put("fromStation", stationSummary(fromSt));
            res.put("toStation", stationSummary(toSt));

            if (fromSt != null && toSt != null) {
                PathResult normal = shortestPath(g, fromStationId, toStationId, -1L);
                PathResult detour = shortestPath(g, fromStationId, toStationId, blockedStationId);
                res.put("normalPath", normal == null ? null : toPathDto(g, normal));
                res.put("detourPath", detour == null ? null : toPathDto(g, detour));
                if (normal != null && detour != null) {
                    res.put("delayMin", Math.max(0, detour.totalMin - normal.totalMin));
                }
            }
        }
        return res;
    }

    /**
     * 基于前 260 座核心枢纽子图执行 Brandes 介数中心性（带缓存）
     */
    private Map<Long, Double> getOrComputeBetweenness(Snapshot g) {
        Map<Long, Double> cached = betweennessCache;
        if (cached != null) return cached;
        synchronized (this) {
            if (betweennessCache != null) return betweennessCache;

            int n = Math.min(260, g.hotStations().size());
            Set<Long> coreSet = new HashSet<>(n * 2);
            List<Long> coreIds = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                long id = g.hotStations().get(i).id;
                coreSet.add(id);
                coreIds.add(id);
            }

            // 构建核心无权相邻边（仅保留站点间有直达且排名前 25 最短耗时邻边，突出主干走廊拓扑）
            Map<Long, List<Long>> adj = new HashMap<>(n * 2);
            for (Long u : coreIds) {
                List<FastEdge> edges = new ArrayList<>();
                for (FastEdge e : g.fastAllAdj().getOrDefault(u, List.of())) {
                    if (coreSet.contains(e.toStationId())) {
                        edges.add(e);
                    }
                }
                edges.sort(Comparator.comparingInt(FastEdge::durationMin));
                int cap = Math.min(25, edges.size());
                List<Long> nbs = new ArrayList<>(cap);
                for (int i = 0; i < cap; i++) {
                    nbs.add(edges.get(i).toStationId());
                }
                adj.put(u, nbs);
            }

            Map<Long, Double> cb = new HashMap<>(n * 2);
            for (Long v : coreIds) cb.put(v, 0.0);

            for (Long s : coreIds) {
                Deque<Long> stack = new ArrayDeque<>();
                Map<Long, List<Long>> pred = new HashMap<>();
                Map<Long, Double> sigma = new HashMap<>();
                Map<Long, Integer> dist = new HashMap<>();
                for (Long v : coreIds) {
                    pred.put(v, new ArrayList<>());
                    sigma.put(v, 0.0);
                    dist.put(v, -1);
                }
                sigma.put(s, 1.0);
                dist.put(s, 0);
                ArrayDeque<Long> q = new ArrayDeque<>();
                q.add(s);

                while (!q.isEmpty()) {
                    Long v = q.poll();
                    stack.push(v);
                    int dv = dist.get(v);
                    for (Long w : adj.getOrDefault(v, List.of())) {
                        int dw = dist.get(w);
                        if (dw < 0) {
                            q.add(w);
                            dist.put(w, dv + 1);
                            dw = dv + 1;
                        }
                        if (dw == dv + 1) {
                            sigma.put(w, sigma.get(w) + sigma.get(v));
                            pred.get(w).add(v);
                        }
                    }
                }

                Map<Long, Double> delta = new HashMap<>();
                for (Long v : coreIds) delta.put(v, 0.0);
                while (!stack.isEmpty()) {
                    Long w = stack.pop();
                    double sw = sigma.get(w);
                    if (sw <= 0) continue;
                    double coeff = (1.0 + delta.get(w)) / sw;
                    for (Long v : pred.get(w)) {
                        delta.put(v, delta.get(v) + sigma.get(v) * coeff);
                    }
                    if (!w.equals(s)) {
                        cb.put(w, cb.get(w) + delta.get(w));
                    }
                }
            }

            betweennessCache = cb;
            return cb;
        }
    }

    private PathResult shortestPath(Snapshot g, long fromId, long toId, long blockedId) {
        if (fromId == blockedId || toId == blockedId) return null;
        Map<Long, Integer> dist = new HashMap<>();
        Map<Long, Long> prevNode = new HashMap<>();
        Map<Long, FastEdge> prevEdge = new HashMap<>();
        PriorityQueue<long[]> pq = new PriorityQueue<>(Comparator.comparingLong(a -> a[1]));

        dist.put(fromId, 0);
        pq.add(new long[]{fromId, 0});

        while (!pq.isEmpty()) {
            long[] cur = pq.poll();
            long u = cur[0];
            int d = (int) cur[1];
            if (u == toId) break;
            if (d > dist.getOrDefault(u, Integer.MAX_VALUE)) continue;

            for (FastEdge e : g.fastAllAdj().getOrDefault(u, List.of())) {
                long v = e.toStationId();
                if (v == blockedId) continue;
                int nd = d + e.durationMin() + (u == fromId ? 0 : 25);
                if (nd < dist.getOrDefault(v, Integer.MAX_VALUE)) {
                    dist.put(v, nd);
                    prevNode.put(v, u);
                    prevEdge.put(v, e);
                    pq.add(new long[]{v, nd});
                }
            }
        }

        if (!prevNode.containsKey(toId)) return null;
        List<Long> nodes = new ArrayList<>();
        List<FastEdge> edges = new ArrayList<>();
        long cur = toId;
        while (cur != fromId) {
            nodes.add(cur);
            edges.add(prevEdge.get(cur));
            cur = prevNode.get(cur);
        }
        nodes.add(fromId);
        Collections.reverse(nodes);
        Collections.reverse(edges);
        return new PathResult(dist.get(toId), nodes, edges);
    }

    private Map<String, Object> toPathDto(Snapshot g, PathResult pr) {
        List<String> stationNames = new ArrayList<>();
        List<String> trainNos = new ArrayList<>();
        for (Long id : pr.nodes) {
            StationNode st = g.stations().get(id);
            stationNames.add(st == null ? String.valueOf(id) : st.name);
        }
        for (FastEdge e : pr.edges) {
            trainNos.add(e.trainNo());
        }
        String preferType = pr.edges.isEmpty() ? "G" : pr.edges.get(0).trainType();
        List<double[]> coords = railQueryService.buildRouteCoordsByStationIds(
                pr.nodes, g.stationCoords(), preferType);

        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("totalDurationMin", pr.totalMin);
        dto.put("transfers", Math.max(0, pr.edges.size() - 1));
        dto.put("stationIds", pr.nodes);
        dto.put("stationNames", stationNames);
        dto.put("trainNos", trainNos);
        dto.put("routeCoords", coords);
        return dto;
    }

    private static Map<String, Object> stationSummary(StationNode st) {
        if (st == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", st.id);
        m.put("name", st.name);
        m.put("city", st.city);
        m.put("province", st.province);
        m.put("regionType", st.regionType);
        m.put("lon", st.lon);
        m.put("lat", st.lat);
        return m;
    }

    private record PathResult(int totalMin, List<Long> nodes, List<FastEdge> edges) {}
}
