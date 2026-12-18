package com.rail.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 地图服务配置属性
 */
@ConfigurationProperties(prefix = "rail.map")
public class RailMapProperties {

    private String tiandituKey = "";

    public String getTiandituKey() {
        return tiandituKey;
    }

    public void setTiandituKey(String tiandituKey) {
        this.tiandituKey = tiandituKey == null ? "" : tiandituKey.trim();
    }
}
