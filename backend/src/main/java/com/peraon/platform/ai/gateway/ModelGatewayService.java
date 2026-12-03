package com.peraon.platform.ai.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.HttpError;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ModelGatewayService {
    private static final Logger LOG = LoggerFactory.getLogger(ModelGatewayService.class);
    public static final Set<String> SCENES = Set.of("qa", "agent", "report", "embedding");
    public static final Set<String> MODEL_TYPES = Set.of("chat", "embedding");
    public static final Set<String> ADAPTER_TYPES = Set.of("OPENAI_API", "MCP", "CLI");
    private static final ZoneOffset SHANGHAI = ZoneOffset.ofHours(8);

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Audit audit;
    private final ApiKeyCipher cipher;
    private volatile HttpClient http;
    private final String bootstrapBaseUrl;
    private final String bootstrapApiKey;
    private final String bootstrapChatModel;
    private final String bootstrapEmbeddingModel;

    public ModelGatewayService(
            NamedParameterJdbcTemplate jdbc,
            ObjectMapper json,
            Audit audit,
            @Value("${platform.ai.secret:}") String secret,
            @Value("${platform.ai.base-url:}") String bootstrapBaseUrl,
            @Value("${platform.ai.api-key:}") String bootstrapApiKey,
            @Value("${platform.ai.chat-model:}") String bootstrapChatModel,
            @Value("${platform.ai.embedding-model:}") String bootstrapEmbeddingModel) {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
        this.cipher = new ApiKeyCipher(secret);
        this.bootstrapBaseUrl = bootstrapBaseUrl == null ? "" : bootstrapBaseUrl.strip();
        this.bootstrapApiKey = bootstrapApiKey == null ? "" : bootstrapApiKey.strip();
        this.bootstrapChatModel = bootstrapChatModel == null ? "" : bootstrapChatModel.strip();
        this.bootstrapEmbeddingModel = bootstrapEmbeddingModel == null ? "" : bootstrapEmbeddingModel.strip();
    }

    private HttpClient httpClient() {
        HttpClient c = this.http;
        if (c == null) {
            synchronized (this) {
                c = this.http;
                if (c == null) {
                    c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
                    this.http = c;
                }
            }
        }
        return c;
    }

    // --- DTOs ---

    public record ProviderInput(String name, String baseUrl, String apiKey, Boolean enabled, Integer dailyTokenLimit,
                                String adapterType, String presetCode, String cliCommand, String mcpEndpoint,
                                String extraConfig) {}
    public record ModelInput(long providerId, String modelName, String modelType, Integer contextLength,
                             BigDecimal inputPricePer1k, BigDecimal outputPricePer1k, Boolean enabled) {}
    public record RouteInput(Long primaryModelId, Long fallbackModelId, String systemPrompt) {}

    public record ToolCall(String id, String name, String arguments) {}
    public record ChatResult(String content, List<ToolCall> toolCalls, Long modelId, String modelName,
                             int promptTokens, int completionTokens, boolean fallbackUsed) {}
    public record ResolvedModel(long modelId, long providerId, String modelName, String modelType,
                                String adapterType, String baseUrl, String apiKey,
                                String cliCommand, String mcpEndpoint, String extraConfig,
                                int dailyTokenLimit,
                                BigDecimal inputPricePer1k, BigDecimal outputPricePer1k) {}
    public record RouteConfig(String scene, ResolvedModel primary, ResolvedModel fallback,
                              String systemPrompt, int promptVersion) {}

    public static class GatewayException extends RuntimeException {
        public GatewayException(String message) { super(message); }
        public GatewayException(String message, Throwable cause) { super(message, cause); }
    }

    // --- Startup Bootstrap ---

    @EventListener(ApplicationReadyEvent.class)
    public void bootstrapDefaultProvider() {
        if (bootstrapBaseUrl.isBlank()) return;
        try {
            Integer count = jdbc.queryForObject("SELECT count(*) FROM ai_provider", Map.of(), Integer.class);
            if (count != null && count > 0) return;
            String normalizedUrl = normalizeBaseUrl(bootstrapBaseUrl);
            String encrypted = cipher.encrypt(bootstrapApiKey);
            Long providerId = jdbc.queryForObject("""
                INSERT INTO ai_provider (name, base_url, api_key_encrypted, enabled, daily_token_limit)
                VALUES ('默认模型供应商', :url, :key, true, 0) RETURNING id
                """, new MapSqlParameterSource().addValue("url", normalizedUrl).addValue("key", encrypted), Long.class);
            if (!bootstrapChatModel.isBlank()) {
                Long chatId = jdbc.queryForObject("""
                    INSERT INTO ai_model (provider_id, model_name, model_type, context_length, enabled)
                    VALUES (:pid, :name, 'chat', 16384, true) RETURNING id
                    """, Map.of("pid", providerId, "name", bootstrapChatModel), Long.class);
                jdbc.update("""
                    UPDATE ai_route SET primary_model_id = :mid, updated_at = now()
                    WHERE scene IN ('qa', 'agent', 'report') AND primary_model_id IS NULL
                    """, Map.of("mid", chatId));
            }
            if (!bootstrapEmbeddingModel.isBlank()) {
                Long embId = jdbc.queryForObject("""
                    INSERT INTO ai_model (provider_id, model_name, model_type, context_length, enabled)
                    VALUES (:pid, :name, 'embedding', 8192, true) RETURNING id
                    """, Map.of("pid", providerId, "name", bootstrapEmbeddingModel), Long.class);
                jdbc.update("""
                    UPDATE ai_route SET primary_model_id = :mid, updated_at = now()
                    WHERE scene = 'embedding' AND primary_model_id IS NULL
                    """, Map.of("mid", embId));
            }
            LOG.info("Bootstrapped default AI provider from AI_BASE_URL");
        } catch (Exception e) {
            LOG.warn("Failed to bootstrap default AI provider: {}", e.getMessage());
        }
    }

    // --- Provider Presets & CRUD ---

    public List<Map<String, Object>> listProviderPresets(Actor actor) {
        actor.require("ai.manage");
        return builtInPresets();
    }

    public static List<Map<String, Object>> builtInPresets() {
        return List.of(
            preset("deepseek", "DeepSeek API", "OPENAI_API", "https://api.deepseek.com/v1",
                List.of("deepseek-chat", "deepseek-reasoner"), null, null, true,
                "DeepSeek 官方 OpenAI 兼容接口"),
            preset("qwen", "通义千问 Qwen API", "OPENAI_API", "https://dashscope.aliyuncs.com/compatible-mode/v1",
                List.of("qwen-plus", "qwen-max", "text-embedding-v3"), null, null, true,
                "阿里云百炼通义千问兼容接口"),
            preset("openai", "OpenAI / GPT API", "OPENAI_API", "https://api.openai.com/v1",
                List.of("gpt-4o", "gpt-4o-mini", "text-embedding-3-small"), null, null, true,
                "OpenAI 官方 API"),
            preset("zhipu", "智谱 GLM API", "OPENAI_API", "https://open.bigmodel.cn/api/paas/v4",
                List.of("glm-4-plus", "embedding-3"), null, null, true,
                "智谱清言 BigModel 开放平台"),
            preset("ollama", "Ollama 本地模型", "OPENAI_API", "http://host.docker.internal:11434/v1",
                List.of("qwen2.5:14b", "nomic-embed-text"), null, null, false,
                "本地 Ollama 服务，无需 API Key"),
            preset("mcp", "MCP 协议服务", "MCP", "",
                List.of("mcp-chat"), null, "http://localhost:3001/mcp", false,
                "通过 JSON-RPC 2.0 HTTP 接入订阅或本地 MCP 服务"),
            preset("codex_cli", "GPT / Codex CLI 订阅", "CLI", "",
                List.of("codex-default"), "codex exec", null, false,
                "通过本机 Codex CLI 订阅调用，标准输入传入提示词"),
            preset("claude_cli", "Claude CLI 订阅", "CLI", "",
                List.of("claude-default"), "claude -p", null, false,
                "通过本机 Claude CLI 订阅调用，标准输入传入提示词"),
            preset("custom", "自定义供应商", "OPENAI_API", "",
                List.of(), null, null, true,
                "自定义 OpenAI 兼容接口、MCP 或 CLI 供应商")
        );
    }

    private static Map<String, Object> preset(String code, String name, String adapterType, String baseUrl,
                                              List<String> suggestedModels, String cliCommand, String mcpEndpoint,
                                              boolean requiresApiKey, String description) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("name", name);
        m.put("adapterType", adapterType);
        m.put("baseUrl", baseUrl);
        m.put("suggestedModels", suggestedModels);
        m.put("cliCommand", cliCommand);
        m.put("mcpEndpoint", mcpEndpoint);
        m.put("requiresApiKey", requiresApiKey);
        m.put("description", description);
        return m;
    }

    public List<Map<String, Object>> listProviders(Actor actor) {
        actor.require("ai.manage");
        return jdbc.query("""
            SELECT p.*, (SELECT count(*) FROM ai_model m WHERE m.provider_id = p.id) AS model_count
            FROM ai_provider p ORDER BY p.id
            """, Map.of(), (rs, n) -> {
            String encrypted = rs.getString("api_key_encrypted");
            String masked = encrypted == null || encrypted.isBlank() ? "" : ApiKeyCipher.mask(cipher.decrypt(encrypted));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getLong("id"));
            row.put("name", rs.getString("name"));
            row.put("adapterType", rs.getString("adapter_type"));
            row.put("presetCode", rs.getString("preset_code"));
            row.put("baseUrl", rs.getString("base_url"));
            row.put("cliCommand", rs.getString("cli_command"));
            row.put("mcpEndpoint", rs.getString("mcp_endpoint"));
            row.put("extraConfig", rs.getString("extra_config"));
            row.put("apiKeyMasked", masked);
            row.put("hasApiKey", !masked.isBlank());
            row.put("enabled", rs.getBoolean("enabled"));
            row.put("dailyTokenLimit", rs.getInt("daily_token_limit"));
            row.put("modelCount", rs.getLong("model_count"));
            row.put("createdAt", rs.getObject("created_at", OffsetDateTime.class));
            return row;
        });
    }

    @Transactional
    public Map<String, Object> saveProvider(Actor actor, Long id, ProviderInput input) {
        actor.require("ai.manage");
        if (input == null || input.name() == null || input.name().isBlank()) {
            throw HttpError.bad("供应商名称不能为空");
        }
        String name = input.name().strip();
        String adapterType = (input.adapterType() == null || input.adapterType().isBlank())
            ? "OPENAI_API" : input.adapterType().strip().toUpperCase();
        if (!ADAPTER_TYPES.contains(adapterType)) {
            throw HttpError.bad("无效的适配器类型: " + adapterType);
        }
        String presetCode = (input.presetCode() == null || input.presetCode().isBlank()) ? null : input.presetCode().strip();
        String cliCommand = (input.cliCommand() == null || input.cliCommand().isBlank()) ? null : input.cliCommand().strip();
        String mcpEndpoint = (input.mcpEndpoint() == null || input.mcpEndpoint().isBlank()) ? null : input.mcpEndpoint().strip();
        String extraConfig = (input.extraConfig() == null || input.extraConfig().isBlank()) ? null : input.extraConfig().strip();

        String baseUrl;
        if ("OPENAI_API".equals(adapterType)) {
            baseUrl = normalizeBaseUrl(input.baseUrl());
        } else if ("CLI".equals(adapterType)) {
            if (cliCommand == null) throw HttpError.bad("CLI 适配器必须配置命令行模板 (cliCommand)");
            baseUrl = (input.baseUrl() == null || input.baseUrl().isBlank()) ? "" : input.baseUrl().strip();
        } else {
            if (mcpEndpoint == null) throw HttpError.bad("MCP 适配器必须配置服务端点 (mcpEndpoint)");
            if (mcpEndpoint.startsWith("http://") || mcpEndpoint.startsWith("https://")) {
                mcpEndpoint = normalizeBaseUrl(mcpEndpoint);
            }
            baseUrl = (input.baseUrl() == null || input.baseUrl().isBlank()) ? "" : input.baseUrl().strip();
        }

        boolean enabled = !Boolean.FALSE.equals(input.enabled());
        int limit = input.dailyTokenLimit() == null ? 0 : input.dailyTokenLimit();
        if (limit < 0) throw HttpError.bad("每日 Token 额度不能为负数");

        String encryptedKey = (input.apiKey() != null && !input.apiKey().isBlank())
            ? cipher.encrypt(input.apiKey()) : null;
        boolean created = id == null;
        if (created) {
            id = jdbc.queryForObject("""
                INSERT INTO ai_provider (name, base_url, api_key_encrypted, enabled, daily_token_limit,
                    adapter_type, preset_code, cli_command, mcp_endpoint, extra_config)
                VALUES (:name, :url, :key, :enabled, :limit, :adapter, :preset, :cli, :mcp, :extra) RETURNING id
                """, new MapSqlParameterSource()
                .addValue("name", name).addValue("url", baseUrl).addValue("key", encryptedKey)
                .addValue("enabled", enabled).addValue("limit", limit)
                .addValue("adapter", adapterType).addValue("preset", presetCode)
                .addValue("cli", cliCommand).addValue("mcp", mcpEndpoint).addValue("extra", extraConfig), Long.class);
        } else {
            int updated = jdbc.update("""
                UPDATE ai_provider
                SET name = :name, base_url = :url,
                    api_key_encrypted = COALESCE(:key, api_key_encrypted),
                    enabled = :enabled, daily_token_limit = :limit,
                    adapter_type = :adapter, preset_code = :preset,
                    cli_command = :cli, mcp_endpoint = :mcp, extra_config = :extra
                WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("name", name).addValue("url", baseUrl).addValue("key", encryptedKey)
                .addValue("enabled", enabled).addValue("limit", limit)
                .addValue("adapter", adapterType).addValue("preset", presetCode)
                .addValue("cli", cliCommand).addValue("mcp", mcpEndpoint).addValue("extra", extraConfig)
                .addValue("id", id));
            if (updated == 0) throw HttpError.notFound();
        }
        audit.log(actor, created ? "ai.provider.create" : "ai.provider.update", "ai_provider", id.toString());
        long finalId = id;
        return listProviders(actor).stream().filter(p -> finalId == (Long) p.get("id")).findFirst()
            .orElseThrow(HttpError::notFound);
    }

    @Transactional
    public void deleteProvider(Actor actor, long id) {
        actor.require("ai.manage");
        int deleted = jdbc.update("DELETE FROM ai_provider WHERE id = :id", Map.of("id", id));
        if (deleted == 0) throw HttpError.notFound();
        audit.log(actor, "ai.provider.delete", "ai_provider", Long.toString(id));
    }

    public Map<String, Object> testProvider(Actor actor, long id) {
        actor.require("ai.manage");
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT adapter_type, base_url, api_key_encrypted, cli_command, mcp_endpoint, extra_config
            FROM ai_provider WHERE id = :id
            """, Map.of("id", id));
        if (rows.isEmpty()) throw HttpError.notFound();
        Map<String, Object> p = rows.getFirst();
        String adapterType = (String) p.getOrDefault("adapter_type", "OPENAI_API");
        if ("CLI".equals(adapterType)) {
            return testCliProvider((String) p.get("cli_command"));
        }
        if ("MCP".equals(adapterType)) {
            String apiKey = cipher.decrypt((String) p.get("api_key_encrypted"));
            return testMcpProvider((String) p.get("mcp_endpoint"), apiKey);
        }
        String baseUrl = (String) p.get("base_url");
        String apiKey = cipher.decrypt((String) p.get("api_key_encrypted"));
        long start = System.currentTimeMillis();
        try {
            var builder = HttpRequest.newBuilder(URI.create(baseUrl + "/models"))
                .timeout(Duration.ofSeconds(10)).GET();
            if (!apiKey.isBlank()) builder.header("Authorization", "Bearer " + apiKey);
            HttpResponse<String> resp = httpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
            long latency = System.currentTimeMillis() - start;
            boolean ok = resp.statusCode() / 100 == 2;
            List<String> models = new ArrayList<>();
            if (ok) {
                try {
                    JsonNode data = json.readTree(resp.body()).path("data");
                    if (data.isArray()) {
                        for (JsonNode m : data) {
                            String mid = m.path("id").asText("");
                            if (!mid.isBlank()) models.add(mid);
                        }
                    }
                } catch (Exception ignored) {}
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", ok);
            result.put("statusCode", resp.statusCode());
            result.put("latencyMs", latency);
            result.put("models", models);
            result.put("message", ok ? "连接成功" : "HTTP " + resp.statusCode());
            return result;
        } catch (Exception e) {
            long latency = System.currentTimeMillis() - start;
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", false);
            result.put("statusCode", 0);
            result.put("latencyMs", latency);
            result.put("models", List.of());
            result.put("message", "连接失败: " + e.getMessage());
            return result;
        }
    }

    // --- Model CRUD ---

    public List<Map<String, Object>> listModels(Actor actor, String modelType) {
        actor.require("ai.manage");
        Map<String, Object> params = new HashMap<>();
        String where = "";
        if (modelType != null && !modelType.isBlank()) {
            if (!MODEL_TYPES.contains(modelType)) throw HttpError.bad("模型类型无效");
            where = " WHERE m.model_type = :type";
            params.put("type", modelType);
        }
        return jdbc.query("""
            SELECT m.*, p.name AS provider_name, p.enabled AS provider_enabled
            FROM ai_model m JOIN ai_provider p ON p.id = m.provider_id
            """ + where + " ORDER BY m.id", params, (rs, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getLong("id"));
            row.put("providerId", rs.getLong("provider_id"));
            row.put("providerName", rs.getString("provider_name"));
            row.put("providerEnabled", rs.getBoolean("provider_enabled"));
            row.put("modelName", rs.getString("model_name"));
            row.put("modelType", rs.getString("model_type"));
            row.put("contextLength", rs.getInt("context_length"));
            row.put("inputPricePer1k", rs.getBigDecimal("input_price_per_1k"));
            row.put("outputPricePer1k", rs.getBigDecimal("output_price_per_1k"));
            row.put("enabled", rs.getBoolean("enabled"));
            return row;
        });
    }

    @Transactional
    public Map<String, Object> saveModel(Actor actor, Long id, ModelInput input) {
        actor.require("ai.manage");
        if (input == null || input.modelName() == null || input.modelName().isBlank()) {
            throw HttpError.bad("模型名称不能为空");
        }
        String modelType = input.modelType() == null ? "chat" : input.modelType().strip();
        if (!MODEL_TYPES.contains(modelType)) throw HttpError.bad("模型类型必须为 chat 或 embedding");
        int ctx = input.contextLength() == null ? 8192 : input.contextLength();
        if (ctx <= 0) throw HttpError.bad("上下文长度必须大于 0");
        BigDecimal inPrice = input.inputPricePer1k() == null ? BigDecimal.ZERO : input.inputPricePer1k();
        BigDecimal outPrice = input.outputPricePer1k() == null ? BigDecimal.ZERO : input.outputPricePer1k();
        boolean enabled = !Boolean.FALSE.equals(input.enabled());
        boolean created = id == null;
        if (created) {
            id = jdbc.queryForObject("""
                INSERT INTO ai_model (provider_id, model_name, model_type, context_length, input_price_per_1k, output_price_per_1k, enabled)
                VALUES (:pid, :name, :type, :ctx, :inP, :outP, :enabled) RETURNING id
                """, new MapSqlParameterSource()
                .addValue("pid", input.providerId()).addValue("name", input.modelName().strip())
                .addValue("type", modelType).addValue("ctx", ctx)
                .addValue("inP", inPrice).addValue("outP", outPrice).addValue("enabled", enabled), Long.class);
        } else {
            int updated = jdbc.update("""
                UPDATE ai_model
                SET provider_id = :pid, model_name = :name, model_type = :type, context_length = :ctx,
                    input_price_per_1k = :inP, output_price_per_1k = :outP, enabled = :enabled
                WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("pid", input.providerId()).addValue("name", input.modelName().strip())
                .addValue("type", modelType).addValue("ctx", ctx)
                .addValue("inP", inPrice).addValue("outP", outPrice).addValue("enabled", enabled)
                .addValue("id", id));
            if (updated == 0) throw HttpError.notFound();
        }
        audit.log(actor, created ? "ai.model.create" : "ai.model.update", "ai_model", id.toString());
        long finalId = id;
        return listModels(actor, null).stream().filter(m -> finalId == (Long) m.get("id")).findFirst()
            .orElseThrow(HttpError::notFound);
    }

    @Transactional
    public void deleteModel(Actor actor, long id) {
        actor.require("ai.manage");
        int deleted = jdbc.update("DELETE FROM ai_model WHERE id = :id", Map.of("id", id));
        if (deleted == 0) throw HttpError.notFound();
        audit.log(actor, "ai.model.delete", "ai_model", Long.toString(id));
    }

    // --- Route CRUD ---

    public List<Map<String, Object>> listRoutes(Actor actor) {
        actor.require("ai.manage");
        return jdbc.query("""
            SELECT r.*, pm.model_name AS primary_model_name, fm.model_name AS fallback_model_name
            FROM ai_route r
            LEFT JOIN ai_model pm ON pm.id = r.primary_model_id
            LEFT JOIN ai_model fm ON fm.id = r.fallback_model_id
            ORDER BY CASE r.scene WHEN 'qa' THEN 1 WHEN 'agent' THEN 2 WHEN 'report' THEN 3 ELSE 4 END
            """, Map.of(), (rs, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("scene", rs.getString("scene"));
            row.put("primaryModelId", rs.getObject("primary_model_id", Long.class));
            row.put("primaryModelName", rs.getString("primary_model_name"));
            row.put("fallbackModelId", rs.getObject("fallback_model_id", Long.class));
            row.put("fallbackModelName", rs.getString("fallback_model_name"));
            row.put("systemPrompt", rs.getString("system_prompt"));
            row.put("promptVersion", rs.getInt("prompt_version"));
            row.put("updatedAt", rs.getObject("updated_at", OffsetDateTime.class));
            return row;
        });
    }

    @Transactional
    public Map<String, Object> updateRoute(Actor actor, String scene, RouteInput input) {
        actor.require("ai.manage");
        if (!SCENES.contains(scene)) throw HttpError.bad("无效的路由场景: " + scene);
        String currentPrompt = jdbc.queryForObject(
            "SELECT system_prompt FROM ai_route WHERE scene = :scene", Map.of("scene", scene), String.class);
        boolean promptChanged = input.systemPrompt() != null && !Objects.equals(currentPrompt, input.systemPrompt());
        jdbc.update("""
            UPDATE ai_route
            SET primary_model_id = :primary, fallback_model_id = :fallback,
                system_prompt = COALESCE(:prompt, system_prompt),
                prompt_version = CASE WHEN :changed THEN prompt_version + 1 ELSE prompt_version END,
                updated_at = now()
            WHERE scene = :scene
            """, new MapSqlParameterSource()
            .addValue("primary", input.primaryModelId())
            .addValue("fallback", input.fallbackModelId())
            .addValue("prompt", input.systemPrompt())
            .addValue("changed", promptChanged)
            .addValue("scene", scene));
        audit.log(actor, "ai.route.update", "ai_route", scene);
        return listRoutes(actor).stream().filter(r -> scene.equals(r.get("scene"))).findFirst()
            .orElseThrow(HttpError::notFound);
    }

    // --- Usage & Logs ---

    public Map<String, Object> usageStats(Actor actor, LocalDate from, LocalDate to) {
        actor.require("ai.manage");
        LocalDate end = to == null ? LocalDate.now(SHANGHAI) : to;
        LocalDate start = from == null ? end.minusDays(29) : from;
        OffsetDateTime fromTs = start.atStartOfDay().atOffset(SHANGHAI);
        OffsetDateTime toTs = end.plusDays(1).atStartOfDay().atOffset(SHANGHAI);
        Map<String, Object> params = Map.of("from", fromTs, "to", toTs);

        Map<String, Object> summary = jdbc.queryForMap("""
            SELECT count(*) AS total_calls,
                   COALESCE(sum(CASE WHEN status = 'OK' THEN 1 ELSE 0 END), 0) AS success_calls,
                   COALESCE(sum(total_tokens), 0) AS total_tokens,
                   COALESCE(sum(cost_cny), 0) AS total_cost_cny,
                   COALESCE(avg(latency_ms), 0)::integer AS avg_latency_ms
            FROM ai_call_log WHERE created_at >= :from AND created_at < :to
            """, params);

        List<Map<String, Object>> daily = jdbc.queryForList("""
            SELECT to_char(created_at AT TIME ZONE 'Asia/Shanghai', 'YYYY-MM-DD') AS day,
                   count(*) AS calls, COALESCE(sum(total_tokens), 0) AS tokens,
                   COALESCE(sum(cost_cny), 0) AS cost_cny
            FROM ai_call_log WHERE created_at >= :from AND created_at < :to
            GROUP BY day ORDER BY day
            """, params);

        List<Map<String, Object>> byScene = jdbc.queryForList("""
            SELECT scene, count(*) AS calls, COALESCE(sum(total_tokens), 0) AS tokens,
                   COALESCE(sum(cost_cny), 0) AS cost_cny
            FROM ai_call_log WHERE created_at >= :from AND created_at < :to
            GROUP BY scene ORDER BY tokens DESC
            """, params);

        List<Map<String, Object>> byModel = jdbc.queryForList("""
            SELECT COALESCE(model_name, 'unknown') AS model_name, count(*) AS calls,
                   COALESCE(sum(total_tokens), 0) AS tokens, COALESCE(sum(cost_cny), 0) AS cost_cny
            FROM ai_call_log WHERE created_at >= :from AND created_at < :to
            GROUP BY model_name ORDER BY tokens DESC
            """, params);

        List<Map<String, Object>> byDepartment = jdbc.queryForList("""
            SELECT COALESCE(d.name, '未分配部门') AS department_name, count(*) AS calls,
                   COALESCE(sum(l.total_tokens), 0) AS tokens, COALESCE(sum(l.cost_cny), 0) AS cost_cny
            FROM ai_call_log l LEFT JOIN department d ON d.id = l.department_id
            WHERE l.created_at >= :from AND l.created_at < :to
            GROUP BY d.name ORDER BY tokens DESC
            """, params);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", start.toString());
        result.put("to", end.toString());
        result.put("summary", summary);
        result.put("daily", daily);
        result.put("byScene", byScene);
        result.put("byModel", byModel);
        result.put("byDepartment", byDepartment);
        return result;
    }

    public List<Map<String, Object>> callLogs(Actor actor, String scene, int limit, int offset) {
        actor.require("ai.manage");
        int safeLimit = Math.max(1, Math.min(limit, 200));
        int safeOffset = Math.max(0, offset);
        Map<String, Object> params = new HashMap<>();
        params.put("limit", safeLimit);
        params.put("offset", safeOffset);
        String where = "";
        if (scene != null && !scene.isBlank()) {
            where = " WHERE l.scene = :scene";
            params.put("scene", scene);
        }
        return jdbc.query("""
            SELECT l.*, u.display_name AS user_name, d.name AS department_name
            FROM ai_call_log l
            LEFT JOIN app_user u ON u.id = l.user_id
            LEFT JOIN department d ON d.id = l.department_id
            """ + where + " ORDER BY l.id DESC LIMIT :limit OFFSET :offset", params, (rs, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getLong("id"));
            row.put("scene", rs.getString("scene"));
            row.put("modelId", rs.getObject("model_id", Long.class));
            row.put("modelName", rs.getString("model_name"));
            row.put("userId", rs.getObject("user_id", Long.class));
            row.put("userName", rs.getString("user_name"));
            row.put("departmentName", rs.getString("department_name"));
            row.put("promptTokens", rs.getInt("prompt_tokens"));
            row.put("completionTokens", rs.getInt("completion_tokens"));
            row.put("totalTokens", rs.getInt("total_tokens"));
            row.put("latencyMs", rs.getInt("latency_ms"));
            row.put("status", rs.getString("status"));
            row.put("costCny", rs.getBigDecimal("cost_cny"));
            row.put("errorMessage", rs.getString("error_message"));
            row.put("createdAt", rs.getObject("created_at", OffsetDateTime.class));
            return row;
        });
    }

    // --- Runtime Execution ---

    public RouteConfig resolveRoute(String scene) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT scene, primary_model_id, fallback_model_id, system_prompt, prompt_version FROM ai_route WHERE scene = :scene",
            Map.of("scene", scene));
        if (rows.isEmpty()) return new RouteConfig(scene, null, null, null, 1);
        Map<String, Object> r = rows.getFirst();
        ResolvedModel primary = loadResolvedModel((Long) r.get("primary_model_id"));
        ResolvedModel fallback = loadResolvedModel((Long) r.get("fallback_model_id"));
        return new RouteConfig(scene, primary, fallback, (String) r.get("system_prompt"),
            ((Number) r.get("prompt_version")).intValue());
    }

    public boolean hasChatModel(String scene) {
        RouteConfig route = resolveRoute(scene);
        return route.primary() != null || route.fallback() != null;
    }

    public boolean hasEmbeddingModel() {
        RouteConfig route = resolveRoute("embedding");
        return route.primary() != null || route.fallback() != null;
    }

    public ChatResult chatCompletion(Actor actor, String scene, List<Map<String, Object>> messages,
                                     List<Map<String, Object>> tools) {
        RouteConfig route = resolveRoute(scene);
        return executeWithFallback(route.primary(), route.fallback(), model -> {
            checkDailyQuota(model);
            long start = System.currentTimeMillis();
            try {
                if ("CLI".equals(model.adapterType())) {
                    String content = invokeCli(model, messages);
                    int latency = (int) (System.currentTimeMillis() - start);
                    recordCallLog(scene, model, actor, 0, 0, latency, "OK", null);
                    return new ChatResult(content, List.of(), model.modelId(), model.modelName(), 0, 0, false);
                }
                if ("MCP".equals(model.adapterType())) {
                    String content = invokeMcp(model, messages);
                    int latency = (int) (System.currentTimeMillis() - start);
                    recordCallLog(scene, model, actor, 0, 0, latency, "OK", null);
                    return new ChatResult(content, List.of(), model.modelId(), model.modelName(), 0, 0, false);
                }
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("model", model.modelName());
                payload.put("messages", messages);
                if (tools != null && !tools.isEmpty()) {
                    payload.put("tools", tools);
                    payload.put("tool_choice", "auto");
                }
                JsonNode resp = postJson(model, "/chat/completions", payload);
                int latency = (int) (System.currentTimeMillis() - start);
                JsonNode choice = resp.path("choices").path(0).path("message");
                String content = choice.path("content").isMissingNode() || choice.path("content").isNull()
                    ? "" : choice.path("content").asText("");
                List<ToolCall> toolCalls = parseToolCalls(choice.path("tool_calls"));
                int promptTokens = resp.path("usage").path("prompt_tokens").asInt(0);
                int completionTokens = resp.path("usage").path("completion_tokens").asInt(0);
                recordCallLog(scene, model, actor, promptTokens, completionTokens, latency, "OK", null);
                return new ChatResult(content, toolCalls, model.modelId(), model.modelName(),
                    promptTokens, completionTokens, false);
            } catch (Exception e) {
                int latency = (int) (System.currentTimeMillis() - start);
                recordCallLog(scene, model, actor, 0, 0, latency, "ERROR", truncate(e.getMessage(), 500));
                if (e instanceof GatewayException ge) throw ge;
                throw new GatewayException("模型调用失败: " + e.getMessage(), e);
            }
        });
    }

    public ChatResult chatCompletionStream(Actor actor, String scene, List<Map<String, Object>> messages,
                                           List<Map<String, Object>> tools, Consumer<String> onDelta) {
        RouteConfig route = resolveRoute(scene);
        return executeWithFallback(route.primary(), route.fallback(), model -> {
            checkDailyQuota(model);
            long start = System.currentTimeMillis();
            try {
                if ("CLI".equals(model.adapterType()) || "MCP".equals(model.adapterType())) {
                    String content = "CLI".equals(model.adapterType())
                        ? invokeCli(model, messages) : invokeMcp(model, messages);
                    if (onDelta != null && !content.isEmpty()) onDelta.accept(content);
                    int latency = (int) (System.currentTimeMillis() - start);
                    recordCallLog(scene, model, actor, 0, 0, latency, "OK", null);
                    return new ChatResult(content, List.of(), model.modelId(), model.modelName(), 0, 0, false);
                }
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("model", model.modelName());
                payload.put("messages", messages);
                payload.put("stream", true);
                if (tools != null && !tools.isEmpty()) {
                    payload.put("tools", tools);
                    payload.put("tool_choice", "auto");
                }
                var builder = HttpRequest.newBuilder(URI.create(model.baseUrl() + "/chat/completions"))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload)));
                if (!model.apiKey().isBlank()) builder.header("Authorization", "Bearer " + model.apiKey());
                var resp = httpClient().send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
                if (resp.statusCode() / 100 != 2) {
                    throw new GatewayException("模型服务 HTTP " + resp.statusCode());
                }
                StringBuilder fullContent = new StringBuilder();
                Map<Integer, StringBuilder> tcIds = new LinkedHashMap<>();
                Map<Integer, StringBuilder> tcNames = new LinkedHashMap<>();
                Map<Integer, StringBuilder> tcArgs = new LinkedHashMap<>();
                int promptTokens = 0;
                int completionTokens = 0;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (!line.startsWith("data:")) continue;
                        String data = line.substring(5).strip();
                        if (data.isEmpty() || "[DONE]".equals(data)) continue;
                        JsonNode node = json.readTree(data);
                        if (node.has("usage") && !node.path("usage").isNull()) {
                            promptTokens = node.path("usage").path("prompt_tokens").asInt(promptTokens);
                            completionTokens = node.path("usage").path("completion_tokens").asInt(completionTokens);
                        }
                        JsonNode delta = node.path("choices").path(0).path("delta");
                        if (delta.has("content") && !delta.path("content").isNull()) {
                            String chunk = delta.path("content").asText("");
                            if (!chunk.isEmpty()) {
                                fullContent.append(chunk);
                                if (onDelta != null) onDelta.accept(chunk);
                            }
                        }
                        JsonNode tcArr = delta.path("tool_calls");
                        if (tcArr.isArray()) {
                            for (JsonNode tc : tcArr) {
                                int idx = tc.path("index").asInt(0);
                                if (tc.has("id") && !tc.path("id").isNull()) {
                                    tcIds.computeIfAbsent(idx, k -> new StringBuilder()).append(tc.path("id").asText(""));
                                }
                                JsonNode fn = tc.path("function");
                                if (fn.has("name") && !fn.path("name").isNull()) {
                                    tcNames.computeIfAbsent(idx, k -> new StringBuilder()).append(fn.path("name").asText(""));
                                }
                                if (fn.has("arguments") && !fn.path("arguments").isNull()) {
                                    tcArgs.computeIfAbsent(idx, k -> new StringBuilder()).append(fn.path("arguments").asText(""));
                                }
                            }
                        }
                    }
                }
                List<ToolCall> toolCalls = new ArrayList<>();
                for (Integer idx : tcNames.keySet()) {
                    toolCalls.add(new ToolCall(
                        tcIds.getOrDefault(idx, new StringBuilder("call_" + idx)).toString(),
                        tcNames.get(idx).toString(),
                        tcArgs.getOrDefault(idx, new StringBuilder("{}")).toString()));
                }
                int latency = (int) (System.currentTimeMillis() - start);
                recordCallLog(scene, model, actor, promptTokens, completionTokens, latency, "OK", null);
                return new ChatResult(fullContent.toString(), toolCalls, model.modelId(), model.modelName(),
                    promptTokens, completionTokens, false);
            } catch (Exception e) {
                int latency = (int) (System.currentTimeMillis() - start);
                recordCallLog(scene, model, actor, 0, 0, latency, "ERROR", truncate(e.getMessage(), 500));
                if (e instanceof GatewayException ge) throw ge;
                throw new GatewayException("流式模型调用失败: " + e.getMessage(), e);
            }
        });
    }

    public List<String> embed(Actor actor, List<String> inputs) {
        if (inputs == null || inputs.isEmpty()) return List.of();
        RouteConfig route = resolveRoute("embedding");
        if (route.primary() == null && route.fallback() == null) {
            return Collections.nCopies(inputs.size(), null);
        }
        return executeWithFallbackRaw(route.primary(), route.fallback(), model -> {
            checkDailyQuota(model);
            long start = System.currentTimeMillis();
            try {
                JsonNode resp = postJson(model, "/embeddings", Map.of("model", model.modelName(), "input", inputs));
                JsonNode data = resp.path("data");
                if (!data.isArray() || data.size() != inputs.size()) {
                    throw new GatewayException("向量服务返回了不完整的结果");
                }
                List<String> vectors = new ArrayList<>(Collections.nCopies(inputs.size(), null));
                for (JsonNode item : data) {
                    int idx = item.path("index").asInt(-1);
                    JsonNode emb = item.path("embedding");
                    if (idx < 0 || idx >= inputs.size() || !emb.isArray() || emb.isEmpty()) {
                        throw new GatewayException("向量服务返回了无效结果");
                    }
                    // Only store in vector(1536) column if dimensions match 1536
                    vectors.set(idx, emb.size() == 1536 ? emb.toString() : null);
                }
                int promptTokens = resp.path("usage").path("prompt_tokens").asInt(0);
                int latency = (int) (System.currentTimeMillis() - start);
                recordCallLog("embedding", model, actor, promptTokens, 0, latency, "OK", null);
                return vectors;
            } catch (Exception e) {
                int latency = (int) (System.currentTimeMillis() - start);
                recordCallLog("embedding", model, actor, 0, 0, latency, "ERROR", truncate(e.getMessage(), 500));
                if (e instanceof GatewayException ge) throw ge;
                throw new GatewayException("向量调用失败: " + e.getMessage(), e);
            }
        });
    }

    // --- Testable Helpers ---

    static ChatResult executeWithFallback(ResolvedModel primary, ResolvedModel fallback,
                                          Function<ResolvedModel, ChatResult> invoker) {
        if (primary == null && fallback == null) {
            throw new GatewayException("当前场景未配置可用模型");
        }
        if (primary != null) {
            try {
                return invoker.apply(primary);
            } catch (RuntimeException primaryErr) {
                if (fallback == null) throw primaryErr;
                LOG.warn("Primary model {} failed ({}), switching to fallback {}",
                    primary.modelName(), primaryErr.getMessage(), fallback.modelName());
                ChatResult fb = invoker.apply(fallback);
                return new ChatResult(fb.content(), fb.toolCalls(), fb.modelId(), fb.modelName(),
                    fb.promptTokens(), fb.completionTokens(), true);
            }
        }
        ChatResult fb = invoker.apply(fallback);
        return new ChatResult(fb.content(), fb.toolCalls(), fb.modelId(), fb.modelName(),
            fb.promptTokens(), fb.completionTokens(), true);
    }

    static <T> T executeWithFallbackRaw(ResolvedModel primary, ResolvedModel fallback,
                                        Function<ResolvedModel, T> invoker) {
        if (primary == null && fallback == null) throw new GatewayException("当前场景未配置可用模型");
        if (primary != null) {
            try {
                return invoker.apply(primary);
            } catch (RuntimeException primaryErr) {
                if (fallback == null) throw primaryErr;
                return invoker.apply(fallback);
            }
        }
        return invoker.apply(fallback);
    }

    static BigDecimal calculateCost(int promptTokens, int completionTokens,
                                    BigDecimal inputPricePer1k, BigDecimal outputPricePer1k) {
        BigDecimal inP = inputPricePer1k == null ? BigDecimal.ZERO : inputPricePer1k;
        BigDecimal outP = outputPricePer1k == null ? BigDecimal.ZERO : outputPricePer1k;
        BigDecimal inCost = BigDecimal.valueOf(promptTokens).multiply(inP)
            .divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP);
        BigDecimal outCost = BigDecimal.valueOf(completionTokens).multiply(outP)
            .divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP);
        return inCost.add(outCost);
    }

    // --- Internal ---

    private ResolvedModel loadResolvedModel(Long modelId) {
        if (modelId == null) return null;
        List<ResolvedModel> list = jdbc.query("""
            SELECT m.id AS model_id, m.provider_id, m.model_name, m.model_type,
                   m.input_price_per_1k, m.output_price_per_1k,
                   p.adapter_type, p.base_url, p.api_key_encrypted, p.cli_command, p.mcp_endpoint, p.extra_config,
                   p.daily_token_limit
            FROM ai_model m JOIN ai_provider p ON p.id = m.provider_id
            WHERE m.id = :id AND m.enabled AND p.enabled
            """, Map.of("id", modelId), (rs, n) -> new ResolvedModel(
            rs.getLong("model_id"), rs.getLong("provider_id"), rs.getString("model_name"),
            rs.getString("model_type"), rs.getString("adapter_type"), rs.getString("base_url"),
            cipher.decrypt(rs.getString("api_key_encrypted")),
            rs.getString("cli_command"), rs.getString("mcp_endpoint"), rs.getString("extra_config"),
            rs.getInt("daily_token_limit"),
            rs.getBigDecimal("input_price_per_1k"), rs.getBigDecimal("output_price_per_1k")));
        return list.isEmpty() ? null : list.getFirst();
    }

    // --- CLI & MCP Adapters ---

    private Map<String, Object> testCliProvider(String cliCommand) {
        long start = System.currentTimeMillis();
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            List<String> args = parseCommandArgs(cliCommand);
            if (args.isEmpty()) throw new IllegalArgumentException("CLI 命令为空");
            Process proc = new ProcessBuilder(args.getFirst(), "--version")
                .redirectErrorStream(true).start();
            String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            boolean finished = proc.waitFor(10, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                throw new GatewayException("CLI 探活超时");
            }
            long latency = System.currentTimeMillis() - start;
            boolean ok = proc.exitValue() == 0;
            result.put("ok", ok);
            result.put("statusCode", proc.exitValue());
            result.put("latencyMs", latency);
            result.put("models", List.of());
            result.put("message", ok ? ("CLI 可用: " + truncate(output, 120)) : ("CLI 退出码 " + proc.exitValue() + ": " + truncate(output, 120)));
            return result;
        } catch (Exception e) {
            result.put("ok", false);
            result.put("statusCode", -1);
            result.put("latencyMs", System.currentTimeMillis() - start);
            result.put("models", List.of());
            result.put("message", "CLI 不可用: " + e.getMessage());
            return result;
        }
    }

    private Map<String, Object> testMcpProvider(String mcpEndpoint, String apiKey) {
        long start = System.currentTimeMillis();
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            if (mcpEndpoint == null || mcpEndpoint.isBlank()) {
                throw new IllegalArgumentException("MCP 端点为空");
            }
            Map<String, Object> payload = Map.of(
                "jsonrpc", "2.0",
                "id", 1,
                "method", "initialize",
                "params", Map.of(
                    "protocolVersion", "2024-11-05",
                    "capabilities", Map.of(),
                    "clientInfo", Map.of("name", "peraon-platform", "version", "1.0.0")
                )
            );
            var builder = HttpRequest.newBuilder(URI.create(mcpEndpoint))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload)));
            if (apiKey != null && !apiKey.isBlank()) builder.header("Authorization", "Bearer " + apiKey);
            HttpResponse<String> resp = httpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
            long latency = System.currentTimeMillis() - start;
            boolean ok = resp.statusCode() / 100 == 2;
            result.put("ok", ok);
            result.put("statusCode", resp.statusCode());
            result.put("latencyMs", latency);
            result.put("models", List.of());
            result.put("message", ok ? "MCP 服务连接成功" : "MCP HTTP " + resp.statusCode());
            return result;
        } catch (Exception e) {
            result.put("ok", false);
            result.put("statusCode", 0);
            result.put("latencyMs", System.currentTimeMillis() - start);
            result.put("models", List.of());
            result.put("message", "MCP 连接失败: " + e.getMessage());
            return result;
        }
    }

    private String invokeCli(ResolvedModel model, List<Map<String, Object>> messages) throws IOException, InterruptedException {
        String prompt = formatMessagesAsPrompt(messages);
        List<String> rawArgs = parseCommandArgs(model.cliCommand());
        if (rawArgs.isEmpty()) throw new GatewayException("CLI 命令行未配置");
        List<String> args = new ArrayList<>(rawArgs.size());
        boolean hasPlaceholder = false;
        for (String a : rawArgs) {
            if (a.contains("{prompt}")) {
                args.add(a.replace("{prompt}", prompt));
                hasPlaceholder = true;
            } else {
                args.add(a);
            }
        }
        Process proc = new ProcessBuilder(args).start();
        if (!hasPlaceholder) {
            try (OutputStream os = proc.getOutputStream()) {
                os.write(prompt.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
        } else {
            proc.getOutputStream().close();
        }
        String stdout = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        boolean finished = proc.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            proc.destroyForcibly();
            throw new GatewayException("CLI 执行超时 (60s)");
        }
        if (proc.exitValue() != 0) {
            throw new GatewayException("CLI 执行失败 (exit " + proc.exitValue() + "): " + truncate(stderr.isBlank() ? stdout : stderr, 200));
        }
        return stdout.strip();
    }

    private String invokeMcp(ResolvedModel model, List<Map<String, Object>> messages) throws IOException, InterruptedException {
        if (model.mcpEndpoint() == null || model.mcpEndpoint().isBlank()) {
            throw new GatewayException("MCP 服务端点未配置");
        }
        String prompt = formatMessagesAsPrompt(messages);
        String toolName = extractMcpToolName(model.extraConfig(), model.modelName());
        Map<String, Object> payload = Map.of(
            "jsonrpc", "2.0",
            "id", 1,
            "method", "tools/call",
            "params", Map.of(
                "name", toolName,
                "arguments", Map.of("prompt", prompt, "messages", messages, "model", model.modelName())
            )
        );
        var builder = HttpRequest.newBuilder(URI.create(model.mcpEndpoint()))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload)));
        if (model.apiKey() != null && !model.apiKey().isBlank()) {
            builder.header("Authorization", "Bearer " + model.apiKey());
        }
        HttpResponse<String> resp = httpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() / 100 != 2) {
            throw new GatewayException("MCP 服务 HTTP " + resp.statusCode() + ": " + truncate(resp.body(), 200));
        }
        JsonNode root = json.readTree(resp.body());
        if (root.has("error") && !root.path("error").isNull()) {
            throw new GatewayException("MCP 错误: " + root.path("error").path("message").asText(root.path("error").toString()));
        }
        return extractMcpText(root.path("result"));
    }

    static String formatMessagesAsPrompt(List<Map<String, Object>> messages) {
        if (messages == null || messages.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> m : messages) {
            String role = String.valueOf(m.getOrDefault("role", "user"));
            Object content = m.get("content");
            if (content == null) continue;
            if (!sb.isEmpty()) sb.append("\n\n");
            sb.append('[').append(role).append("]\n").append(content);
        }
        return sb.toString();
    }

    static List<String> parseCommandArgs(String command) {
        if (command == null || command.isBlank()) return List.of();
        List<String> args = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        char quoteChar = 0;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (inQuotes) {
                if (c == quoteChar) {
                    inQuotes = false;
                } else {
                    cur.append(c);
                }
            } else if (c == '"' || c == '\'') {
                inQuotes = true;
                quoteChar = c;
            } else if (Character.isWhitespace(c)) {
                if (!cur.isEmpty()) {
                    args.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (!cur.isEmpty()) args.add(cur.toString());
        return args;
    }

    private String extractMcpToolName(String extraConfig, String defaultName) {
        if (extraConfig != null && !extraConfig.isBlank()) {
            try {
                String t = json.readTree(extraConfig).path("toolName").asText("");
                if (!t.isBlank()) return t;
            } catch (Exception ignored) {}
        }
        return defaultName;
    }

    private static String extractMcpText(JsonNode result) {
        if (result == null || result.isMissingNode() || result.isNull()) return "";
        JsonNode content = result.path("content");
        if (content.isArray() && !content.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode item : content) {
                String text = item.path("text").asText("");
                if (!text.isEmpty()) {
                    if (!sb.isEmpty()) sb.append('\n');
                    sb.append(text);
                }
            }
            if (!sb.isEmpty()) return sb.toString();
        }
        if (result.has("text")) return result.path("text").asText("");
        return result.isTextual() ? result.asText("") : result.toString();
    }

    private void checkDailyQuota(ResolvedModel model) {
        if (model.dailyTokenLimit() <= 0) return;
        OffsetDateTime todayStart = LocalDate.now(SHANGHAI).atStartOfDay().atOffset(SHANGHAI);
        Long used = jdbc.queryForObject("""
            SELECT COALESCE(sum(l.total_tokens), 0)
            FROM ai_call_log l JOIN ai_model m ON m.id = l.model_id
            WHERE m.provider_id = :pid AND l.created_at >= :todayStart
            """, Map.of("pid", model.providerId(), "todayStart", todayStart), Long.class);
        if (used != null && used >= model.dailyTokenLimit()) {
            throw new GatewayException("供应商今日 Token 额度已达上限 (" + model.dailyTokenLimit() + ")");
        }
    }

    private JsonNode postJson(ResolvedModel model, String path, Object payload) throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(URI.create(model.baseUrl() + path))
            .timeout(Duration.ofSeconds(45))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload)));
        if (!model.apiKey().isBlank()) builder.header("Authorization", "Bearer " + model.apiKey());
        var resp = httpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() / 100 != 2) {
            throw new GatewayException("模型服务 HTTP " + resp.statusCode() + ": " + truncate(resp.body(), 200));
        }
        return json.readTree(resp.body());
    }

    private List<ToolCall> parseToolCalls(JsonNode node) {
        if (node == null || !node.isArray() || node.isEmpty()) return List.of();
        List<ToolCall> list = new ArrayList<>();
        for (JsonNode tc : node) {
            String id = tc.path("id").asText("call_" + list.size());
            String name = tc.path("function").path("name").asText("");
            String args = tc.path("function").path("arguments").asText("{}");
            if (!name.isBlank()) list.add(new ToolCall(id, name, args));
        }
        return list;
    }

    private void recordCallLog(String scene, ResolvedModel model, Actor actor, int promptTokens, int completionTokens,
                               int latencyMs, String status, String errorMessage) {
        try {
            int total = promptTokens + completionTokens;
            BigDecimal cost = calculateCost(promptTokens, completionTokens,
                model.inputPricePer1k(), model.outputPricePer1k());
            jdbc.update("""
                INSERT INTO ai_call_log (scene, model_id, model_name, user_id, department_id,
                    prompt_tokens, completion_tokens, total_tokens, latency_ms, status, cost_cny, error_message)
                VALUES (:scene, :mid, :mname, :uid, :did, :pt, :ct, :tt, :lat, :status, :cost, :err)
                """, new MapSqlParameterSource()
                .addValue("scene", scene).addValue("mid", model.modelId()).addValue("mname", model.modelName())
                .addValue("uid", actor == null ? null : actor.id())
                .addValue("did", actor == null ? null : actor.departmentId())
                .addValue("pt", promptTokens).addValue("ct", completionTokens).addValue("tt", total)
                .addValue("lat", latencyMs).addValue("status", status).addValue("cost", cost)
                .addValue("err", errorMessage));
        } catch (Exception e) {
            LOG.warn("Failed to record ai_call_log: {}", e.getMessage());
        }
    }

    static String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) throw HttpError.bad("Base URL 不能为空");
        String url = raw.strip().replaceAll("/+$", "");
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw HttpError.bad("Base URL 格式无效");
        }
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw HttpError.bad("Base URL 必须是有效的 HTTP(S) 地址，不能包含认证信息或查询参数");
        }
        return url;
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }
}
