package com.rail.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rail.config.AiProperties;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 双模式 AI 路网助手：
 * 1. 已配置任意 OpenAI 兼容 API Key（智谱 glm-4-flash、硅基流动、本地 Ollama 等）时，使用 Function Calling；
 * 2. 未配置 Key 时，自动降级为「本地规则意图解析」，零成本查询真实数据库并联动地图。
 */
@Service
public class AiAssistantService {

    private static final Pattern TRAIN_NO_PATTERN =
            Pattern.compile("\\b(THSR-\\d+|TRA-\\d+|[GDCTKZYNVS]\\d{1,5})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRANSFER_PATTERN =
            Pattern.compile("(?:从)?([\\u4e00-\\u9fa5]{2,10}?)(?:出发)?(?:到|去|至|前往)([\\u4e00-\\u9fa5]{2,10}?)(?:怎么|换乘|坐车|路线|最快|少换乘|高铁|动车|车次|$)");
    private static final Pattern ISOCHRONE_PATTERN =
            Pattern.compile("(?:从)?([\\u4e00-\\u9fa5]{2,10}?)(?:出发)?\\s*(\\d{1,2}|[一二两三四五六七八])\\s*(?:小时|h|H).*?(?:到哪|去哪|能去|能到|可达|等时圈|范围|城市|哪些)");
    private static final Pattern MAREY_PATTERN =
            Pattern.compile("(?:从)?([\\u4e00-\\u9fa5]{2,10}?)(?:到|至|↔|-)([\\u4e00-\\u9fa5]{2,10}?)(?:的)?(?:列车)?运行图");
    private static final Pattern DISRUPT_PATTERN =
            Pattern.compile("(?:封锁|中断|停运|断开|关闭)\\s*([\\u4e00-\\u9fa5]{2,10}?)(?:站)?(?:会|影响|波及|怎么样|什么|吗|$)");

    private final AiProperties aiProperties;
    private final RailQueryService railQueryService;
    private final RailGraphIndex graphIndex;
    private final TransferPlanService transferPlanService;
    private final IsochroneService isochroneService;
    private final TopologyService topologyService;
    private final ElevationProfileService elevationProfileService;
    private final MareyGraphService mareyGraphService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public AiAssistantService(
            AiProperties aiProperties,
            RailQueryService railQueryService,
            RailGraphIndex graphIndex,
            TransferPlanService transferPlanService,
            IsochroneService isochroneService,
            TopologyService topologyService,
            ElevationProfileService elevationProfileService,
            MareyGraphService mareyGraphService,
            ObjectMapper objectMapper) {
        this.aiProperties = aiProperties;
        this.railQueryService = railQueryService;
        this.graphIndex = graphIndex;
        this.transferPlanService = transferPlanService;
        this.isochroneService = isochroneService;
        this.topologyService = topologyService;
        this.elevationProfileService = elevationProfileService;
        this.mareyGraphService = mareyGraphService;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public Map<String, Object> getStatus() {
        Map<String, Object> res = new LinkedHashMap<>();
        boolean configured = aiProperties.isLlmConfigured();
        res.put("llmConfigured", configured);
        res.put("mode", configured ? "LLM" : "LOCAL");
        res.put("model", configured ? aiProperties.getModel() : "本地规则意图解析");
        res.put("baseUrl", configured ? aiProperties.getBaseUrl() : "");
        return res;
    }

    public Map<String, Object> chat(String message) {
        String text = message == null ? "" : message.trim();
        if (text.isEmpty()) {
            return buildResponse("LOCAL", "请输入问题，例如：「Z21 海拔剖面」「成都东到上海虹桥换乘」「北京南 4 小时等时圈」。", null);
        }

        if (aiProperties.isLlmConfigured()) {
            try {
                return chatWithLlm(text);
            } catch (Exception e) {
                Map<String, Object> fallback = chatWithLocalRules(text);
                String prefix = "（云端模型调用失败：" + e.getMessage() + "，已自动切换为本地规则解析）\n\n";
                fallback.put("reply", prefix + fallback.get("reply"));
                return fallback;
            }
        }
        return chatWithLocalRules(text);
    }

    // ==================== 1. 云端 LLM Function Calling 模式 ====================

    private Map<String, Object> chatWithLlm(String userMessage) throws Exception {
        String endpoint = normalizeBaseUrl(aiProperties.getBaseUrl()) + "/chat/completions";

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of(
                "role", "system",
                "content", "你是全国多制式轨道交通可视化平台的智能 Agent 助手。你可以直接调用工具操控前端地图和底部图表（包括高亮车次、展开海拔桥隧纵剖面、绘制换乘路线、生成等时圈、展示两站之间的列车运行图、评估枢纽排行、模拟站点中断）。"
                        + "回答必须基于工具返回的真实数据，使用简洁的简体中文。不要向用户索要日期，本系统基于全国常年运行时刻表。遇到需求时直接调用工具，不要说自己无法展示图表。"
        ));
        messages.add(Map.of("role", "user", "content", userMessage));

        List<Map<String, Object>> tools = buildToolDefinitions();
        Map<String, Object> lastAction = null;
        String lastToolSummary = null;

        for (int round = 0; round < 2; round++) {
            Map<String, Object> reqBody = new LinkedHashMap<>();
            reqBody.put("model", aiProperties.getModel());
            reqBody.put("messages", messages);
            reqBody.put("tools", tools);
            reqBody.put("tool_choice", "auto");
            reqBody.put("temperature", 0.2);

            String respJson;
            try {
                respJson = postJson(endpoint, objectMapper.writeValueAsString(reqBody));
            } catch (Exception ex) {
                if (lastToolSummary != null) {
                    return buildResponse("LLM", lastToolSummary, lastAction);
                }
                throw ex;
            }
            JsonNode root = objectMapper.readTree(respJson);
            JsonNode msgNode = root.path("choices").path(0).path("message");
            JsonNode toolCalls = msgNode.path("tool_calls");

            if (toolCalls.isArray() && !toolCalls.isEmpty()) {
                Map<String, Object> assistantMsg = objectMapper.convertValue(msgNode, new TypeReference<>() {});
                messages.add(assistantMsg);

                for (JsonNode tc : toolCalls) {
                    String callId = tc.path("id").asText();
                    String fnName = tc.path("function").path("name").asText();
                    String argsRaw = tc.path("function").path("arguments").asText("{}");
                    JsonNode argsNode = objectMapper.readTree(argsRaw.isBlank() ? "{}" : argsRaw);

                    ToolResult result = executeTool(fnName, argsNode);
                    lastToolSummary = result.summaryForLlm;
                    if (result.action != null) {
                        lastAction = result.action;
                    }
                    Map<String, Object> toolMsg = new LinkedHashMap<>();
                    toolMsg.put("role", "tool");
                    toolMsg.put("tool_call_id", callId);
                    toolMsg.put("content", result.summaryForLlm);
                    messages.add(toolMsg);
                }
                continue;
            }

            String reply = msgNode.path("content").asText("已完成查询。").trim();
            return buildResponse("LLM", reply, lastAction);
        }

        return buildResponse("LLM", lastToolSummary != null ? lastToolSummary : "已为你执行相关路网分析，请查看地图高亮结果。", lastAction);
    }

    private String postJson(String url, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(Math.max(10, aiProperties.getTimeoutSec())))
                .header("Content-Type", "application/json");
        if (aiProperties.getApiKey() != null && !aiProperties.getApiKey().isBlank()) {
            builder.header("Authorization", "Bearer " + aiProperties.getApiKey().trim());
        }
        HttpRequest req = builder.POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + resp.statusCode());
        }
        return resp.body();
    }

    private String normalizeBaseUrl(String baseUrl) {
        String b = (baseUrl == null || baseUrl.isBlank())
                ? "https://open.bigmodel.cn/api/paas/v4"
                : baseUrl.trim();
        return b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    private List<Map<String, Object>> buildToolDefinitions() {
        return List.of(
                toolDef("search_train", "查询指定车次的时刻表、全程里程和历时",
                        Map.of("trainNo", propStr("车次号，如 G1、Z21、D1921、THSR-0803")),
                        List.of("trainNo")),
                toolDef("get_elevation_profile", "分析指定车次沿线的海拔起伏与桥梁/隧道工程纵剖面",
                        Map.of("trainNo", propStr("车次号，如 D1921、Z21、D87")),
                        List.of("trainNo")),
                toolDef("get_marey_graph", "生成并直接在底部展开两个车站之间的列车运行图（含快车越行检测）",
                        Map.of(
                                "fromStation", propStr("走廊起点站名，如 北京南、成都东、郑州东"),
                                "toStation", propStr("走廊终点站名，如 上海虹桥、重庆北、武汉"),
                                "hsrOnly", Map.of("type", "boolean", "description", "是否仅限高铁/动车")
                        ),
                        List.of("fromStation", "toStation")),
                toolDef("plan_transfer", "规划两个车站之间的直达或换乘路线",
                        Map.of(
                                "fromStation", propStr("出发站名，如 成都东、北京南"),
                                "toStation", propStr("到达站名，如 上海虹桥、广州南"),
                                "hsrOnly", Map.of("type", "boolean", "description", "是否仅限高铁/动车")
                        ),
                        List.of("fromStation", "toStation")),
                toolDef("calc_isochrone", "计算从某车站出发在指定小时内可达的车站与城市等时圈",
                        Map.of(
                                "originStation", propStr("出发站名，如 北京南、上海虹桥"),
                                "maxHours", Map.of("type", "integer", "description", "时间上限（小时），1~8"),
                                "hsrOnly", Map.of("type", "boolean", "description", "是否仅限高铁/动车")
                        ),
                        List.of("originStation", "maxHours")),
                toolDef("evaluate_hubs", "评估路网核心枢纽拓扑重要性排行（介数中心性 + 车次频次）",
                        Map.of(
                                "regionType", propStr("区域过滤：空为全网，MAINLAND/HK/MO/TW/LA"),
                                "topN", Map.of("type", "integer", "description", "返回前 N 个枢纽，默认 15")
                        ),
                        List.of()),
                toolDef("simulate_disrupt", "模拟封锁某座车站后波及多少趟车次和关联站",
                        Map.of("blockedStation", propStr("被封锁的车站名，如 郑州东、长沙南")),
                        List.of("blockedStation"))
        );
    }

    private Map<String, Object> toolDef(String name, String desc, Map<String, Object> props, List<String> required) {
        return Map.of(
                "type", "function",
                "function", Map.of(
                        "name", name,
                        "description", desc,
                        "parameters", Map.of(
                                "type", "object",
                                "properties", props,
                                "required", required
                        )
                )
        );
    }

    private Map<String, Object> propStr(String desc) {
        return Map.of("type", "string", "description", desc);
    }

    private ToolResult executeTool(String fnName, JsonNode args) {
        return switch (fnName) {
            case "search_train" -> runSearchTrain(args.path("trainNo").asText(""));
            case "get_elevation_profile" -> runProfile(args.path("trainNo").asText(""));
            case "get_marey_graph" -> runMarey(
                    args.path("fromStation").asText(""),
                    args.path("toStation").asText(""),
                    args.path("hsrOnly").asBoolean(false));
            case "plan_transfer" -> runTransfer(
                    args.path("fromStation").asText(""),
                    args.path("toStation").asText(""),
                    args.path("hsrOnly").asBoolean(false));
            case "calc_isochrone" -> runIsochrone(
                    args.path("originStation").asText(""),
                    args.path("maxHours").asInt(4),
                    args.path("hsrOnly").asBoolean(false));
            case "evaluate_hubs" -> runEvaluateHubs(
                    args.path("regionType").asText(""),
                    args.path("topN").asInt(15));
            case "simulate_disrupt" -> runDisrupt(args.path("blockedStation").asText(""));
            default -> new ToolResult("未知工具：" + fnName, null);
        };
    }

    // ==================== 2. 本地规则意图解析兜底模式 ====================

    private Map<String, Object> chatWithLocalRules(String text) {
        // 1) 枢纽中断仿真
        Matcher disruptM = DISRUPT_PATTERN.matcher(text);
        if (disruptM.find()) {
            ToolResult r = runDisrupt(disruptM.group(1));
            return buildResponse("LOCAL", r.summaryForLlm, r.action);
        }

        // 2) 枢纽拓扑排行
        if (text.contains("枢纽") && (text.contains("排行") || text.contains("排名") || text.contains("哪些") || text.contains("核心") || text.contains("重要"))) {
            String region = "";
            if (text.contains("台湾")) region = "TW";
            else if (text.contains("香港")) region = "HK";
            else if (text.contains("大陆")) region = "MAINLAND";
            ToolResult r = runEvaluateHubs(region, 15);
            return buildResponse("LOCAL", r.summaryForLlm, r.action);
        }

        // 3) 等时圈
        Matcher isoM = ISOCHRONE_PATTERN.matcher(text);
        if (isoM.find()) {
            int hours = parseHourToken(isoM.group(2));
            boolean hsrOnly = text.contains("高铁") || text.contains("动车");
            ToolResult r = runIsochrone(isoM.group(1), hours, hsrOnly);
            return buildResponse("LOCAL", r.summaryForLlm, r.action);
        }

        // 3.5) 列车运行图
        Matcher mareyM = MAREY_PATTERN.matcher(text);
        if (mareyM.find()) {
            boolean hsrOnly = text.contains("高铁") || text.contains("动车");
            ToolResult r = runMarey(mareyM.group(1), mareyM.group(2), hsrOnly);
            return buildResponse("LOCAL", r.summaryForLlm, r.action);
        }

        // 4) 联合换乘
        Matcher trM = TRANSFER_PATTERN.matcher(text);
        if (trM.find() && !text.contains("等时圈") && !text.contains("小时") && !text.contains("哪")) {
            boolean hsrOnly = text.contains("高铁") || text.contains("动车");
            ToolResult r = runTransfer(trM.group(1), trM.group(2), hsrOnly);
            return buildResponse("LOCAL", r.summaryForLlm, r.action);
        }

        // 5) 车次海拔纵剖面 / 车次详情
        Matcher trainM = TRAIN_NO_PATTERN.matcher(text);
        if (trainM.find()) {
            String trainNo = trainM.group(1).toUpperCase();
            if (text.contains("海拔") || text.contains("剖面") || text.contains("隧道") || text.contains("桥") || text.contains("地形")) {
                ToolResult r = runProfile(trainNo);
                return buildResponse("LOCAL", r.summaryForLlm, r.action);
            }
            ToolResult r = runSearchTrain(trainNo);
            return buildResponse("LOCAL", r.summaryForLlm, r.action);
        }

        String guide = "当前为「本地规则解析模式」（无需 API Key）。你可以直接这样问我：\n"
                + "• 「Z21 海拔剖面」或「D1921 经过哪些隧道」\n"
                + "• 「查 G1 时刻表」\n"
                + "• 「从成都东到上海虹桥怎么换乘」\n"
                + "• 「北京南 4 小时高铁能到哪」\n"
                + "• 「核心枢纽排行」\n"
                + "• 「封锁郑州东站会怎样」\n\n"
                + "如果想解锁自由对话，只需在 backend/application-local.yml 中填入免费的智谱 glm-4-flash Key 并重启后端即可。";
        return buildResponse("LOCAL", guide, null);
    }

    // ==================== 工具实现（复用现有真实 Service） ====================

    @SuppressWarnings("unchecked")
    private ToolResult runSearchTrain(String rawTrainNo) {
        String trainNo = rawTrainNo.trim().toUpperCase();
        Map<String, Object> detail = railQueryService.getTrainDetail(trainNo);
        if (detail == null) {
            return new ToolResult("未在数据库中找到车次 " + trainNo + "。", null);
        }
        List<Map<String, Object>> stops = (List<Map<String, Object>>) detail.getOrDefault("stops", List.of());
        String summary = String.format(
                "车次 %s：%s → %s，全程 %s km，历时 %s，共经停 %d 站。已在地图高亮该车次运行线路。",
                detail.get("trainNo"),
                detail.get("originStationName"),
                detail.get("destStationName"),
                detail.get("totalDistanceKm"),
                formatMin(toInt(detail.get("totalDurationMin"))),
                stops.size()
        );
        return new ToolResult(summary, Map.of("type", "TRAIN", "trainNo", detail.get("trainNo")));
    }

    @SuppressWarnings("unchecked")
    private ToolResult runProfile(String rawTrainNo) {
        String trainNo = rawTrainNo.trim().toUpperCase();
        Map<String, Object> profile = elevationProfileService.buildTrainProfile(trainNo);
        if (profile == null) {
            return new ToolResult("未找到车次 " + trainNo + " 或暂无可用轨迹。", null);
        }
        Map<String, Object> stats = (Map<String, Object>) profile.getOrDefault("stats", Map.of());
        String summary = String.format(
                "车次 %s 海拔桥隧纵剖面：最高地表海拔 %s m，桥隧比 %s%%（桥梁 %s km，隧道 %s km）。已为你展开底部纵剖面图。",
                trainNo,
                stats.getOrDefault("maxElevationM", "-"),
                stats.getOrDefault("bridgeTunnelRatio", "-"),
                stats.getOrDefault("bridgeKm", "-"),
                stats.getOrDefault("tunnelKm", "-")
        );
        return new ToolResult(summary, Map.of("type", "PROFILE", "trainNo", trainNo, "payload", profile));
    }

    @SuppressWarnings("unchecked")
    private ToolResult runMarey(String fromName, String toName, boolean hsrOnly) {
        Map<String, Object> from = findBestStation(fromName);
        Map<String, Object> to = findBestStation(toName);
        if (from == null || to == null) {
            return new ToolResult("未能匹配到车站：" + (from == null ? fromName : toName) + "，请尝试更完整的站名。", null);
        }
        long fromId = toLong(from.get("id"));
        long toId = toLong(to.get("id"));
        if (fromId == toId) {
            return new ToolResult("起点站和终点站不能是同一座车站，请换两个不同车站。", null);
        }
        Map<String, Object> res = mareyGraphService.buildMareyGraph(fromId, toId, "ALL", hsrOnly);
        Map<String, Object> summaryMap = (Map<String, Object>) res.getOrDefault("summary", Map.of());
        String summary = String.format(
                "已为你生成 %s ↔ %s 列车运行图：全长 %s km，全天共 %s 趟列车，检测到快车越行 %s 次。已在底部展开运行图并在地图高亮该走廊。",
                res.getOrDefault("fromStationName", from.get("name")),
                res.getOrDefault("toStationName", to.get("name")),
                summaryMap.getOrDefault("totalKm", "-"),
                summaryMap.getOrDefault("totalTrains", 0),
                summaryMap.getOrDefault("overtakeCount", 0)
        );
        return new ToolResult(summary, Map.of("type", "MAREY", "payload", res));
    }

    @SuppressWarnings("unchecked")
    private ToolResult runTransfer(String fromName, String toName, boolean hsrOnly) {
        Map<String, Object> from = findBestStation(fromName);
        Map<String, Object> to = findBestStation(toName);
        if (from == null || to == null) {
            return new ToolResult("未能匹配到车站：" + (from == null ? fromName : toName) + "，请尝试更完整的站名。", null);
        }
        long fromId = toLong(from.get("id"));
        long toId = toLong(to.get("id"));
        Map<String, Object> res = transferPlanService.planTransfer(fromId, toId, "FASTEST", "", true, hsrOnly);
        List<Map<String, Object>> plans = (List<Map<String, Object>>) res.getOrDefault("plans", List.of());
        if (plans.isEmpty()) {
            return new ToolResult("暂未找到 " + from.get("name") + " → " + to.get("name") + " 的可行方案。", null);
        }
        Map<String, Object> best = plans.get(0);
        int transfers = toInt(best.get("transfers"));
        String summary = String.format(
                "%s → %s 共找到 %d 套方案。推荐最快方案：%s，总历时 %s。已在地图高亮推荐路线。",
                from.get("name"),
                to.get("name"),
                plans.size(),
                transfers == 0 ? "直达" : "换乘 " + transfers + " 次",
                formatMin(toInt(best.get("totalDurationMin")))
        );
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fromStation", res.get("fromStation"));
        payload.put("toStation", res.get("toStation"));
        payload.put("plan", best);
        return new ToolResult(summary, Map.of("type", "TRANSFER", "payload", payload));
    }

    private ToolResult runIsochrone(String originName, int maxHours, boolean hsrOnly) {
        Map<String, Object> origin = findBestStation(originName);
        if (origin == null) {
            return new ToolResult("未能匹配到车站：" + originName + "。", null);
        }
        int clamped = Math.max(1, Math.min(8, maxHours));
        Map<String, Object> res = isochroneService.analyzeIsochrone(toLong(origin.get("id")), null, clamped, hsrOnly, 25);
        String summary = String.format(
                "从 %s 出发（%s），%d 小时内可达 %s 座车站 / %s 座城市。已在地图绘制等时圈范围。",
                origin.get("name"),
                hsrOnly ? "仅高铁动车" : "全制式",
                clamped,
                res.getOrDefault("totalStations", 0),
                res.getOrDefault("totalCities", 0)
        );
        return new ToolResult(summary, Map.of("type", "ISOCHRONE", "payload", res));
    }

    @SuppressWarnings("unchecked")
    private ToolResult runEvaluateHubs(String regionType, int topN) {
        int clamped = Math.max(5, Math.min(50, topN));
        Map<String, Object> res = topologyService.evaluateHubs(regionType == null ? "" : regionType, clamped);
        List<Map<String, Object>> hubs = (List<Map<String, Object>>) res.getOrDefault("hubs", List.of());
        StringBuilder sb = new StringBuilder();
        sb.append("路网核心枢纽 Top ").append(Math.min(5, hubs.size())).append("：\n");
        for (int i = 0; i < Math.min(5, hubs.size()); i++) {
            Map<String, Object> h = hubs.get(i);
            sb.append(i + 1).append(". ")
                    .append(h.get("stationName"))
                    .append("（综合 ").append(h.get("score"))
                    .append(" · 车次 ").append(h.get("trainCount"))
                    .append(" · 介数 ").append(h.get("betweenness"))
                    .append("）\n");
        }
        sb.append("已在地图标出枢纽气泡。");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mode", "hubs");
        payload.put("hubs", hubs);
        return new ToolResult(sb.toString(), Map.of("type", "HUBS", "payload", payload));
    }

    private ToolResult runDisrupt(String blockedName) {
        Map<String, Object> blocked = findBestStation(blockedName);
        if (blocked == null) {
            return new ToolResult("未能匹配到车站：" + blockedName + "。", null);
        }
        Map<String, Object> res = topologyService.simulateDisruption(toLong(blocked.get("id")), null, null);
        String summary = String.format(
                "模拟封锁 %s：将波及 %s 趟车次、%s 座关联车站。已在地图标出封锁点与受影响范围。",
                blocked.get("name"),
                res.getOrDefault("affectedTrainCount", 0),
                res.getOrDefault("affectedStationCount", 0)
        );
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mode", "disrupt");
        payload.put("disruption", res);
        return new ToolResult(summary, Map.of("type", "DISRUPT", "payload", payload));
    }

    private Map<String, Object> findBestStation(String keyword) {
        if (keyword == null || keyword.isBlank()) return null;
        String cleaned = keyword.trim().replaceAll("站$", "");
        List<Map<String, Object>> hits = graphIndex.suggestStations(cleaned, 5);
        if (hits == null || hits.isEmpty()) {
            hits = graphIndex.suggestStations(keyword.trim(), 5);
        }
        return (hits == null || hits.isEmpty()) ? null : hits.get(0);
    }

    private Map<String, Object> buildResponse(String mode, String reply, Map<String, Object> action) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("mode", mode);
        res.put("model", "LLM".equals(mode) ? aiProperties.getModel() : "本地规则意图解析");
        res.put("reply", reply);
        if (action != null) {
            res.put("action", action);
        }
        return res;
    }

    private static int parseHourToken(String token) {
        return switch (token) {
            case "一" -> 1;
            case "二", "两" -> 2;
            case "三" -> 3;
            case "四" -> 4;
            case "五" -> 5;
            case "六" -> 6;
            case "七" -> 7;
            case "八" -> 8;
            default -> Integer.parseInt(token);
        };
    }

    private static int toInt(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    private static long toLong(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }

    private static String formatMin(int totalMin) {
        if (totalMin <= 0) return "-";
        int h = totalMin / 60;
        int m = totalMin % 60;
        return h > 0 ? h + "h" + m + "m" : m + "m";
    }

    private record ToolResult(String summaryForLlm, Map<String, Object> action) {}
}
