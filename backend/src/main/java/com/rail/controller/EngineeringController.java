package com.rail.controller;

import com.rail.service.ElevationProfileService;
import com.rail.service.MareyGraphService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 工程与调度高阶分析接口：列车运行图（马兰图 + 越行检测）与路线海拔桥隧纵剖面
 */
@RestController
@RequestMapping("/api/engineering")
public class EngineeringController {

    private final MareyGraphService mareyGraphService;
    private final ElevationProfileService elevationProfileService;

    public EngineeringController(
            MareyGraphService mareyGraphService,
            ElevationProfileService elevationProfileService) {
        this.mareyGraphService = mareyGraphService;
        this.elevationProfileService = elevationProfileService;
    }

    @GetMapping("/corridors")
    public List<Map<String, Object>> getPresetCorridors() {
        return mareyGraphService.getPresetCorridors();
    }

    @GetMapping("/marey")
    public Map<String, Object> getMareyGraph(
            @RequestParam long fromStationId,
            @RequestParam long toStationId,
            @RequestParam(required = false, defaultValue = "ALL") String direction,
            @RequestParam(required = false, defaultValue = "false") boolean hsrOnly) {
        return mareyGraphService.buildMareyGraph(fromStationId, toStationId, direction, hsrOnly);
    }

    @GetMapping("/profile/{trainNo}")
    public ResponseEntity<Map<String, Object>> getTrainProfile(@PathVariable String trainNo) {
        Map<String, Object> profile = elevationProfileService.buildTrainProfile(trainNo);
        if (profile == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(profile);
    }
}
