package com.rail.controller;

import com.rail.service.IsochroneService;
import com.rail.service.RailGraphIndex;
import com.rail.service.TopologyService;
import com.rail.service.TransferPlanService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 路网分析接口：站点联想、联合换乘规划、等时圈可达性分析
 */
@RestController
@RequestMapping("/api/analysis")
public class AnalysisController {

    private final RailGraphIndex graphIndex;
    private final TransferPlanService transferPlanService;
    private final IsochroneService isochroneService;
    private final TopologyService topologyService;

    public AnalysisController(
            RailGraphIndex graphIndex,
            TransferPlanService transferPlanService,
            IsochroneService isochroneService,
            TopologyService topologyService) {
        this.graphIndex = graphIndex;
        this.transferPlanService = transferPlanService;
        this.isochroneService = isochroneService;
        this.topologyService = topologyService;
    }

    @GetMapping("/stations/suggest")
    public List<Map<String, Object>> suggestStations(
            @RequestParam(required = false, defaultValue = "") String keyword,
            @RequestParam(required = false, defaultValue = "12") int limit) {
        int clamped = Math.max(1, Math.min(30, limit));
        return graphIndex.suggestStations(keyword, clamped);
    }

    @GetMapping("/transfer")
    public Map<String, Object> planTransfer(
            @RequestParam long fromStationId,
            @RequestParam long toStationId,
            @RequestParam(required = false, defaultValue = "FASTEST") String strategy,
            @RequestParam(required = false, defaultValue = "") String departAfter,
            @RequestParam(required = false, defaultValue = "true") boolean allowCityTransfer,
            @RequestParam(required = false, defaultValue = "false") boolean hsrOnly) {
        return transferPlanService.planTransfer(
                fromStationId, toStationId, strategy, departAfter, allowCityTransfer, hsrOnly);
    }

    @GetMapping("/isochrone")
    public Map<String, Object> analyzeIsochrone(
            @RequestParam long originStationId,
            @RequestParam(required = false) Long compareStationId,
            @RequestParam(required = false, defaultValue = "6") int maxHours,
            @RequestParam(required = false, defaultValue = "false") boolean hsrOnly,
            @RequestParam(required = false, defaultValue = "25") int transferPenaltyMin) {
        return isochroneService.analyzeIsochrone(
                originStationId, compareStationId, maxHours, hsrOnly, transferPenaltyMin);
    }

    @GetMapping("/topology/hubs")
    public Map<String, Object> evaluateHubs(
            @RequestParam(required = false, defaultValue = "") String regionType,
            @RequestParam(required = false, defaultValue = "30") int topN) {
        return topologyService.evaluateHubs(regionType, topN);
    }

    @GetMapping("/topology/disrupt")
    public Map<String, Object> simulateDisruption(
            @RequestParam long blockedStationId,
            @RequestParam(required = false) Long fromStationId,
            @RequestParam(required = false) Long toStationId) {
        return topologyService.simulateDisruption(blockedStationId, fromStationId, toStationId);
    }
}
