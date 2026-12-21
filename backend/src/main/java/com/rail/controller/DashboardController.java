package com.rail.controller;

import com.rail.service.DashboardStatsService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 路网统计看板与数据导出接口
 */
@RestController
@RequestMapping("/api/stats")
public class DashboardController {

    private final DashboardStatsService dashboardStatsService;

    public DashboardController(DashboardStatsService dashboardStatsService) {
        this.dashboardStatsService = dashboardStatsService;
    }

    @GetMapping("/dashboard")
    public Map<String, Object> getDashboard(
            @RequestParam(required = false, defaultValue = "false") boolean refresh) {
        return dashboardStatsService.getDashboardStats(refresh);
    }

    @GetMapping("/export/stations")
    public ResponseEntity<byte[]> exportStations(
            @RequestParam(required = false, defaultValue = "") String regionType) {
        String csv = dashboardStatsService.exportStationsCsv(regionType);
        String suffix = regionType == null || regionType.isBlank() ? "ALL" : regionType.trim().toUpperCase();
        String filename = "rail_stations_" + suffix + ".csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv.getBytes(StandardCharsets.UTF_8));
    }
}
