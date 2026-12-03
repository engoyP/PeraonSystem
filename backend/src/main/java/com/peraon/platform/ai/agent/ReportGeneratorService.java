package com.peraon.platform.ai.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peraon.platform.ai.gateway.ModelGatewayService;
import com.peraon.platform.analytics.Metrics;
import com.peraon.platform.core.Actor;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.production.ProductionService;
import com.peraon.platform.workforce.WorkforceService;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class ReportGeneratorService {
    private static final Logger LOG = LoggerFactory.getLogger(ReportGeneratorService.class);
    private static final ZoneOffset SHANGHAI = ZoneOffset.ofHours(8);

    private final ModelGatewayService gateway;
    private final ProductionService production;
    private final Metrics metrics;
    private final WorkforceService workforce;
    private final ObjectMapper json;

    public ReportGeneratorService(ModelGatewayService gateway, ProductionService production,
                                  Metrics metrics, WorkforceService workforce, ObjectMapper json) {
        this.gateway = gateway;
        this.production = production;
        this.metrics = metrics;
        this.workforce = workforce;
        this.json = json;
    }

    public record ReportRequest(String type, LocalDate from, LocalDate to, String focus) {}

    public Map<String, Object> generate(Actor actor, ReportRequest req) {
        if (!actor.has("ai.use") && !actor.has("quality.read") && !actor.has("production.read")) {
            throw HttpError.forbidden();
        }
        String type = (req == null || req.type() == null || req.type().isBlank()) ? "comprehensive" : req.type().strip();
        LocalDate today = LocalDate.now(SHANGHAI);
        LocalDate to = (req != null && req.to() != null) ? req.to() : today;
        LocalDate from = (req != null && req.from() != null) ? req.from() : to.minusDays(6);
        String focus = (req != null && req.focus() != null) ? req.focus().strip() : "";

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("type", type);
        snapshot.put("from", from.toString());
        snapshot.put("to", to.toString());

        boolean includeProd = "comprehensive".equals(type) || "production".equals(type);
        boolean includeQuality = "comprehensive".equals(type) || "quality".equals(type);

        if (includeProd && actor.has("production.read")) {
            snapshot.put("productionProgress", production.getProgress(actor));
            snapshot.put("productionKpi", production.getKpi(actor, from, to));
        }
        if (includeQuality && actor.has("quality.read")) {
            snapshot.put("qualityMetrics", metrics.query(actor, from, to, null, null, null));
        }
        if ("comprehensive".equals(type) && actor.has("workforce.read")) {
            snapshot.put("teamPerformance", workforce.performanceSummary(actor, from, to, "TEAM", null));
        }

        String title = switch (type) {
            case "quality" -> "品质管理周报";
            case "production" -> "生产执行周报";
            default -> "制造运营综合周报";
        };

        String markdown;
        String mode = "template";
        String modelName = "";

        if (gateway.hasChatModel("report")) {
            try {
                String dataJson = json.writeValueAsString(snapshot);
                String systemPrompt = """
                    你是制造工厂运营分析专家。请严格基于提供的 JSON 真实数据，撰写一份专业、精炼、可直接用于管理层例会的中文 Markdown 周报。
                    要求：
                    1. 严禁编造数据，未提供的数据不要猜测。
                    2. 结构清晰：包含【核心摘要】、【关键指标表】、【重点风险与异常】、【下周行动建议】。
                    3. 语气客观平实，突出数字与可执行建议。
                    """;
                String userPrompt = "请生成《" + title + "》（周期：" + from + " 至 " + to + "）。"
                        + (focus.isEmpty() ? "" : "\n重点关注方向：" + focus)
                        + "\n\n真实业务数据：\n```json\n" + dataJson + "\n```";

                ModelGatewayService.ChatResult res = gateway.chatCompletion(
                        actor,
                        "report",
                        List.of(
                                Map.of("role", "system", "content", systemPrompt),
                                Map.of("role", "user", "content", userPrompt)
                        ),
                        List.of()
                );
                markdown = res.content();
                mode = "llm";
                modelName = res.modelName() == null ? "" : res.modelName();
            } catch (Exception e) {
                LOG.warn("LLM report generation failed, falling back to template: {}", e.getMessage());
                markdown = buildFallbackMarkdown(title, from, to, snapshot);
            }
        } else {
            markdown = buildFallbackMarkdown(title, from, to, snapshot);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("title", title);
        result.put("type", type);
        result.put("from", from.toString());
        result.put("to", to.toString());
        result.put("mode", mode);
        result.put("model", modelName);
        result.put("markdown", markdown);
        result.put("snapshot", snapshot);
        return result;
    }

    @SuppressWarnings("unchecked")
    private String buildFallbackMarkdown(String title, LocalDate from, LocalDate to, Map<String, Object> snapshot) {
        StringBuilder md = new StringBuilder();
        md.append("# ").append(title).append("\n\n");
        md.append("> 统计周期：").append(from).append(" 至 ").append(to).append("（结构化模板汇总）\n\n");

        if (snapshot.containsKey("productionProgress")) {
            Map<String, Object> prog = (Map<String, Object>) snapshot.get("productionProgress");
            md.append("## 一、生产执行概况\n\n");
            md.append("- 进度汇总：").append(prog.get("summary")).append("\n");
            if (snapshot.containsKey("productionKpi")) {
                md.append("- 关键 KPI：").append(snapshot.get("productionKpi")).append("\n");
            }
            md.append("\n");
        }
        if (snapshot.containsKey("qualityMetrics")) {
            Metrics.Report qm = (Metrics.Report) snapshot.get("qualityMetrics");
            md.append("## 二、品质异常管理\n\n");
            md.append("| 指标 | 数值 |\n| --- | ---: |\n");
            md.append("| 异常单总数 | ").append(qm.total()).append(" |\n");
            md.append("| 已结案 | ").append(qm.closed()).append(" |\n");
            md.append("| 逾期改善措施 | ").append(qm.overdueMeasures()).append(" |\n\n");
        }
        if (snapshot.containsKey("teamPerformance")) {
            Map<String, Object> perf = (Map<String, Object>) snapshot.get("teamPerformance");
            md.append("## 三、班组绩效概况\n\n");
            md.append("- 统计项数：").append(perf.get("items") instanceof List<?> l ? l.size() : 0).append(" 个班组\n\n");
        }
        md.append("## 四、下周行动建议\n\n");
        md.append("1. 优先跟进逾期品质异常单与待验证改善措施，确保按时闭环。\n");
        md.append("2. 复盘本周期高频不良与停线原因，更新对应工位 SOP。\n");
        return md.toString();
    }
}
