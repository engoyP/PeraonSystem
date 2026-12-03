package com.peraon.platform.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ModelClient {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json;
    private final String base;
    private final String token;
    private final String chatModel;
    private final String embeddingModel;

    public ModelClient(ObjectMapper json, @Value("${platform.ai.base-url}") String base,
                       @Value("${platform.ai.api-key}") String token, @Value("${platform.ai.chat-model}") String chatModel,
                       @Value("${platform.ai.embedding-model}") String embeddingModel) {
        this.json = json;
        this.base = base.strip().replaceAll("/+$", "");
        this.token = token;
        this.chatModel = chatModel.strip();
        this.embeddingModel = embeddingModel.strip();
        if (!this.base.isBlank()) {
            URI uri = URI.create(this.base);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
                throw new IllegalArgumentException("AI_BASE_URL must be an HTTP(S) endpoint without credentials or a query");
            }
        }
    }

    public boolean canEmbed() { return !base.isBlank() && !embeddingModel.isBlank(); }
    public boolean canChat() { return !base.isBlank() && !chatModel.isBlank(); }
    public String embeddingModel() { return embeddingModel; }

    public List<String> embed(List<String> inputs) {
        if (!canEmbed()) return Collections.nCopies(inputs.size(), null);
        if (inputs.isEmpty()) return List.of();
        JsonNode data = post("/embeddings", Map.of("model", embeddingModel, "input", inputs)).path("data");
        if (!data.isArray() || data.size() != inputs.size()) throw new ModelFailure("向量服务返回了不完整的结果");
        List<String> vectors = new ArrayList<>(Collections.nCopies(inputs.size(), null));
        for (JsonNode item : data) {
            int index = item.path("index").asInt(-1);
            JsonNode embedding = item.path("embedding");
            if (index < 0 || index >= inputs.size() || vectors.get(index) != null || !embedding.isArray()
                    || embedding.isEmpty() || embedding.size() > 16000) throw new ModelFailure("向量服务返回了无效结果");
            for (JsonNode value : embedding) {
                if (!value.isNumber() || !Float.isFinite(value.floatValue())) throw new ModelFailure("向量包含无效数值");
            }
            vectors.set(index, embedding.toString());
        }
        return vectors;
    }

    public String answer(String system, String prompt) {
        JsonNode response = post("/chat/completions", Map.of("model", chatModel, "messages", List.of(
                Map.of("role", "system", "content", system), Map.of("role", "user", "content", prompt))));
        String answer = response.path("choices").path(0).path("message").path("content").asText("").strip();
        if (answer.isBlank() || answer.length() > 20000) throw new ModelFailure("模型未返回有效文字");
        return answer;
    }

    private JsonNode post(String path, Object payload) {
        try {
            var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload)));
            if (!token.isBlank()) builder.header("Authorization", "Bearer " + token);
            var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) throw new ModelFailure("模型服务 HTTP " + response.statusCode());
            return json.readTree(response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelFailure("模型请求已中断");
        } catch (IOException e) {
            throw new ModelFailure("模型服务连接或响应异常");
        }
    }

    public static class ModelFailure extends RuntimeException {
        public ModelFailure(String message) { super(message); }
    }
}
