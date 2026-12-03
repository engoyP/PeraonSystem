package com.peraon.platform.ai.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.peraon.platform.ai.gateway.ModelGatewayService;
import com.peraon.platform.ai.knowledge.KnowledgeBaseService;
import com.peraon.platform.core.Actor;
import com.peraon.platform.core.HttpError;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class AgentService {
    private static final Logger LOG = LoggerFactory.getLogger(AgentService.class);
    private static final int MAX_STEPS = 6;
    private static final ExecutorService STREAM_POOL = Executors.newVirtualThreadPerTaskExecutor();

    private final ModelGatewayService gateway;
    private final AgentTools tools;
    private final ObjectMapper json;

    public AgentService(ModelGatewayService gateway, AgentTools tools, ObjectMapper json) {
        this.gateway = gateway;
        this.tools = tools;
        this.json = json;
    }

    public record MessageInput(String role, String content) {}
    public record ChatRequest(String message, List<MessageInput> history, String scene,
                              Long ticketId, Long planId) {}
    public record ToolTrace(String toolName, Object arguments, boolean ok, Object result) {}
    public record SourceRef(int index, String title, String headingPath, Integer pageNo, String href, String excerpt) {}
    public record ChatResponse(String answer, String mode, String model, List<ToolTrace> toolTraces, List<SourceRef> sources) {}

    public List<Map<String, Object>> listTools(Actor actor) {
        requireAiAccess(actor);
        return tools.toolDefinitions();
    }

    public ChatResponse chat(Actor actor, ChatRequest request) {
        requireAiAccess(actor);
        validateRequest(request);
        return runAgent(actor, request, (event, data) -> {});
    }

    public SseEmitter chatStream(Actor actor, ChatRequest request) {
        requireAiAccess(actor);
        validateRequest(request);
        SseEmitter emitter = new SseEmitter(120_000L);
        STREAM_POOL.submit(() -> {
            try {
                ChatResponse resp = runAgent(actor, request, (event, data) -> sendSse(emitter, event, data));
                sendSse(emitter, "sources", resp.sources());
                sendSse(emitter, "done", Map.of(
                    "mode", resp.mode(),
                    "model", resp.model() == null ? "" : resp.model(),
                    "answer", resp.answer()
                ));
                emitter.complete();
            } catch (Exception e) {
                LOG.warn("Agent stream error: {}", e.getMessage());
                sendSse(emitter, "error", Map.of("message", e.getMessage() == null ? "执行失败" : e.getMessage()));
                emitter.complete();
            }
        });
        return emitter;
    }

    private ChatResponse runAgent(Actor actor, ChatRequest request, BiConsumer<String, Object> emit) {
        String scene = (request.scene() == null || request.scene().isBlank()) ? "agent" : request.scene().strip();
        if (!ModelGatewayService.SCENES.contains(scene) || "embedding".equals(scene)) scene = "agent";

        if (!gateway.hasChatModel(scene)) {
            return runDeterministic(actor, request, emit);
        }

        try {
            return runLlmLoop(actor, request, scene, emit);
        } catch (ModelGatewayService.GatewayException e) {
            LOG.warn("LLM execution failed, falling back to deterministic mode: {}", e.getMessage());
            return runDeterministic(actor, request, emit);
        }
    }

    private ChatResponse runLlmLoop(Actor actor, ChatRequest request, String scene, BiConsumer<String, Object> emit) {
        ModelGatewayService.RouteConfig route = gateway.resolveRoute(scene);
        String systemPrompt = route.systemPrompt() != null && !route.systemPrompt().isBlank()
            ? route.systemPrompt()
            : "你是制造管理平台的业务智能体。严格按当前用户权限调用工具并基于真实数据用简明中文回答。";

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", systemPrompt));
        if (request.history() != null) {
            for (MessageInput m : request.history()) {
                if (m != null && m.content() != null && !m.content().isBlank()
                        && ("user".equals(m.role()) || "assistant".equals(m.role()))) {
                    messages.add(Map.of("role", m.role(), "content", m.content()));
                }
            }
        }
        String userText = request.message().strip();
        if (request.ticketId() != null) userText += "\n[上下文: 当前品质异常单 ID=" + request.ticketId() + "]";
        if (request.planId() != null) userText += "\n[上下文: 当前生产计划 ID=" + request.planId() + "]";
        messages.add(Map.of("role", "user", "content", userText));

        List<ToolTrace> traces = new ArrayList<>();
        List<SourceRef> sources = new ArrayList<>();
        List<Map<String, Object>> toolDefs = tools.toolDefinitions();
        String lastModel = "";

        for (int step = 0; step < MAX_STEPS; step++) {
            ModelGatewayService.ChatResult res = gateway.chatCompletion(actor, scene, messages, toolDefs);
            lastModel = res.modelName();
            if (res.toolCalls().isEmpty()) {
                String answer = res.content();
                emit.accept("delta", Map.of("text", answer));
                return new ChatResponse(answer, "llm", lastModel, traces, sources);
            }

            // Record assistant tool_calls message
            List<Map<String, Object>> tcPayload = new ArrayList<>();
            for (ModelGatewayService.ToolCall tc : res.toolCalls()) {
                tcPayload.add(Map.of("id", tc.id(), "type", "function",
                    "function", Map.of("name", tc.name(), "arguments", tc.arguments())));
            }
            Map<String, Object> assistantMsg = new LinkedHashMap<>();
            assistantMsg.put("role", "assistant");
            assistantMsg.put("content", res.content() == null ? "" : res.content());
            assistantMsg.put("tool_calls", tcPayload);
            messages.add(assistantMsg);

            for (ModelGatewayService.ToolCall tc : res.toolCalls()) {
                JsonNode argsNode = parseArgs(tc.arguments());
                emit.accept("tool_call", Map.of("id", tc.id(), "name", tc.name(), "arguments", argsNode));
                AgentTools.ToolOutcome outcome = tools.execute(actor, tc.name(), argsNode);
                traces.add(new ToolTrace(tc.name(), argsNode, outcome.ok(), outcome.data()));
                collectSources(sources, outcome.hits());
                emit.accept("tool_result", Map.of("id", tc.id(), "name", tc.name(), "ok", outcome.ok(), "result", outcome.data()));
                messages.add(Map.of("role", "tool", "tool_call_id", tc.id(), "content", toJsonString(outcome.data())));
            }
        }

        // Final wrap-up if max steps reached
        ModelGatewayService.ChatResult finalRes = gateway.chatCompletion(actor, scene, messages, List.of());
        emit.accept("delta", Map.of("text", finalRes.content()));
        return new ChatResponse(finalRes.content(), "llm", finalRes.modelName(), traces, sources);
    }

    ChatResponse runDeterministic(Actor actor, ChatRequest request, BiConsumer<String, Object> emit) {
        String q = request.message().strip();
        String lower = q.toLowerCase(Locale.ROOT);
        List<ToolTrace> traces = new ArrayList<>();
        List<SourceRef> sources = new ArrayList<>();
        StringBuilder summary = new StringBuilder();

        List<PlannedCall> planned = routeDeterministic(q, lower, request.ticketId());
        for (int i = 0; i < planned.size(); i++) {
            PlannedCall pc = planned.get(i);
            String callId = "det_" + i;
            emit.accept("tool_call", Map.of("id", callId, "name", pc.toolName(), "arguments", pc.args()));
            AgentTools.ToolOutcome outcome = tools.execute(actor, pc.toolName(), pc.args());
            traces.add(new ToolTrace(pc.toolName(), pc.args(), outcome.ok(), outcome.data()));
            collectSources(sources, outcome.hits());
            emit.accept("tool_result", Map.of("id", callId, "name", pc.toolName(), "ok", outcome.ok(), "result", outcome.data()));

            if (!outcome.ok()) {
                summary.append("- 调用 `").append(pc.toolName()).append("` 未授权或失败：")
                       .append(outcome.data()).append("\n");
            } else {
                summary.append(formatDeterministicResult(pc.toolName(), outcome.data(), sources)).append("\n\n");
            }
        }

        String answer = summary.toString().strip();
        if (answer.isEmpty()) {
            answer = "当前未配置对话模型（已启用规则路由模式），未检索到匹配数据。请尝试询问生产进度、品质异常、排班绩效或知识库内容。";
        }
        emit.accept("delta", Map.of("text", answer));
        return new ChatResponse(answer, "deterministic", "rule-router", traces, sources);
    }

    List<PlannedCall> routeDeterministic(String q, String lower, Long ticketId) {
        List<PlannedCall> calls = new ArrayList<>();
        if (lower.contains("8d") && ticketId != null) {
            calls.add(new PlannedCall("draft_8d", obj("ticketId", ticketId)));
            return calls;
        }
        if ((lower.contains("根因") || lower.contains("5why") || lower.contains("鱼骨")) && ticketId != null) {
            calls.add(new PlannedCall("analyze_root_cause", obj("ticketId", ticketId)));
            return calls;
        }
        if (lower.contains("周报")) {
            calls.add(new PlannedCall("generate_report", obj("period", "weekly")));
            return calls;
        }
        if (lower.contains("日报")) {
            calls.add(new PlannedCall("generate_report", obj("period", "daily")));
            return calls;
        }
        if (lower.contains("停线") || lower.contains("停机")) {
            calls.add(new PlannedCall("query_production", obj("action", "downtime")));
        } else if (lower.contains("生产") || lower.contains("计划") || lower.contains("工单") || lower.contains("进度") || lower.contains("产能")) {
            calls.add(new PlannedCall("query_production", obj("action", "progress")));
        }
        if (lower.contains("异常") || lower.contains("品质") || lower.contains("不良") || lower.contains("客诉")) {
            calls.add(new PlannedCall("query_quality", obj("action", "metrics")));
        }
        if (lower.contains("排班") || lower.contains("班组") || lower.contains("技能") || lower.contains("绩效") || lower.contains("人员")) {
            String act = lower.contains("技能") ? "skill_matrix" : (lower.contains("绩效") ? "performance" : (lower.contains("排班") ? "roster" : "teams"));
            calls.add(new PlannedCall("query_workforce", obj("action", act)));
        }
        if (calls.isEmpty() || lower.contains("sop") || lower.contains("标准") || lower.contains("手册") || lower.contains("知识") || lower.contains("案例")) {
            calls.add(new PlannedCall("search_knowledge", obj("query", q)));
        }
        return calls;
    }

    private String formatDeterministicResult(String toolName, Object data, List<SourceRef> sources) {
        if ("generate_report".equals(toolName) && data instanceof Map<?, ?> m && m.get("markdown") != null) {
            return m.get("markdown").toString();
        }
        if ("search_knowledge".equals(toolName)) {
            if (sources.isEmpty()) return "### 知识库检索\n未找到匹配的受控资料或历史案例。";
            StringBuilder sb = new StringBuilder("### 知识库检索结果\n");
            for (SourceRef s : sources) {
                sb.append("[").append(s.index()).append("] **").append(s.title()).append("**");
                if (s.headingPath() != null) sb.append("（").append(s.headingPath()).append("）");
                sb.append("：").append(s.excerpt()).append("\n");
            }
            return sb.toString();
        }
        return "### " + toolName + " 查询结果\n```json\n" + toJsonString(data) + "\n```";
    }

    private void collectSources(List<SourceRef> sources, List<KnowledgeBaseService.SearchHit> hits) {
        if (hits == null || hits.isEmpty()) return;
        for (KnowledgeBaseService.SearchHit h : hits) {
            int idx = sources.size() + 1;
            sources.add(new SourceRef(idx, h.title(), h.headingPath(), h.pageNo(), h.href(), h.excerpt()));
        }
    }

    private ObjectNode obj(String key, Object val) {
        ObjectNode node = json.createObjectNode();
        if (val instanceof Long l) node.put(key, l);
        else if (val instanceof Integer i) node.put(key, i);
        else if (val instanceof Boolean b) node.put(key, b);
        else node.put(key, String.valueOf(val));
        return node;
    }

    private JsonNode parseArgs(String raw) {
        try {
            return (raw == null || raw.isBlank()) ? json.createObjectNode() : json.readTree(raw);
        } catch (Exception e) {
            return json.createObjectNode();
        }
    }

    private String toJsonString(Object obj) {
        try {
            return json.writeValueAsString(obj);
        } catch (Exception e) {
            return String.valueOf(obj);
        }
    }

    private void sendSse(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
        } catch (IOException ignored) {}
    }

    private static void requireAiAccess(Actor actor) {
        if (!actor.has("ai.use") && !actor.has("quality.read") && !actor.has("docs.read") && !actor.has("production.read")) {
            throw HttpError.forbidden();
        }
    }

    private static void validateRequest(ChatRequest request) {
        if (request == null || request.message() == null || request.message().isBlank()) {
            throw HttpError.bad("提问内容不能为空");
        }
    }

    record PlannedCall(String toolName, ObjectNode args) {}
}
