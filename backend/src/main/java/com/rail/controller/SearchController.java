package com.rail.controller;

import com.rail.service.RailQueryService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 车次与站点双向检索接口
 */
@RestController
@RequestMapping("/api")
public class SearchController {

    private final RailQueryService railQueryService;

    public SearchController(RailQueryService railQueryService) {
        this.railQueryService = railQueryService;
    }

    @GetMapping("/trains")
    public List<Map<String, Object>> searchTrains(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String trainType,
            @RequestParam(required = false) String regionType) {
        return railQueryService.searchTrains(keyword, trainType, regionType);
    }

    @GetMapping("/trains/{trainNo}")
    public ResponseEntity<Map<String, Object>> getTrainDetail(@PathVariable String trainNo) {
        Map<String, Object> detail = railQueryService.getTrainDetail(trainNo);
        if (detail == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(detail);
    }

    @GetMapping("/stations")
    public List<Map<String, Object>> searchStations(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String transportMode,
            @RequestParam(required = false) String regionType) {
        return railQueryService.searchStations(keyword, transportMode, regionType);
    }

    @GetMapping("/stations/{id}/detail")
    public ResponseEntity<Map<String, Object>> getStationDetail(@PathVariable long id) {
        Map<String, Object> detail = railQueryService.getStationDetail(id);
        if (detail == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(detail);
    }
}
