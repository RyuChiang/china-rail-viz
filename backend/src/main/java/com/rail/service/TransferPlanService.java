package com.rail.service;

import com.rail.service.RailGraphIndex.FastEdge;
import com.rail.service.RailGraphIndex.Snapshot;
import com.rail.service.RailGraphIndex.StationNode;
import com.rail.service.RailGraphIndex.StopPoint;
import com.rail.service.RailGraphIndex.TrainInfo;
import com.rail.service.RailGraphIndex.TrainStopRef;
import com.rail.service.RailGraphIndex.TransferLink;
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
 * 联合换乘规划服务（基于真实时刻表：直达 / 1 次换乘 / 2 次换乘 + 真实轨道贴合）
 */
@Service
public class TransferPlanService {

    private static final int SAME_STATION_MIN_WAIT = 20;
    private static final int MAX_TRANSFER_WAIT = 360;

    private final RailGraphIndex graphIndex;
    private final RailQueryService railQueryService;

    public TransferPlanService(RailGraphIndex graphIndex, RailQueryService railQueryService) {
        this.graphIndex = graphIndex;
        this.railQueryService = railQueryService;
    }

    public Map<String, Object> planTransfer(
            long fromStationId,
            long toStationId,
            String strategy,
            String departAfter,
            boolean allowCityTransfer,
            boolean hsrOnly) {

        Snapshot g = graphIndex.get();
        StationNode fromSt = g.stations().get(fromStationId);
        StationNode toSt = g.stations().get(toStationId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fromStation", stationSummary(fromSt));
        result.put("toStation", stationSummary(toSt));
        result.put("strategy", strategy == null || strategy.isBlank() ? "FASTEST" : strategy.toUpperCase());

        if (fromSt == null || toSt == null || fromStationId == toStationId) {
            result.put("plans", List.of());
            result.put("message", fromStationId == toStationId ? "起点站与终点站不能相同" : "未找到对应车站或该站暂无时刻表数据");
            return result;
        }

        int departAfterMin = RailGraphIndex.parseHHMM(departAfter);
        List<CandidatePlan> candidates = new ArrayList<>();

        // 1. 直达方案（0 换乘）
        List<RideLeg> directLegs = findDirectLegs(g, fromStationId, toStationId, hsrOnly, departAfterMin);
        directLegs.sort(Comparator.comparingInt((RideLeg l) -> l.durationMin)
                .thenComparingInt(l -> depOffset(l.depMin, departAfterMin)));
        for (int i = 0; i < Math.min(5, directLegs.size()); i++) {
            RideLeg leg = directLegs.get(i);
            candidates.add(new CandidatePlan(0, leg.durationMin, 0, List.of(leg), List.of()));
        }

        // 2. 1 次换乘方案
        candidates.addAll(findOneTransferPlans(g, fromStationId, toStationId, hsrOnly, allowCityTransfer, departAfterMin));

        // 3. 若直达 + 1 换乘不足 2 条，自动尝试 2 次换乘兜底
        if (candidates.size() < 2) {
            candidates.addAll(findTwoTransferPlans(g, fromStationId, toStationId, hsrOnly, allowCityTransfer, departAfterMin));
        }

        boolean fewestFirst = "FEWEST_TRANSFERS".equalsIgnoreCase(strategy);
        candidates.sort((a, b) -> {
            if (fewestFirst && a.transfers != b.transfers) {
                return Integer.compare(a.transfers, b.transfers);
            }
            if (a.totalDurationMin != b.totalDurationMin) {
                return Integer.compare(a.totalDurationMin, b.totalDurationMin);
            }
            return Integer.compare(a.transfers, b.transfers);
        });

        // 去重并取 Top 8，再按需拼接真实轨道坐标
        List<Map<String, Object>> plans = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (CandidatePlan cp : candidates) {
            String sig = cp.signature();
            if (!seen.add(sig)) continue;
            plans.add(materializePlan(g, cp, plans.size() + 1));
            if (plans.size() >= 8) break;
        }

        result.put("plans", plans);
        if (plans.isEmpty()) {
            result.put("message", hsrOnly
                    ? "未找到仅限高铁/动车的换乘方案，建议取消“仅高铁动车”限制再试"
                    : "当前两站之间暂无可达的列车换乘方案");
        }
        return result;
    }

    private List<RideLeg> findDirectLegs(
            Snapshot g, long fromId, long toId, boolean hsrOnly, int departAfterMin) {
        List<RideLeg> legs = new ArrayList<>();
        for (TrainStopRef ref : g.stationToTrains().getOrDefault(fromId, List.of())) {
            TrainInfo info = g.trains().get(ref.trainId());
            if (hsrOnly && !info.isHsr()) continue;
            List<StopPoint> stops = g.trainStops().get(ref.trainId());
            StopPoint pFrom = stops.get(ref.stopIndex());
            if (departAfterMin >= 0 && (pFrom.depMin() % 1440) < departAfterMin) {
                continue;
            }
            for (int j = ref.stopIndex() + 1; j < stops.size(); j++) {
                if (stops.get(j).stationId() == toId) {
                    StopPoint pTo = stops.get(j);
                    int dur = pTo.arrMin() - pFrom.depMin();
                    if (dur >= 1 && dur <= 4320) {
                        legs.add(new RideLeg(info, ref.stopIndex(), j, fromId, toId,
                                pFrom.depStr(), pTo.arrStr(), pFrom.depMin(), pTo.arrMin(), dur));
                    }
                    break;
                }
            }
        }
        return legs;
    }

    private List<CandidatePlan> findOneTransferPlans(
            Snapshot g, long fromId, long toId,
            boolean hsrOnly, boolean allowCityTransfer, int departAfterMin) {

        // A. 从终点反向扫描：哪些中转站 M 可以直达 toId
        Map<Long, List<RideLeg>> toLegsByMid = new HashMap<>();
        for (TrainStopRef ref : g.stationToTrains().getOrDefault(toId, List.of())) {
            TrainInfo info = g.trains().get(ref.trainId());
            if (hsrOnly && !info.isHsr()) continue;
            List<StopPoint> stops = g.trainStops().get(ref.trainId());
            StopPoint pTo = stops.get(ref.stopIndex());
            for (int i = 0; i < ref.stopIndex(); i++) {
                StopPoint pMid = stops.get(i);
                long midId = pMid.stationId();
                if (midId == fromId || midId == toId) continue;
                int dur = pTo.arrMin() - pMid.depMin();
                if (dur >= 1 && dur <= 3600) {
                    toLegsByMid.computeIfAbsent(midId, k -> new ArrayList<>())
                            .add(new RideLeg(info, i, ref.stopIndex(), midId, toId,
                                    pMid.depStr(), pTo.arrStr(), pMid.depMin(), pTo.arrMin(), dur));
                }
            }
        }
        if (toLegsByMid.isEmpty()) return List.of();

        // 对每个中转站的第二段按耗时截断，避免热门大站组合爆炸
        for (List<RideLeg> list : toLegsByMid.values()) {
            list.sort(Comparator.comparingInt(l -> l.durationMin));
            if (list.size() > 14) {
                list.subList(14, list.size()).clear();
            }
        }

        // B. 从起点正向扫描：收集可与 toLegsByMid 衔接的第一段
        Map<Long, List<RideLeg>> fromLegsByMid = new HashMap<>();
        for (TrainStopRef ref : g.stationToTrains().getOrDefault(fromId, List.of())) {
            TrainInfo info = g.trains().get(ref.trainId());
            if (hsrOnly && !info.isHsr()) continue;
            List<StopPoint> stops = g.trainStops().get(ref.trainId());
            StopPoint pFrom = stops.get(ref.stopIndex());
            if (departAfterMin >= 0 && (pFrom.depMin() % 1440) < departAfterMin) {
                continue;
            }
            for (int j = ref.stopIndex() + 1; j < stops.size(); j++) {
                StopPoint pMid = stops.get(j);
                long midId = pMid.stationId();
                if (midId == toId || midId == fromId) continue;
                boolean reachable = toLegsByMid.containsKey(midId);
                if (!reachable && allowCityTransfer) {
                    for (TransferLink tl : g.transferMap().getOrDefault(midId, List.of())) {
                        if (toLegsByMid.containsKey(tl.targetStationId())) {
                            reachable = true;
                            break;
                        }
                    }
                }
                if (!reachable) continue;
                int dur = pMid.arrMin() - pFrom.depMin();
                if (dur >= 1 && dur <= 3600) {
                    fromLegsByMid.computeIfAbsent(midId, k -> new ArrayList<>())
                            .add(new RideLeg(info, ref.stopIndex(), j, fromId, midId,
                                    pFrom.depStr(), pMid.arrStr(), pFrom.depMin(), pMid.arrMin(), dur));
                }
            }
        }

        List<CandidatePlan> results = new ArrayList<>();
        for (Map.Entry<Long, List<RideLeg>> entry : fromLegsByMid.entrySet()) {
            long mid1 = entry.getKey();
            List<RideLeg> firsts = entry.getValue();
            firsts.sort(Comparator.comparingInt(l -> l.durationMin));
            if (firsts.size() > 12) {
                firsts = firsts.subList(0, 12);
            }

            // 同站换乘
            List<RideLeg> sameSeconds = toLegsByMid.get(mid1);
            if (sameSeconds != null) {
                CandidatePlan best = matchBestPair(firsts, sameSeconds, SAME_STATION_MIN_WAIT, null);
                if (best != null) results.add(best);
            }

            // 同城/跨站换乘
            if (allowCityTransfer) {
                for (TransferLink tl : g.transferMap().getOrDefault(mid1, List.of())) {
                    List<RideLeg> crossSeconds = toLegsByMid.get(tl.targetStationId());
                    if (crossSeconds == null) continue;
                    TransferStep step = new TransferStep(mid1, tl.targetStationId(), tl.transferMin(), tl.note(), tl.cityTransfer());
                    CandidatePlan best = matchBestPair(firsts, crossSeconds, tl.transferMin(), step);
                    if (best != null) results.add(best);
                }
            }
        }
        return results;
    }

    private CandidatePlan matchBestPair(
            List<RideLeg> firsts, List<RideLeg> seconds, int minWait, TransferStep transferStep) {
        CandidatePlan best = null;
        for (RideLeg l1 : firsts) {
            int arrMod = l1.arrMin % 1440;
            for (RideLeg l2 : seconds) {
                if (l1.train.id() == l2.train.id()) continue;
                int depMod = l2.depMin % 1440;
                int wait = depMod - arrMod;
                if (wait < minWait) {
                    wait += 1440;
                }
                if (wait > MAX_TRANSFER_WAIT) continue;
                int total = l1.durationMin + wait + l2.durationMin;
                if (best == null || total < best.totalDurationMin) {
                    TransferStep step = transferStep != null
                            ? new TransferStep(transferStep.fromId, transferStep.toId, wait, transferStep.note, transferStep.cityTransfer)
                            : new TransferStep(l1.toStationId, l2.fromStationId, wait, "同站换乘", false);
                    best = new CandidatePlan(1, total, wait, List.of(l1, l2), List.of(step));
                }
            }
        }
        return best;
    }

    /**
     * 2 次换乘兜底：先在压缩图上找最短 3 跳路径，再匹配对应真实车次
     */
    private List<CandidatePlan> findTwoTransferPlans(
            Snapshot g, long fromId, long toId,
            boolean hsrOnly, boolean allowCityTransfer, int departAfterMin) {

        Map<Long, List<FastEdge>> adj = hsrOnly ? g.fastHsrAdj() : g.fastAllAdj();
        Map<Long, Integer> dist = new HashMap<>();
        Map<Long, Long> prevNode = new HashMap<>();
        Map<Long, Integer> hops = new HashMap<>();
        PriorityQueue<long[]> pq = new PriorityQueue<>(Comparator.comparingLong(a -> a[1]));

        dist.put(fromId, 0);
        hops.put(fromId, 0);
        pq.add(new long[]{fromId, 0, 0});

        while (!pq.isEmpty()) {
            long[] cur = pq.poll();
            long u = cur[0];
            int d = (int) cur[1];
            int h = (int) cur[2];
            if (u == toId) break;
            if (d > dist.getOrDefault(u, Integer.MAX_VALUE)) continue;
            if (h >= 3) continue;

            for (FastEdge e : adj.getOrDefault(u, List.of())) {
                int nd = d + e.durationMin() + (h > 0 ? 30 : 0);
                if (nd < dist.getOrDefault(e.toStationId(), Integer.MAX_VALUE)) {
                    dist.put(e.toStationId(), nd);
                    prevNode.put(e.toStationId(), u);
                    hops.put(e.toStationId(), h + 1);
                    pq.add(new long[]{e.toStationId(), nd, h + 1});
                }
            }
            if (allowCityTransfer && h > 0 && h < 3) {
                for (TransferLink tl : g.transferMap().getOrDefault(u, List.of())) {
                    int nd = d + tl.transferMin();
                    if (nd < dist.getOrDefault(tl.targetStationId(), Integer.MAX_VALUE)) {
                        dist.put(tl.targetStationId(), nd);
                        prevNode.put(tl.targetStationId(), u);
                        hops.put(tl.targetStationId(), h);
                        pq.add(new long[]{tl.targetStationId(), nd, h});
                    }
                }
            }
        }

        if (!prevNode.containsKey(toId)) return List.of();
        List<Long> chain = new ArrayList<>();
        long cur = toId;
        while (cur != fromId) {
            chain.add(cur);
            Long p = prevNode.get(cur);
            if (p == null) return List.of();
            cur = p;
        }
        chain.add(fromId);
        Collections.reverse(chain);

        List<RideLeg> legs = new ArrayList<>();
        List<TransferStep> transfers = new ArrayList<>();
        int totalDur = 0;
        int totalWait = 0;

        for (int i = 0; i < chain.size() - 1; i++) {
            long u = chain.get(i);
            long v = chain.get(i + 1);
            List<RideLeg> segLegs = findDirectLegs(g, u, v, hsrOnly, i == 0 ? departAfterMin : -1);
            if (segLegs.isEmpty()) {
                // 检查是否为同城换乘边
                TransferLink found = null;
                for (TransferLink tl : g.transferMap().getOrDefault(u, List.of())) {
                    if (tl.targetStationId() == v) {
                        found = tl;
                        break;
                    }
                }
                if (found == null) return List.of();
                transfers.add(new TransferStep(u, v, found.transferMin(), found.note(), found.cityTransfer()));
                totalDur += found.transferMin();
                totalWait += found.transferMin();
                continue;
            }
            segLegs.sort(Comparator.comparingInt(l -> l.durationMin));
            RideLeg chosen = segLegs.get(0);
            if (!legs.isEmpty() && transfers.size() < legs.size()) {
                RideLeg prev = legs.get(legs.size() - 1);
                int wait = (chosen.depMin % 1440) - (prev.arrMin % 1440);
                if (wait < SAME_STATION_MIN_WAIT) wait += 1440;
                if (wait > 720) wait = 45;
                transfers.add(new TransferStep(prev.toStationId, chosen.fromStationId, wait, "站内中转", false));
                totalDur += wait;
                totalWait += wait;
            }
            legs.add(chosen);
            totalDur += chosen.durationMin;
        }

        if (legs.size() < 2) return List.of();
        return List.of(new CandidatePlan(legs.size() - 1, totalDur, totalWait, legs, transfers));
    }

    private Map<String, Object> materializePlan(Snapshot g, CandidatePlan cp, int rank) {
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("rank", rank);
        plan.put("transfers", cp.transfers);
        plan.put("totalDurationMin", cp.totalDurationMin);
        plan.put("totalWaitMin", cp.totalWaitMin);

        List<Map<String, Object>> segments = new ArrayList<>();
        for (int i = 0; i < cp.legs.size(); i++) {
            RideLeg leg = cp.legs.get(i);
            StationNode stFrom = g.stations().get(leg.fromStationId);
            StationNode stTo = g.stations().get(leg.toStationId);
            List<StopPoint> allStops = g.trainStops().get(leg.train.id());
            List<Long> stopIds = new ArrayList<>(leg.toIdx - leg.fromIdx + 1);
            for (int k = leg.fromIdx; k <= leg.toIdx; k++) {
                stopIds.add(allStops.get(k).stationId());
            }
            List<double[]> routeCoords = railQueryService.buildRouteCoordsByStationIds(
                    stopIds, g.stationCoords(), leg.train.trainType());

            Map<String, Object> seg = new LinkedHashMap<>();
            seg.put("kind", "RIDE");
            seg.put("legIndex", i);
            seg.put("trainNo", leg.train.trainNo());
            seg.put("trainType", leg.train.trainType());
            seg.put("fromStationId", leg.fromStationId);
            seg.put("fromStationName", stFrom.name);
            seg.put("fromLon", stFrom.lon);
            seg.put("fromLat", stFrom.lat);
            seg.put("toStationId", leg.toStationId);
            seg.put("toStationName", stTo.name);
            seg.put("toLon", stTo.lon);
            seg.put("toLat", stTo.lat);
            seg.put("departTime", leg.depStr);
            seg.put("arriveTime", leg.arrStr);
            seg.put("durationMin", leg.durationMin);
            seg.put("stopCount", leg.toIdx - leg.fromIdx);
            seg.put("routeCoords", routeCoords);
            segments.add(seg);

            if (i < cp.transferSteps.size()) {
                TransferStep ts = cp.transferSteps.get(i);
                StationNode tFrom = g.stations().get(ts.fromId);
                StationNode tTo = g.stations().get(ts.toId);
                Map<String, Object> tSeg = new LinkedHashMap<>();
                tSeg.put("kind", "TRANSFER");
                tSeg.put("fromStationId", ts.fromId);
                tSeg.put("fromStationName", tFrom.name);
                tSeg.put("fromLon", tFrom.lon);
                tSeg.put("fromLat", tFrom.lat);
                tSeg.put("toStationId", ts.toId);
                tSeg.put("toStationName", tTo.name);
                tSeg.put("toLon", tTo.lon);
                tSeg.put("toLat", tTo.lat);
                tSeg.put("waitMin", ts.waitMin);
                tSeg.put("cityTransfer", ts.cityTransfer);
                tSeg.put("note", ts.note);
                segments.add(tSeg);
            }
        }
        plan.put("segments", segments);
        return plan;
    }

    private static int depOffset(int depMin, int departAfterMin) {
        if (departAfterMin < 0) return depMin % 1440;
        int d = (depMin % 1440) - departAfterMin;
        return d < 0 ? d + 1440 : d;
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

    private record RideLeg(
            TrainInfo train, int fromIdx, int toIdx,
            long fromStationId, long toStationId,
            String depStr, String arrStr, int depMin, int arrMin, int durationMin
    ) {}

    private record TransferStep(long fromId, long toId, int waitMin, String note, boolean cityTransfer) {}

    private record CandidatePlan(
            int transfers, int totalDurationMin, int totalWaitMin,
            List<RideLeg> legs, List<TransferStep> transferSteps
    ) {
        String signature() {
            StringBuilder sb = new StringBuilder();
            for (RideLeg l : legs) {
                sb.append(l.train.trainNo()).append(':').append(l.fromStationId).append('-').append(l.toStationId).append('|');
            }
            return sb.toString();
        }
    }
}
