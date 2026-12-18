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
        // 确保首次启动时 SQLite 数据目录存在
        new File("data").mkdirs();
        SpringApplication.run(RailApplication.class, args);
    }
}
