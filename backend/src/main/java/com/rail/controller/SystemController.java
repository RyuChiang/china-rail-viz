package com.rail.controller;

import com.rail.config.RailMapProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 系统状态与地图配置接口
 */
@RestController
@RequestMapping("/api/system")
public class SystemController {

    private final JdbcTemplate jdbcTemplate;
    private final RailMapProperties mapProperties;

    public SystemController(JdbcTemplate jdbcTemplate, RailMapProperties mapProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.mapProperties = mapProperties;
    }

    @GetMapping("/info")
    public Map<String, Object> getSystemInfo() {
        Map<String, Long> stats = new LinkedHashMap<>();
        stats.put("stations", queryCount("rail_station"));
        stats.put("lines", queryCount("rail_line"));
        stats.put("edges", queryCount("rail_edge"));
        stats.put("transferEdges", queryCount("rail_transfer_edge"));
        stats.put("trains", queryCount("rail_train"));
        stats.put("trainStops", queryCount("rail_train_stop"));

        String tiandituKey = mapProperties.getTiandituKey();
        boolean tiandituConfigured = tiandituKey != null && !tiandituKey.isBlank();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("appName", "全国多制式轨道交通融合路网分析与可视化系统");
        result.put("version", "V1.0");
        result.put("status", "UP");
        result.put("database", "SQLite");
        result.put("tiandituConfigured", tiandituConfigured);
        result.put("tiandituKey", tiandituKey == null ? "" : tiandituKey);
        result.put("stats", stats);
        return result;
    }

    private long queryCount(String tableName) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + tableName, Long.class);
        return count == null ? 0L : count;
    }
}
