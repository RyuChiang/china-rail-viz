package com.rail.controller;

import com.rail.service.RailQueryService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * 地图全网矢量数据接口
 */
@RestController
@RequestMapping("/api/map")
public class MapDataController {

    private final RailQueryService railQueryService;

    public MapDataController(RailQueryService railQueryService) {
        this.railQueryService = railQueryService;
    }

    @GetMapping("/network")
    public Map<String, Object> getNetwork() {
        return railQueryService.getNetworkData();
    }

    @GetMapping(value = "/osm-overlay", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> getOsmOverlay(
            @RequestParam(defaultValue = "trunk") String level,
            @RequestParam(required = false) Double minLon,
            @RequestParam(required = false) Double minLat,
            @RequestParam(required = false) Double maxLon,
            @RequestParam(required = false) Double maxLat,
            @RequestParam(defaultValue = "false") boolean includeUrban) {
        if ("detail".equalsIgnoreCase(level)
                && minLon != null && minLat != null && maxLon != null && maxLat != null) {
            String geo = railQueryService.queryOsmSegmentsInBbox(
                    minLon, minLat, maxLon, maxLat, includeUrban, 25000);
            return ResponseEntity.ok(geo);
        }

        Path overlayPath = Path.of("data", "osm_rail_trunk.geojson");
        if (Files.exists(overlayPath)) {
            try {
                return ResponseEntity.ok(Files.readString(overlayPath, StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // 降级返回空集合
            }
        }
        return ResponseEntity.ok("{\"type\":\"FeatureCollection\",\"features\":[]}");
    }

    @GetMapping(value = "/osm-meta", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> getOsmMeta() {
        Path metaPath = Path.of("data", "osm_meta.json");
        if (Files.exists(metaPath)) {
            try {
                return ResponseEntity.ok(Files.readString(metaPath, StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // 降级返回空元信息
            }
        }
        return ResponseEntity.ok("{\"coveredRegions\":[],\"trunkCount\":0,\"detailCount\":0}");
    }
}
