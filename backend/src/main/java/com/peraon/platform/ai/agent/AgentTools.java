package com.peraon.platform.ai.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.peraon.platform.ai.knowledge.KnowledgeBaseService;
import com.peraon.platform.analytics.Metrics;
import com.peraon.platform.core.Actor;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.production.ProductionService;
import com.peraon.platform.quality.QualityAccess;
import com.peraon.platform.workforce.WorkforceService;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class AgentTools {
    private static final ZoneOffset SHANGHAI = ZoneOffset.ofHours(8);

    private final ProductionService production;
    private final WorkforceService workforce;
    private final Metrics metrics;
    private final QualityAccess qualityAccess;
    private final KnowledgeBaseService knowledgeBase;
    private final NamedParameterJdbcTemplate jdbc;

    public AgentTools(ProductionService production, WorkforceService workforce, Metrics metrics,
                      QualityAccess qualityAccess, KnowledgeBaseService knowledgeBase,
                      NamedParameterJdbcTemplate jdbc) {
        this.production = production;
        this.workforce = workforce;
        this.metrics = metrics;
        this.qualityAccess = qualityAccess;
        this.knowledgeBase = knowledgeBase;
        this.jdbc = jdbc;
    }

    public record ToolOutcome(String toolName, boolean ok, Object data, List<KnowledgeBaseService.SearchHit> hits) {}

    public List<Map<String, Object>> toolDefinitions() {
        return List.of(
            toolDef("query_production", "查询生产计划、进度达成率、在制品、停线记录或生产 KPI", Map.of(
                "action", Map.of("type", "string", "enum", List.of("progress", "plans", "downtime", "kpi"),
                    "description", "查询类型：progress 进度总览, plans 计划列表, downtime 停线记录, kpi 生产指标"),
                "status", Map.of("type", "string", "description", "可选，计划状态过滤"),
                "search", Map.of("type", "string", "description", "可选，计划号或产品搜索"),
                "openOnly", Map.of("type", "boolean", "description", "可选，停线查询是否仅看未关闭")
            ), List.of("action")),
            toolDef("query_quality", "查询品质异常单、分类统计与趋势指标", Map.of(
                "action", Map.of("type", "string", "enum", List.of("metrics", "tickets"),
                    "description", "metrics 统计指标, tickets 异常单列表"),
                "status", Map.of("type", "string", "description", "可选，状态过滤"),
                "product", Map.of("type", "string", "description", "可选，产品过滤"),
                "category", Map.of("type", "string", "description", "可选，分类过滤"),
                "search", Map.of("type", "string", "description", "可选，关键词")
            ), List.of("action")),
            toolDef("query_workforce", "查询班组、排班日历、技能矩阵与绩效汇总", Map.of(
                "action", Map.of("type", "string", "enum", List.of("teams", "roster", "skill_matrix", "performance"),
                    "description", "查询类型"),
                "groupBy", Map.of("type", "string", "enum", List.of("EMPLOYEE", "TEAM"), "description", "绩效分组维度")
            ), List.of("action")),
            toolDef("search_knowledge", "在企业知识库中检索工艺 SOP、受控资料与历史品质案例", Map.of(
                "query", Map.of("type", "string", "description", "检索关键词或问题"),
                "topK", Map.of("type", "integer", "description", "返回条数，默认 5")
            ), List.of("query")),
            toolDef("draft_8d", "根据品质异常单生成 8D 报告草稿（只读，不写入数据库）", Map.of(
                "ticketId", Map.of("type", "integer", "description", "品质异常单 ID")
            ), List.of("ticketId")),
            toolDef("analyze_root_cause", "汇总同类品质异常、关联停线记录，给出 5Why 与鱼骨图分析建议", Map.of(
                "ticketId", Map.of("type", "integer", "description", "可选，异常单 ID"),
                "productCode", Map.of("type", "string", "description", "可选，产品编码"),
                "categoryCode", Map.of("type", "string", "description", "可选，异常分类编码")
            ), List.of()),
            toolDef("generate_report", "生成生产与品质日报或周报（Markdown 格式）", Map.of(
                "period", Map.of("type", "string", "enum", List.of("daily", "weekly"), "description", "daily 日报, weekly 周报")
            ), List.of("period")),
            toolDef("get_overdue_tickets", "查询当前已超期或即将超期的品质异常单及当前阶段", Map.of(
                "limit", Map.of("type", "integer", "description", "返回条数，默认 15")
            ), List.of()),
            toolDef("get_expiring_certificates", "查询指定天数内即将过期或已过期的员工技能证书", Map.of(
                "days", Map.of("type", "integer", "description", "预警天数，默认 30")
            ), List.of()),
            toolDef("get_production_yield_summary", "按产品汇总近期报工产量、不良数与一次良率", Map.of(
                "days", Map.of("type", "integer", "description", "统计天数，默认 7")
            ), List.of())
        );
    }

    public ToolOutcome execute(Actor actor, String toolName, JsonNode args) {
        try {
            return switch (toolName) {
                case "query_production" -> executeQueryProduction(actor, args);
                case "query_quality" -> executeQueryQuality(actor, args);
                case "query_workforce" -> executeQueryWorkforce(actor, args);
                case "search_knowledge" -> executeSearchKnowledge(actor, args);
                case "draft_8d" -> executeDraft8d(actor, args);
                case "analyze_root_cause" -> executeAnalyzeRootCause(actor, args);
                case "generate_report" -> executeGenerateReport(actor, args);
                case "get_overdue_tickets" -> executeOverdueTickets(actor, args);
                case "get_expiring_certificates" -> executeExpiringCertificates(actor, args);
                case "get_production_yield_summary" -> executeProductionYieldSummary(actor, args);
                default -> new ToolOutcome(toolName, false, Map.of("error", "未知工具: " + toolName), List.of());
            };
        } catch (HttpError e) {
            return new ToolOutcome(toolName, false, Map.of("error", e.getMessage(), "status", e.status().value()), List.of());
        } catch (Exception e) {
            return new ToolOutcome(toolName, false, Map.of("error", "工具执行失败: " + e.getMessage()), List.of());
        }
    }

    private ToolOutcome executeQueryProduction(Actor actor, JsonNode args) {
        actor.require("production.read");
        String action = text(args, "action", "progress");
        Object data = switch (action) {
            case "plans" -> production.listPlans(actor, optText(args, "status"), optText(args, "search"), null, 20, 0);
            case "downtime" -> production.listDowntime(actor, null, args != null && args.path("openOnly").asBoolean(false));
            case "kpi" -> production.getKpi(actor, null, null);
            default -> production.getProgress(actor);
        };
        return new ToolOutcome("query_production", true, data, List.of());
    }

    private ToolOutcome executeQueryQuality(Actor actor, JsonNode args) {
        actor.require("quality.read");
        String action = text(args, "action", "metrics");
        if ("tickets".equals(action)) {
            Map<String, Object> params = new HashMap<>();
            String pred = qualityAccess.predicate(actor, "q", params);
            StringBuilder sql = new StringBuilder("""
                SELECT q.id, q.number, q.kind, q.title, q.status, q.product_code, q.category_code,
                       q.severity_code, q.occurred_on, q.created_at
                FROM quality_ticket q WHERE """).append(pred);
            String status = optText(args, "status");
            if (status != null) {
                sql.append(" AND q.status = :status");
                params.put("status", status);
            }
            String product = optText(args, "product");
            if (product != null) {
                sql.append(" AND q.product_code ILIKE :product");
                params.put("product", "%" + product + "%");
            }
            String search = optText(args, "search");
            if (search != null) {
                sql.append(" AND (q.title ILIKE :search OR q.number ILIKE :search)");
                params.put("search", "%" + search + "%");
            }
            sql.append(" ORDER BY q.id DESC LIMIT 20");
            return new ToolOutcome("query_quality", true, jdbc.queryForList(sql.toString(), params), List.of());
        }
        Metrics.Report report = metrics.query(actor, null, null, optText(args, "product"), optText(args, "category"), null);
        return new ToolOutcome("query_quality", true, report, List.of());
    }

    private ToolOutcome executeQueryWorkforce(Actor actor, JsonNode args) {
        actor.require("workforce.read");
        String action = text(args, "action", "teams");
        Object data = switch (action) {
            case "roster" -> workforce.getRoster(actor, null, null, null, null);
            case "skill_matrix" -> workforce.getSkillMatrix(actor, null, null, 30);
            case "performance" -> workforce.performanceSummary(actor, null, null, text(args, "groupBy", "EMPLOYEE"), null);
            default -> workforce.listTeams(actor);
        };
        return new ToolOutcome("query_workforce", true, data, List.of());
    }

    private ToolOutcome executeSearchKnowledge(Actor actor, JsonNode args) {
        String query = text(args, "query", "");
        int topK = args != null && args.has("topK") ? args.path("topK").asInt(5) : 5;
        List<KnowledgeBaseService.SearchHit> hits = knowledgeBase.search(actor, query, null, topK);
        return new ToolOutcome("search_knowledge", true, Map.of("query", query, "count", hits.size(), "hits", hits), hits);
    }

    private ToolOutcome executeDraft8d(Actor actor, JsonNode args) {
        actor.require("quality.read");
        long ticketId = args == null ? 0 : args.path("ticketId").asLong(0);
        if (ticketId <= 0) throw HttpError.bad("请提供有效的异常单 ID (ticketId)");
        qualityAccess.requireView(actor, ticketId);

        Map<String, Object> ticket = jdbc.queryForMap("""
            SELECT q.id, q.number, q.title, q.description, q.product_code, q.batch_code,
                   q.category_code, q.severity_code, q.status, q.containment, q.root_cause,
                   q.responsibility, q.case_summary, reporter.display_name AS reporter_name,
                   assignee.display_name AS assignee_name
            FROM quality_ticket q
            JOIN app_user reporter ON reporter.id = q.reporter_id
            JOIN app_user assignee ON assignee.id = q.assignee_id
            WHERE q.id = :id
            """, Map.of("id", ticketId));
        List<Map<String, Object>> measures = jdbc.queryForList("""
            SELECT m.description, m.status, m.due_date, u.display_name AS responsible_name
            FROM quality_measure m JOIN app_user u ON u.id = m.responsible_id
            WHERE m.ticket_id = :id ORDER BY m.id
            """, Map.of("id", ticketId));

        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("draftOnly", true);
        draft.put("ticketId", ticketId);
        draft.put("ticketNumber", ticket.get("number"));
        draft.put("D1_team", "负责人: " + ticket.get("assignee_name") + "，提报人: " + ticket.get("reporter_name"));
        draft.put("D2_problem", ticket.get("title") + "（产品: " + nvl(ticket.get("product_code"))
            + "，批次: " + nvl(ticket.get("batch_code")) + "）— " + nvl(ticket.get("description")));
        draft.put("D3_containment", nvl(ticket.get("containment"), "待补充临时围堵与隔离措施"));
        draft.put("D4_rootCause", nvl(ticket.get("root_cause"), "待通过 5Why / 鱼骨图进一步验证根本原因"));
        draft.put("D5_permanentActions", measures.isEmpty() ? List.of("待制定永久纠正措施") : measures);
        draft.put("D6_verification", "待跟踪改善措施闭环与连续 3 批抽检验证");
        draft.put("D7_prevention", "建议同步更新控制计划（CP）、作业指导书（SOP）及 FMEA");
        draft.put("D8_closure", "待质量主管复核关闭并发布为标准案例");
        return new ToolOutcome("draft_8d", true, draft, List.of());
    }

    private ToolOutcome executeAnalyzeRootCause(Actor actor, JsonNode args) {
        actor.require("quality.read");
        Long ticketId = args != null && args.path("ticketId").asLong(0) > 0 ? args.path("ticketId").asLong() : null;
        String productCode = optText(args, "productCode");
        String categoryCode = optText(args, "categoryCode");

        Map<String, Object> targetTicket = null;
        if (ticketId != null) {
            qualityAccess.requireView(actor, ticketId);
            targetTicket = jdbc.queryForMap("""
                SELECT id, number, title, description, product_code, category_code, root_cause
                FROM quality_ticket WHERE id = :id
                """, Map.of("id", ticketId));
            if (productCode == null) productCode = (String) targetTicket.get("product_code");
            if (categoryCode == null) categoryCode = (String) targetTicket.get("category_code");
        }

        Map<String, Object> params = new HashMap<>();
        String pred = qualityAccess.predicate(actor, "q", params);
        StringBuilder simSql = new StringBuilder("""
            SELECT q.id, q.number, q.title, q.product_code, q.category_code, q.root_cause, q.status
            FROM quality_ticket q WHERE """).append(pred);
        if (ticketId != null) {
            simSql.append(" AND q.id <> :tid");
            params.put("tid", ticketId);
        }
        if (productCode != null) {
            simSql.append(" AND q.product_code = :pcode");
            params.put("pcode", productCode);
        }
        if (categoryCode != null) {
            simSql.append(" AND q.category_code = :ccode");
            params.put("ccode", categoryCode);
        }
        simSql.append(" ORDER BY q.id DESC LIMIT 8");
        List<Map<String, Object>> similarTickets = jdbc.queryForList(simSql.toString(), params);

        List<Map<String, Object>> relatedDowntime = List.of();
        if (actor.has("production.read")) {
            relatedDowntime = production.listDowntime(actor, null, false).stream().limit(5).toList();
        }

        Map<String, Object> analysis = new LinkedHashMap<>();
        analysis.put("targetTicket", targetTicket);
        analysis.put("similarTickets", similarTickets);
        analysis.put("relatedDowntime", relatedDowntime);
        analysis.put("fiveWhyTemplate", List.of(
            "Why 1: 为什么会出现该不良/异常现象？（核查首件与巡检记录）",
            "Why 2: 为什么工艺参数或作业过程偏离标准？",
            "Why 3: 为什么防错/报警机制未能拦截？",
            "Why 4: 为什么点检或维护未提前发现隐患？",
            "Why 5: 管理制度或标准文件存在哪些缺口？"
        ));
        analysis.put("fishbone6M", Map.of(
            "人(Man)", "核查操作员技能资质与交接班记录",
            "机(Machine)", "核查相关产线停线记录与设备点检参数",
            "料(Material)", "核查来料批次差异与供应商检验报告",
            "法(Method)", "核查 SOP 作业指导书版本与工艺参数设定",
            "环(Environment)", "核查温湿度与现场 5S 状态",
            "测(Measurement)", "核查量具校准状态与抽检频次"
        ));
        return new ToolOutcome("analyze_root_cause", true, analysis, List.of());
    }

    private ToolOutcome executeGenerateReport(Actor actor, JsonNode args) {
        String period = text(args, "period", "daily");
        LocalDate today = LocalDate.now(SHANGHAI);
        LocalDate from = "weekly".equals(period) ? today.minusDays(6) : today;
        StringBuilder md = new StringBuilder();
        md.append("# ").append("weekly".equals(period) ? "工厂周报" : "工厂日报")
          .append("（").append(from).append(" 至 ").append(today).append("）\n\n");

        boolean anyData = false;
        if (actor.has("production.read")) {
            anyData = true;
            Map<String, Object> prog = production.getProgress(actor);
            Map<String, Object> kpi = production.getKpi(actor, from, today);
            md.append("## 一、生产执行\n");
            md.append("- 生产进度汇总：").append(prog.get("summary")).append("\n");
            md.append("- 关键 KPI：").append(kpi).append("\n\n");
        }
        if (actor.has("quality.read")) {
            anyData = true;
            Metrics.Report qm = metrics.query(actor, from, today, null, null, null);
            md.append("## 二、品质管理\n");
            md.append("- 异常单总数：").append(qm.total()).append("，已结案：").append(qm.closed())
              .append("，逾期措施：").append(qm.overdueMeasures()).append("\n\n");
        }
        if (actor.has("workforce.read")) {
            anyData = true;
            Map<String, Object> perf = workforce.performanceSummary(actor, from, today, "TEAM", null);
            md.append("## 三、人员与班组绩效\n");
            md.append("- 班组绩效汇总：").append(perf.get("items")).append("\n\n");
        }
        if (!anyData) {
            throw HttpError.forbidden();
        }
        return new ToolOutcome("generate_report", true, Map.of("period", period, "from", from.toString(),
            "to", today.toString(), "markdown", md.toString()), List.of());
    }

    private ToolOutcome executeOverdueTickets(Actor actor, JsonNode args) {
        actor.require("quality.read");
        int limit = args != null && args.has("limit") ? Math.min(50, Math.max(1, args.path("limit").asInt(15))) : 15;
        Map<String, Object> params = new HashMap<>();
        String pred = qualityAccess.predicate(actor, "q", params);
        params.put("limit", limit);
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT q.id, q.number, q.title, q.product_code, q.status,
                   st.stage AS current_stage, st.due_at AS stage_due_at,
                   (st.due_at < NOW()) AS overdue,
                   u.display_name AS assignee_name
            FROM quality_ticket q
            JOIN quality_stage_timing st ON st.ticket_id = q.id AND st.completed_at IS NULL
            LEFT JOIN app_user u ON u.id = q.assignee_id
            WHERE """ + pred + """
              AND q.status NOT IN ('CLOSED', 'DRAFT')
              AND st.due_at <= NOW() + INTERVAL '2 days'
            ORDER BY st.due_at ASC
            LIMIT :limit
            """, params);
        return new ToolOutcome("get_overdue_tickets", true, Map.of("count", rows.size(), "items", rows), List.of());
    }

    private ToolOutcome executeExpiringCertificates(Actor actor, JsonNode args) {
        actor.require("workforce.read");
        int days = args != null && args.has("days") ? Math.min(180, Math.max(1, args.path("days").asInt(30))) : 30;
        LocalDate cutoff = LocalDate.now(SHANGHAI).plusDays(days);
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT e.emp_no, e.name AS employee_name, sk.name AS skill_name, s.level, s.certified_at, s.expires_at
            FROM employee_skill s
            JOIN employee e ON e.id = s.employee_id
            JOIN skill sk ON sk.id = s.skill_id
            WHERE s.expires_at IS NOT NULL AND s.expires_at <= :cutoff
            ORDER BY s.expires_at ASC
            LIMIT 30
            """, Map.of("cutoff", cutoff));
        return new ToolOutcome("get_expiring_certificates", true, Map.of("days", days, "count", rows.size(), "items", rows), List.of());
    }

    private ToolOutcome executeProductionYieldSummary(Actor actor, JsonNode args) {
        actor.require("production.read");
        int days = args != null && args.has("days") ? Math.min(90, Math.max(1, args.path("days").asInt(7))) : 7;
        LocalDate from = LocalDate.now(SHANGHAI).minusDays(days - 1L);
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT p.product_code, p.product_name,
                   COALESCE(SUM(r.good_qty), 0) AS good_qty,
                   COALESCE(SUM(r.scrap_qty), 0) AS scrap_qty,
                   COALESCE(SUM(r.rework_qty), 0) AS rework_qty,
                   COUNT(r.id) AS report_count
            FROM work_report r
            JOIN work_order_op o ON o.id = r.op_id
            JOIN production_plan p ON p.id = o.plan_id
            WHERE r.end_at >= :fromDate
            GROUP BY p.product_code, p.product_name
            ORDER BY good_qty DESC
            LIMIT 20
            """, Map.of("fromDate", from.atStartOfDay().atOffset(SHANGHAI)));
        List<Map<String, Object>> enriched = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            long good = ((Number) row.get("good_qty")).longValue();
            long scrap = ((Number) row.get("scrap_qty")).longValue();
            long rework = ((Number) row.get("rework_qty")).longValue();
            long total = good + scrap + rework;
            double yieldPct = total == 0 ? 100.0 : Math.round(good * 1000.0 / total) / 10.0;
            Map<String, Object> item = new LinkedHashMap<>(row);
            item.put("yieldPct", yieldPct);
            enriched.add(item);
        }
        return new ToolOutcome("get_production_yield_summary", true, Map.of("days", days, "items", enriched), List.of());
    }

    private static Map<String, Object> toolDef(String name, String description,
                                               Map<String, Object> properties, List<String> required) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("type", "object");
        params.put("properties", properties);
        if (!required.isEmpty()) params.put("required", required);
        return Map.of("type", "function", "function", Map.of(
            "name", name, "description", description, "parameters", params));
    }

    private static String text(JsonNode args, String field, String fallback) {
        if (args == null || !args.has(field) || args.path(field).isNull()) return fallback;
        String v = args.path(field).asText("").strip();
        return v.isEmpty() ? fallback : v;
    }

    private static String optText(JsonNode args, String field) {
        String v = text(args, field, "");
        return v.isEmpty() ? null : v;
    }

    private static String nvl(Object val) {
        return nvl(val, "无");
    }

    private static String nvl(Object val, String def) {
        return val == null || val.toString().isBlank() ? def : val.toString();
    }
}
