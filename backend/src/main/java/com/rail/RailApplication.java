package com.rail;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

import java.io.File;

/**
 * 全国多制式轨道交通融合路网分析与可视化系统后端启动类
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class RailApplication {

    public static void main(String[] args) {
        // 避免本机 IPv6 路由不通导致外部 HTTPS 接口（如智谱 AI / DEM 瓦片）超时
        System.setProperty("java.net.preferIPv4Stack", "true");
        // 确保首次启动时 SQLite 数据目录存在
        new File("data").mkdirs();
        SpringApplication.run(RailApplication.class, args);
    }
}
