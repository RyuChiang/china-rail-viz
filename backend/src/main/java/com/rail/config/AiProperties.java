package com.rail.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * AI 助手模型配置（兼容 OpenAI Chat Completions 接口，如智谱 BigModel、硅基流动、Ollama 等）
 */
@Data
@Component
@ConfigurationProperties(prefix = "rail.ai")
public class AiProperties {

    private String baseUrl = "https://open.bigmodel.cn/api/paas/v4";
    private String apiKey = "";
    private String model = "glm-4-flash";
    private int timeoutSec = 45;

    public boolean isLlmConfigured() {
        boolean hasKey = apiKey != null && !apiKey.isBlank();
        boolean isLocalOllama = baseUrl != null
                && (baseUrl.contains("localhost:11434") || baseUrl.contains("127.0.0.1:11434"));
        return hasKey || isLocalOllama;
    }
}
