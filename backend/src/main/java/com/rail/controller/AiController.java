package com.rail.controller;

import com.rail.service.AiAssistantService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * AI 路网问答与地图联动接口（支持 LLM Function Calling 与本地规则双模式）
 */
@RestController
@RequestMapping("/api/ai")
public class AiController {

    private final AiAssistantService aiAssistantService;

    public AiController(AiAssistantService aiAssistantService) {
        this.aiAssistantService = aiAssistantService;
    }

    @GetMapping("/status")
    public Map<String, Object> getStatus() {
        return aiAssistantService.getStatus();
    }

    @PostMapping("/chat")
    public Map<String, Object> chat(@RequestBody Map<String, String> body) {
        String message = body != null ? body.getOrDefault("message", "") : "";
        return aiAssistantService.chat(message);
    }
}
