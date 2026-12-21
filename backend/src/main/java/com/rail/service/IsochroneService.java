package com.rail.service;

import com.rail.service.RailGraphIndex.FastEdge;
import com.rail.service.RailGraphIndex.Snapshot;
import com.rail.service.RailGraphIndex.StationNode;
import com.rail.service.RailGraphIndex.TransferLink;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * 等时圈可达性分析服务（单源最短路扩散 + 双城可达范围对比）
 */
@Service
public class IsochroneService {

    private final RailGraphIndex graphIndex;

    public IsochroneService(RailGraphIndex graphIndex) {
        this.graphIndex = graphIndex;
    }

    public Map<String, Object> analyzeIsochrone(
            long originStationId,
            Long compareStationId,
            int maxHours,
            boolean hsrOnly,
            int transferPenaltyMin) {

        Snapshot g = graphIndex.get();
        int clampedHours = Math.max(1, Math.min(12, maxHours));
        int maxMinutes = clampedHours * 60;
        int penalty = Math.max(0, Math.min(120, transferPenaltyMin));

        StationNode origin = g.stations().get(originStationId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("originStation", stationSummary(origin));
        result.put("maxHours", clampedHours);
        result.put("hsrOnly", hsrOnly);
        result.put("transferPenaltyMin", penalty);

        if (origin == null) {
            result.put("reachable", List.of());
            result.put("tiers", List.of());
            result.put("message", "未找到对应出发站或该站暂无时刻表数据");
            return result;
        }

        Map<Long, ReachState> reachA = runDijkstra(g, originStationId, maxMinutes, hsrOnly, penalty);

        // 双城对比模式
        if (compareStationId != null && compareStationId > 0 && compareStationId != originStationId) {
            StationNode compare = g.stations().get(compareStationId);
            if (compare != null) {
                Map<Long, ReachState> reachB = runDijkstra(g, compareStationId, maxMinutes, hsrOnly, penalty);
                result.put("compareMode", true);
                result.put("compareStation", stationSummary(compare));
                populateCompareResult(g, result, originStationId, compareStationId, reachA, reachB);
                return result;
            }
        }

        // 单城等时圈模式
        result.put("compareMode", false);
        List<Map<String, Object>> reachable = new ArrayList<>();
        int[] tierCounts = new int[5];
        List<Set<String>> tierCities = List.of(
                new HashSet<>(), new HashSet<>(), new HashSet<>(), new HashSet<>(), new HashSet<>());
        Set<String> allCities = new HashSet<>();

        for (ReachState rs : reachA.values()) {
            if (rs.stationId == originStationId) continue;
            StationNode st = g.stations().get(rs.stationId);
            if (st == null) continue;
            int tier = durationTier(rs.durationMin);
            tierCounts[tier]++;
            if (!st.city.isEmpty()) {
                tierCities.get(tier).add(st.city);
                allCities.add(st.city);
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("stationId", st.id);
            item.put("name", st.name);
            item.put("city", st.city);
            item.put("province", st.province);
            item.put("regionType", st.regionType);
            item.put("lon", st.lon);
            item.put("lat", st.lat);
            item.put("durationMin", rs.durationMin);
            item.put("transfers", rs.transfers);
            item.put("tier", tier);
            item.put("sampleTrainNo", rs.lastTrainNo);
            reachable.add(item);
        }

        reachable.sort(Comparator.comparingInt(m -> ((Number) m.get("durationMin")).intValue()));

        String[] labels = {"≤ 1 小时", "1 ~ 2 小时", "2 ~ 4 小时", "4 ~ 6 小时", "6 小时以上"};
        String[] colors = {"#10b981", "#38bdf8", "#f59e0b", "#f97316", "#a855f7"};
        List<Map<String, Object>> tiers = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("tier", i);
            t.put("label", labels[i]);
            t.put("color", colors[i]);
            t.put("stationCount", tierCounts[i]);
            t.put("cityCount", tierCities.get(i).size());
            tiers.add(t);
        }

        result.put("totalStations", reachable.size());
        result.put("totalCities", allCities.size());
        result.put("tiers", tiers);
        result.put("reachable", reachable);
        return result;
    }

    private void populateCompareResult(
            Snapshot g,
            Map<String, Object> result,
            long originA,
            long originB,
            Map<Long, ReachState> reachA,
            Map<Long, ReachState> reachB) {

        Set<Long> allIds = new HashSet<>(reachA.keySet());
        allIds.addAll(reachB.keySet());

        int onlyA = 0, onlyB = 0, both = 0, aFaster = 0, bFaster = 0, tie = 0;
        List<Map<String, Object>> items = new ArrayList<>();

        for (Long sid : allIds) {
            if (sid == originA || sid == originB) continue;
            StationNode st = g.stations().get(sid);
            if (st == null) continue;
            ReachState ra = reachA.get(sid);
            ReachState rb = reachB.get(sid);

            String winner;
            int minDur;
            if (ra != null && rb == null) {
                winner = "A_ONLY";
                onlyA++;
                minDur = ra.durationMin;
            } else if (ra == null && rb != null) {
                winner = "B_ONLY";
                onlyB++;
                minDur = rb.durationMin;
            } else {
                both++;
                minDur = Math.min(ra.durationMin, rb.durationMin);
                int diff = ra.durationMin - rb.durationMin;
                if (Math.abs(diff) <= 10) {
                    winner = "TIE";
                    tie++;
                } else if (diff < 0) {
                    winner = "A_FASTER";
                    aFaster++;
                } else {
                    winner = "B_FASTER";
                    bFaster++;
                }
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("stationId", st.id);
            item.put("name", st.name);
            item.put("city", st.city);
            item.put("province", st.province);
            item.put("regionType", st.regionType);
            item.put("lon", st.lon);
            item.put("lat", st.lat);
            item.put("durationA", ra == null ? null : ra.durationMin);
            item.put("durationB", rb == null ? null : rb.durationMin);
            item.put("durationMin", minDur);
            item.put("winner", winner);
            items.add(item);
        }

        items.sort(Comparator.comparingInt(m -> ((Number) m.get("durationMin")).intValue()));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("onlyACount", onlyA);
        summary.put("onlyBCount", onlyB);
        summary.put("bothCount", both);
        summary.put("aFasterCount", aFaster);
        summary.put("bFasterCount", bFaster);
        summary.put("tieCount", tie);

        result.put("totalStations", items.size());
        result.put("compareSummary", summary);
        result.put("reachable", items);
    }

    private Map<Long, ReachState> runDijkstra(
            Snapshot g, long originId, int maxMinutes, boolean hsrOnly, int transferPenaltyMin) {

        Map<Long, List<FastEdge>> adj = hsrOnly ? g.fastHsrAdj() : g.fastAllAdj();
        Map<Long, ReachState> best = new HashMap<>();
        PriorityQueue<PqNode> pq = new PriorityQueue<>(Comparator.comparingInt(n -> n.durationMin));

        ReachState init = new ReachState(originId, 0, -1, "");
        best.put(originId, init);
        pq.add(new PqNode(originId, 0, -1));

        while (!pq.isEmpty()) {
            PqNode cur = pq.poll();
            ReachState curBest = best.get(cur.stationId);
            if (curBest != null && cur.durationMin > curBest.durationMin) {
                continue;
            }

            // 乘车边
            if (cur.transfers < 3) {
                int nextTransfers = cur.transfers + 1;
                int extra = cur.transfers < 0 ? 0 : transferPenaltyMin;
                for (FastEdge e : adj.getOrDefault(cur.stationId, List.of())) {
                    int nd = cur.durationMin + extra + e.durationMin();
                    if (nd > maxMinutes) continue;
                    ReachState old = best.get(e.toStationId());
                    if (old == null || nd < old.durationMin) {
                        best.put(e.toStationId(), new ReachState(e.toStationId(), nd, nextTransfers, e.trainNo()));
                        pq.add(new PqNode(e.toStationId(), nd, nextTransfers));
                    }
                }
            }

            // 枢纽/同城换乘边
            if (cur.transfers < 3) {
                for (TransferLink tl : g.transferMap().getOrDefault(cur.stationId, List.of())) {
                    int nd = cur.durationMin + tl.transferMin();
                    if (nd > maxMinutes) continue;
                    ReachState old = best.get(tl.targetStationId());
                    int nextT = Math.max(0, cur.transfers);
                    if (old == null || nd < old.durationMin) {
                        best.put(tl.targetStationId(), new ReachState(tl.targetStationId(), nd, nextT, "换乘"));
                        pq.add(new PqNode(tl.targetStationId(), nd, nextT));
                    }
                }
            }
        }
        return best;
    }

    private static int durationTier(int min) {
        if (min <= 60) return 0;
        if (min <= 120) return 1;
        if (min <= 240) return 2;
        if (min <= 360) return 3;
        return 4;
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

    private record ReachState(long stationId, int durationMin, int transfers, String lastTrainNo) {}
    private record PqNode(long stationId, int durationMin, int transfers) {}
}
