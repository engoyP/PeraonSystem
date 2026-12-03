package com.peraon.platform.production;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.workforce.WorkforceService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProductionService {
    public static final ZoneOffset SHANGHAI = ZoneOffset.ofHours(8);
    static final Set<String> DOWNTIME_REASONS = Set.of("EQUIPMENT", "MATERIAL", "QUALITY", "PERSONNEL", "CHANGEOVER", "OTHER");
    static final Map<String, Set<String>> TRANSITIONS = Map.of(
        "DRAFT", Set.of("RELEASED", "CANCELLED"),
        "RELEASED", Set.of("SCHEDULED", "IN_PROGRESS", "CANCELLED"),
        "SCHEDULED", Set.of("IN_PROGRESS", "PAUSED", "CANCELLED"),
        "IN_PROGRESS", Set.of("PAUSED", "COMPLETED"),
        "PAUSED", Set.of("IN_PROGRESS"),
        "COMPLETED", Set.of("CLOSED"),
        "CLOSED", Set.of(),
        "CANCELLED", Set.of()
    );

    private final NamedParameterJdbcTemplate jdbc;
    private final WorkforceService workforce;
    private final Audit audit;

    public ProductionService(NamedParameterJdbcTemplate jdbc, WorkforceService workforce, Audit audit) {
        this.jdbc = jdbc;
        this.workforce = workforce;
        this.audit = audit;
    }

    public record WorkCenterInput(String code, String name, String workshop, BigDecimal capacityPerHour,
                                  BigDecimal hoursPerDay, Boolean active) {}
    public record RoutingStepInput(int seq, String operation, long workCenterId, BigDecimal stdMinutes, String requiredSkill) {}
    public record RoutingInput(Long productRefId, String productCode, String name, String version, Boolean active,
                               List<RoutingStepInput> steps) {}
    public record PlanInput(String planNo, Long productRefId, String productCode, String productName,
                            Long orderRefId, String orderCode, Long routingId, int qty, LocalDate dueDate,
                            Integer priority, String note) {}
    public record FromReferenceInput(long orderRefId, int qty, LocalDate dueDate, Integer priority, String note) {}
    public record StatusInput(String status, String note) {}
    public record ScheduleOpInput(Long workCenterId, Long teamId, Long assigneeId,
                                  OffsetDateTime plannedStart, OffsetDateTime plannedEnd) {}
    public record AssignOpInput(Long teamId, Long assigneeId) {}
    public record WorkReportInput(long opId, long operatorId, int goodQty, int scrapQty, int reworkQty,
                                  OffsetDateTime startAt, OffsetDateTime endAt, String downtimeReason,
                                  Integer downtimeMinutes, String note, Boolean createQualityTicket) {}
    public record DowntimeInput(long workCenterId, Long planId, String reasonCode, OffsetDateTime startAt,
                                OffsetDateTime endAt, String note, Long linkedTicketId) {}
    public record CloseDowntimeInput(OffsetDateTime endAt, String note) {}

    // --- Work Centers ---

    public List<Map<String, Object>> listWorkCenters(Actor actor, Boolean active) {
        if (!actor.has("production.read") && !actor.has("workforce.read")) throw HttpError.forbidden();
        String sql = "SELECT * FROM work_center" + (active != null ? " WHERE active = :active" : "") + " ORDER BY code, id";
        return jdbc.query(sql, active != null ? Map.of("active", active) : Map.of(), (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("code", rs.getString("code"));
            m.put("name", rs.getString("name"));
            m.put("workshop", rs.getString("workshop"));
            m.put("capacityPerHour", rs.getBigDecimal("capacity_per_hour"));
            m.put("hoursPerDay", rs.getBigDecimal("hours_per_day"));
            m.put("active", rs.getBoolean("active"));
            return m;
        });
    }

    @Transactional
    public Map<String, Object> saveWorkCenter(Actor actor, Long id, WorkCenterInput input) {
        actor.require("production.plan");
        String code = code(input.code(), "产线/工位编码");
        String name = required(input.name(), "产线/工位名称", 100);
        BigDecimal cap = input.capacityPerHour() == null ? BigDecimal.ZERO : input.capacityPerHour();
        BigDecimal hours = input.hoursPerDay() == null ? BigDecimal.valueOf(8) : input.hoursPerDay();
        if (cap.compareTo(BigDecimal.ZERO) < 0) throw HttpError.bad("小时产能不能小于 0");
        if (hours.compareTo(BigDecimal.ZERO) <= 0 || hours.compareTo(BigDecimal.valueOf(24)) > 0) {
            throw HttpError.bad("日工作时长必须在 (0, 24] 之间");
        }
        boolean active = !Boolean.FALSE.equals(input.active());
        boolean created = id == null;
        if (created) {
            id = jdbc.queryForObject("""
                INSERT INTO work_center (code, name, workshop, capacity_per_hour, hours_per_day, active)
                VALUES (:code, :name, :workshop, :cap, :hours, :active) RETURNING id
                """, new MapSqlParameterSource()
                .addValue("code", code).addValue("name", name).addValue("workshop", optional(input.workshop(), 64))
                .addValue("cap", cap).addValue("hours", hours).addValue("active", active), Long.class);
        } else {
            int updated = jdbc.update("""
                UPDATE work_center SET name = :name, workshop = :workshop, capacity_per_hour = :cap,
                    hours_per_day = :hours, active = :active WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("name", name).addValue("workshop", optional(input.workshop(), 64))
                .addValue("cap", cap).addValue("hours", hours).addValue("active", active).addValue("id", id));
            if (updated == 0) throw HttpError.notFound();
        }
        audit.log(actor, created ? "work_center.create" : "work_center.update", "work_center", id.toString());
        long finalId = id;
        return listWorkCenters(actor, null).stream().filter(w -> finalId == (Long) w.get("id")).findFirst().orElseThrow(HttpError::notFound);
    }

    // --- Routings ---

    public List<Map<String, Object>> listRoutings(Actor actor, String productCode) {
        actor.require("production.read");
        Map<String, Object> params = new HashMap<>();
        String sql = "SELECT * FROM routing WHERE true"
            + (productCode != null && !productCode.isBlank() ? " AND lower(product_code) = lower(:productCode)" : "")
            + " ORDER BY product_code, version, id";
        if (productCode != null && !productCode.isBlank()) params.put("productCode", productCode.strip());
        List<Map<String, Object>> routings = jdbc.query(sql, params, (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("productRefId", rs.getObject("product_ref_id", Long.class));
            m.put("productCode", rs.getString("product_code"));
            m.put("name", rs.getString("name"));
            m.put("version", rs.getString("version"));
            m.put("active", rs.getBoolean("active"));
            m.put("steps", new ArrayList<Map<String, Object>>());
            return m;
        });
        Map<Long, List<Map<String, Object>>> byRouting = new HashMap<>();
        for (Map<String, Object> r : routings) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> steps = (List<Map<String, Object>>) r.get("steps");
            byRouting.put((Long) r.get("id"), steps);
        }
        jdbc.query("""
            SELECT s.*, wc.code AS work_center_code, wc.name AS work_center_name
            FROM routing_step s
            JOIN work_center wc ON wc.id = s.work_center_id
            ORDER BY s.routing_id, s.seq
            """, Map.of(), rs -> {
            List<Map<String, Object>> list = byRouting.get(rs.getLong("routing_id"));
            if (list != null) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getLong("id"));
                m.put("seq", rs.getInt("seq"));
                m.put("operation", rs.getString("operation"));
                m.put("workCenterId", rs.getLong("work_center_id"));
                m.put("workCenterCode", rs.getString("work_center_code"));
                m.put("workCenterName", rs.getString("work_center_name"));
                m.put("stdMinutes", rs.getBigDecimal("std_minutes"));
                m.put("requiredSkill", rs.getString("required_skill"));
                list.add(m);
            }
        });
        return routings;
    }

    @Transactional
    public Map<String, Object> saveRouting(Actor actor, Long id, RoutingInput input) {
        actor.require("production.plan");
        String productCode = required(input.productCode(), "产品编码", 160);
        String name = required(input.name(), "工艺路线名称", 120);
        String version = input.version() == null || input.version().isBlank() ? "V1" : input.version().strip().toUpperCase(Locale.ROOT);
        boolean active = !Boolean.FALSE.equals(input.active());
        boolean created = id == null;
        if (created) {
            id = jdbc.queryForObject("""
                INSERT INTO routing (product_ref_id, product_code, name, version, active)
                VALUES (:productRefId, :productCode, :name, :version, :active) RETURNING id
                """, new MapSqlParameterSource()
                .addValue("productRefId", input.productRefId()).addValue("productCode", productCode)
                .addValue("name", name).addValue("version", version).addValue("active", active), Long.class);
        } else {
            int updated = jdbc.update("""
                UPDATE routing SET product_ref_id = :productRefId, product_code = :productCode,
                    name = :name, version = :version, active = :active WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("productRefId", input.productRefId()).addValue("productCode", productCode)
                .addValue("name", name).addValue("version", version).addValue("active", active).addValue("id", id));
            if (updated == 0) throw HttpError.notFound();
            jdbc.update("DELETE FROM routing_step WHERE routing_id = :id", Map.of("id", id));
        }
        if (input.steps() != null) {
            for (RoutingStepInput step : input.steps()) {
                if (step.seq() <= 0 || step.stdMinutes() == null || step.stdMinutes().compareTo(BigDecimal.ZERO) <= 0) {
                    throw HttpError.bad("工序序号和标准工时必须大于 0");
                }
                jdbc.update("""
                    INSERT INTO routing_step (routing_id, seq, operation, work_center_id, std_minutes, required_skill)
                    VALUES (:routingId, :seq, :operation, :workCenterId, :stdMinutes, :requiredSkill)
                    """, new MapSqlParameterSource()
                    .addValue("routingId", id).addValue("seq", step.seq())
                    .addValue("operation", required(step.operation(), "工序名称", 100))
                    .addValue("workCenterId", step.workCenterId())
                    .addValue("stdMinutes", step.stdMinutes())
                    .addValue("requiredSkill", optional(step.requiredSkill(), 64)));
            }
        }
        audit.log(actor, created ? "routing.create" : "routing.update", "routing", id.toString());
        long finalId = id;
        return listRoutings(actor, null).stream().filter(r -> finalId == (Long) r.get("id")).findFirst().orElseThrow(HttpError::notFound);
    }

    // --- Production Plans ---

    public List<Map<String, Object>> listPlans(Actor actor, String status, String search, LocalDate dueBefore, int limit, int offset) {
        actor.require("production.read");
        Map<String, Object> params = new HashMap<>();
        params.put("limit", Math.min(Math.max(limit, 1), 200));
        params.put("offset", Math.max(offset, 0));
        StringBuilder sql = new StringBuilder("""
            SELECT p.*, r.name AS routing_name,
                   (SELECT COUNT(*) FROM work_order_op o WHERE o.plan_id = p.id) AS op_count,
                   (SELECT COUNT(*) FROM work_order_op o WHERE o.plan_id = p.id AND o.status = 'DONE') AS done_op_count
            FROM production_plan p
            LEFT JOIN routing r ON r.id = p.routing_id
            WHERE true
            """);
        if (status != null && !status.isBlank()) {
            sql.append(" AND p.status = :status");
            params.put("status", status.strip().toUpperCase(Locale.ROOT));
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND strpos(lower(concat_ws(' ', p.plan_no, p.product_code, p.product_name, p.order_code)), lower(:search)) > 0");
            params.put("search", search.strip());
        }
        if (dueBefore != null) {
            sql.append(" AND p.due_date <= :dueBefore");
            params.put("dueBefore", dueBefore);
        }
        sql.append(" ORDER BY p.priority ASC, p.due_date ASC, p.id DESC LIMIT :limit OFFSET :offset");
        return jdbc.query(sql.toString(), params, (rs, n) -> planRow(rs));
    }

    public Map<String, Object> getPlan(Actor actor, long id) {
        actor.require("production.read");
        Map<String, Object> plan = jdbc.query("""
            SELECT p.*, r.name AS routing_name,
                   (SELECT COUNT(*) FROM work_order_op o WHERE o.plan_id = p.id) AS op_count,
                   (SELECT COUNT(*) FROM work_order_op o WHERE o.plan_id = p.id AND o.status = 'DONE') AS done_op_count
            FROM production_plan p
            LEFT JOIN routing r ON r.id = p.routing_id
            WHERE p.id = :id
            """, Map.of("id", id), (rs, n) -> planRow(rs)).stream().findFirst().orElseThrow(HttpError::notFound);
        List<Map<String, Object>> ops = jdbc.query("""
            SELECT o.*, wc.code AS work_center_code, wc.name AS work_center_name,
                   t.name AS team_name, e.name AS assignee_name
            FROM work_order_op o
            JOIN work_center wc ON wc.id = o.work_center_id
            LEFT JOIN team t ON t.id = o.team_id
            LEFT JOIN employee e ON e.id = o.assignee_id
            WHERE o.plan_id = :id
            ORDER BY o.step_seq
            """, Map.of("id", id), (rs, n) -> opRow(rs));
        plan.put("ops", ops);
        return plan;
    }

    @Transactional
    public Map<String, Object> createPlan(Actor actor, PlanInput input) {
        actor.require("production.plan");
        if (input.qty() <= 0) throw HttpError.bad("计划数量必须大于 0");
        if (input.dueDate() == null) throw HttpError.bad("交期不能为空");
        int priority = input.priority() == null ? 3 : input.priority();
        if (priority < 1 || priority > 5) throw HttpError.bad("优先级必须在 1 到 5 之间");
        String productCode = required(input.productCode(), "产品编码", 160);
        String planNo = (input.planNo() == null || input.planNo().isBlank()) ? generatePlanNo() : code(input.planNo(), "计划单号");
        Long routingId = input.routingId();
        if (routingId == null) {
            List<Long> found = jdbc.queryForList(
                "SELECT id FROM routing WHERE lower(product_code) = lower(:code) AND active ORDER BY id DESC LIMIT 1",
                Map.of("code", productCode), Long.class);
            if (!found.isEmpty()) routingId = found.getFirst();
        }
        Long id = jdbc.queryForObject("""
            INSERT INTO production_plan (plan_no, product_ref_id, product_code, product_name, order_ref_id, order_code,
                routing_id, qty, due_date, priority, status, note, created_by)
            VALUES (:planNo, :productRefId, :productCode, :productName, :orderRefId, :orderCode,
                :routingId, :qty, :dueDate, :priority, 'DRAFT', :note, :createdBy)
            RETURNING id
            """, new MapSqlParameterSource()
            .addValue("planNo", planNo).addValue("productRefId", input.productRefId())
            .addValue("productCode", productCode).addValue("productName", optional(input.productName(), 200))
            .addValue("orderRefId", input.orderRefId()).addValue("orderCode", optional(input.orderCode(), 160))
            .addValue("routingId", routingId).addValue("qty", input.qty())
            .addValue("dueDate", input.dueDate()).addValue("priority", priority)
            .addValue("note", optional(input.note(), 300)).addValue("createdBy", actor.id()), Long.class);
        audit.log(actor, "plan.create", "production_plan", id.toString());
        return getPlan(actor, id);
    }

    @Transactional
    public Map<String, Object> createPlanFromReference(Actor actor, FromReferenceInput input) {
        actor.require("production.plan");
        List<Map<String, Object>> refs = jdbc.queryForList("""
            SELECT r.id, r.type, r.code, r.name, r.product_id, p.code AS product_code, p.name AS product_name
            FROM production_reference r
            LEFT JOIN production_reference p ON p.id = r.product_id
            WHERE r.id = :id
            """, Map.of("id", input.orderRefId()));
        if (refs.isEmpty()) throw HttpError.notFound();
        Map<String, Object> ref = refs.getFirst();
        String productCode = ref.get("product_code") != null ? (String) ref.get("product_code") : (String) ref.get("code");
        String productName = ref.get("product_name") != null ? (String) ref.get("product_name") : (String) ref.get("name");
        Long productRefId = (Long) ref.get("product_id");
        return createPlan(actor, new PlanInput(null, productRefId, productCode, productName,
            input.orderRefId(), (String) ref.get("code"), null, input.qty(), input.dueDate(), input.priority(), input.note()));
    }

    @Transactional
    public Map<String, Object> transitionPlanStatus(Actor actor, long id, StatusInput input) {
        actor.require("production.plan");
        List<Map<String, Object>> found = jdbc.queryForList(
            "SELECT id, status, routing_id, qty FROM production_plan WHERE id = :id", Map.of("id", id));
        if (found.isEmpty()) throw HttpError.notFound();
        Map<String, Object> plan = found.getFirst();
        String current = (String) plan.get("status");
        String target = required(input.status(), "目标状态", 30).toUpperCase(Locale.ROOT);
        validateTransition(current, target);

        if ("RELEASED".equals(target)) {
            materializeOpsIfNeeded(id, (Long) plan.get("routing_id"), ((Number) plan.get("qty")).intValue());
        }
        jdbc.update("""
            UPDATE production_plan SET status = :status,
                completed_at = CASE WHEN :status = 'COMPLETED' THEN COALESCE(completed_at, CURRENT_TIMESTAMP) ELSE completed_at END,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :id
            """, Map.of("status", target, "id", id));
        audit.log(actor, "plan.status." + target.toLowerCase(Locale.ROOT), "production_plan", Long.toString(id));
        return getPlan(actor, id);
    }

    public static void validateTransition(String current, String target) {
        Set<String> allowed = TRANSITIONS.getOrDefault(current, Set.of());
        if (!allowed.contains(target)) {
            throw HttpError.bad("计划状态不允许从 " + current + " 变更为 " + target);
        }
    }

    private void materializeOpsIfNeeded(long planId, Long routingId, int qty) {
        Integer existing = jdbc.queryForObject("SELECT COUNT(*) FROM work_order_op WHERE plan_id = :planId",
            Map.of("planId", planId), Integer.class);
        if (existing != null && existing > 0) return;
        if (routingId == null) {
            throw HttpError.bad("下达计划前请先关联工艺路线");
        }
        int inserted = jdbc.update("""
            INSERT INTO work_order_op (plan_id, step_seq, operation, work_center_id, required_skill, std_minutes, planned_qty, status)
            SELECT :planId, seq, operation, work_center_id, required_skill, std_minutes, :qty, 'PENDING'
            FROM routing_step WHERE routing_id = :routingId ORDER BY seq
            """, Map.of("planId", planId, "routingId", routingId, "qty", qty));
        if (inserted == 0) {
            throw HttpError.bad("关联的工艺路线没有配置工序步骤");
        }
    }

    // --- Scheduling & Op Assignment ---

    public List<Map<String, Object>> getSchedule(Actor actor, LocalDate from, LocalDate to, Long workCenterId) {
        actor.require("production.read");
        Map<String, Object> params = new HashMap<>();
        StringBuilder sql = new StringBuilder("""
            SELECT o.*, p.plan_no, p.product_code, p.product_name, p.due_date, p.priority, p.status AS plan_status,
                   wc.code AS work_center_code, wc.name AS work_center_name,
                   t.name AS team_name, e.name AS assignee_name
            FROM work_order_op o
            JOIN production_plan p ON p.id = o.plan_id
            JOIN work_center wc ON wc.id = o.work_center_id
            LEFT JOIN team t ON t.id = o.team_id
            LEFT JOIN employee e ON e.id = o.assignee_id
            WHERE p.status NOT IN ('CANCELLED', 'CLOSED')
            """);
        if (from != null) {
            sql.append(" AND (o.planned_end IS NULL OR o.planned_end >= :fromTs)");
            params.put("fromTs", from.atStartOfDay().atOffset(SHANGHAI));
        }
        if (to != null) {
            sql.append(" AND (o.planned_start IS NULL OR o.planned_start < :toTs)");
            params.put("toTs", to.plusDays(1).atStartOfDay().atOffset(SHANGHAI));
        }
        if (workCenterId != null) {
            sql.append(" AND o.work_center_id = :workCenterId");
            params.put("workCenterId", workCenterId);
        }
        sql.append(" ORDER BY o.work_center_id, o.planned_start NULLS LAST, p.priority ASC, p.due_date ASC, o.step_seq ASC");
        return jdbc.query(sql.toString(), params, (rs, n) -> {
            Map<String, Object> m = opRow(rs);
            m.put("planNo", rs.getString("plan_no"));
            m.put("productCode", rs.getString("product_code"));
            m.put("productName", rs.getString("product_name"));
            m.put("dueDate", rs.getObject("due_date", LocalDate.class));
            m.put("priority", rs.getInt("priority"));
            m.put("planStatus", rs.getString("plan_status"));
            return m;
        });
    }

    @Transactional
    public Map<String, Object> autoSchedule(Actor actor) {
        actor.require("production.plan");
        // Greedy scheduling by priority ASC, due_date ASC, plan_id ASC, step_seq ASC
        List<Map<String, Object>> ops = jdbc.queryForList("""
            SELECT o.id, o.plan_id, o.step_seq, o.work_center_id, o.std_minutes, o.planned_qty,
                   p.due_date, p.priority, p.status AS plan_status, wc.hours_per_day
            FROM work_order_op o
            JOIN production_plan p ON p.id = o.plan_id
            JOIN work_center wc ON wc.id = o.work_center_id
            WHERE p.status IN ('RELEASED', 'SCHEDULED') AND o.status <> 'DONE'
            ORDER BY p.priority ASC, p.due_date ASC, p.id ASC, o.step_seq ASC
            """, Map.of());

        OffsetDateTime baseStart = LocalDate.now().atTime(8, 0).atOffset(SHANGHAI);
        Map<Long, OffsetDateTime> wcCursor = new HashMap<>();
        Map<Long, OffsetDateTime> planPrevEnd = new HashMap<>();
        int scheduledCount = 0;
        int overloadCount = 0;

        for (Map<String, Object> op : ops) {
            long opId = ((Number) op.get("id")).longValue();
            long planId = ((Number) op.get("plan_id")).longValue();
            long wcId = ((Number) op.get("work_center_id")).longValue();
            BigDecimal stdMin = (BigDecimal) op.get("std_minutes");
            int qty = ((Number) op.get("planned_qty")).intValue();
            LocalDate dueDate = ((java.sql.Date) op.get("due_date")).toLocalDate();
            BigDecimal hoursPerDay = (BigDecimal) op.get("hours_per_day");

            long durationMinutes = Math.max(15L, stdMin.multiply(BigDecimal.valueOf(qty)).setScale(0, RoundingMode.CEILING).longValue());
            OffsetDateTime earliest = wcCursor.getOrDefault(wcId, baseStart);
            OffsetDateTime prevStep = planPrevEnd.get(planId);
            if (prevStep != null && prevStep.isAfter(earliest)) {
                earliest = prevStep;
            }
            OffsetDateTime end = earliest.plusMinutes(durationMinutes);
            boolean overload = isOverload(end, dueDate, durationMinutes, hoursPerDay);
            if (overload) overloadCount++;

            jdbc.update("""
                UPDATE work_order_op SET planned_start = :start, planned_end = :end, overload = :overload
                WHERE id = :id
                """, Map.of("start", earliest, "end", end, "overload", overload, "id", opId));
            wcCursor.put(wcId, end);
            planPrevEnd.put(planId, end);
            scheduledCount++;
        }

        jdbc.update("""
            UPDATE production_plan SET status = 'SCHEDULED', updated_at = CURRENT_TIMESTAMP
            WHERE status = 'RELEASED' AND EXISTS (SELECT 1 FROM work_order_op o WHERE o.plan_id = production_plan.id AND o.planned_start IS NOT NULL)
            """, Map.of());

        audit.log(actor, "schedule.auto", "production_plan", scheduledCount + "/" + overloadCount);
        return Map.of("scheduledOps", scheduledCount, "overloadOps", overloadCount);
    }

    public static boolean isOverload(OffsetDateTime plannedEnd, LocalDate dueDate, long durationMinutes, BigDecimal hoursPerDay) {
        OffsetDateTime dueEnd = dueDate.plusDays(1).atStartOfDay().atOffset(SHANGHAI);
        if (plannedEnd.isAfter(dueEnd)) return true;
        long dailyCapMinutes = hoursPerDay.multiply(BigDecimal.valueOf(60)).longValue();
        return durationMinutes > dailyCapMinutes;
    }

    @Transactional
    public Map<String, Object> scheduleOp(Actor actor, long opId, ScheduleOpInput input) {
        actor.require("production.plan");
        Map<String, Object> op = loadOp(opId);
        String requiredSkill = (String) op.get("required_skill");
        checkSkillQualification(requiredSkill, input.teamId(), input.assigneeId());

        Long wcId = input.workCenterId() != null ? input.workCenterId() : ((Number) op.get("work_center_id")).longValue();
        boolean overload = false;
        if (input.plannedStart() != null && input.plannedEnd() != null) {
            if (input.plannedEnd().isBefore(input.plannedStart())) {
                throw HttpError.bad("计划结束时间不能早于开始时间");
            }
            LocalDate dueDate = ((java.sql.Date) op.get("due_date")).toLocalDate();
            BigDecimal hoursPerDay = (BigDecimal) op.get("hours_per_day");
            long durMin = Duration.between(input.plannedStart(), input.plannedEnd()).toMinutes();
            overload = isOverload(input.plannedEnd(), dueDate, durMin, hoursPerDay);
        }
        jdbc.update("""
            UPDATE work_order_op SET work_center_id = :wcId, team_id = COALESCE(:teamId, team_id),
                assignee_id = COALESCE(:assigneeId, assignee_id),
                planned_start = COALESCE(:start, planned_start),
                planned_end = COALESCE(:end, planned_end),
                overload = :overload
            WHERE id = :id
            """, new MapSqlParameterSource()
            .addValue("wcId", wcId).addValue("teamId", input.teamId()).addValue("assigneeId", input.assigneeId())
            .addValue("start", input.plannedStart()).addValue("end", input.plannedEnd())
            .addValue("overload", overload).addValue("id", opId));
        audit.log(actor, "op.schedule", "work_order_op", Long.toString(opId));
        return getOpDetail(opId);
    }

    @Transactional
    public Map<String, Object> assignOp(Actor actor, long opId, AssignOpInput input) {
        if (!actor.has("production.plan") && !actor.has("workforce.manage")) throw HttpError.forbidden();
        Map<String, Object> op = loadOp(opId);
        checkSkillQualification((String) op.get("required_skill"), input.teamId(), input.assigneeId());
        jdbc.update("""
            UPDATE work_order_op SET team_id = COALESCE(:teamId, team_id), assignee_id = COALESCE(:assigneeId, assignee_id)
            WHERE id = :id
            """, new MapSqlParameterSource()
            .addValue("teamId", input.teamId()).addValue("assigneeId", input.assigneeId()).addValue("id", opId));
        audit.log(actor, "op.assign", "work_order_op", Long.toString(opId));
        return getOpDetail(opId);
    }

    private void checkSkillQualification(String requiredSkill, Long teamId, Long assigneeId) {
        if (requiredSkill == null || requiredSkill.isBlank()) return;
        LocalDate today = LocalDate.now();
        if (assigneeId != null && !workforce.hasValidSkill(assigneeId, requiredSkill, today)) {
            throw HttpError.bad("指派员工缺少该工序必需的有效技能资格：" + requiredSkill);
        }
        if (teamId != null && assigneeId == null && !workforce.teamHasValidSkill(teamId, requiredSkill, today)) {
            throw HttpError.bad("指派班组中暂无持有有效技能资格的成员：" + requiredSkill);
        }
    }

    // --- Work Reporting ---

    public List<Map<String, Object>> listOps(Actor actor, String status, Long workCenterId, String search) {
        actor.require("production.read");
        Map<String, Object> params = new HashMap<>();
        StringBuilder sql = new StringBuilder("""
            SELECT o.*, p.plan_no, p.product_code, p.product_name, p.due_date, p.status AS plan_status,
                   wc.code AS work_center_code, wc.name AS work_center_name,
                   t.name AS team_name, e.name AS assignee_name
            FROM work_order_op o
            JOIN production_plan p ON p.id = o.plan_id
            JOIN work_center wc ON wc.id = o.work_center_id
            LEFT JOIN team t ON t.id = o.team_id
            LEFT JOIN employee e ON e.id = o.assignee_id
            WHERE p.status IN ('RELEASED', 'SCHEDULED', 'IN_PROGRESS', 'PAUSED')
            """);
        if (status != null && !status.isBlank()) {
            sql.append(" AND o.status = :status");
            params.put("status", status.strip().toUpperCase(Locale.ROOT));
        }
        if (workCenterId != null) {
            sql.append(" AND o.work_center_id = :workCenterId");
            params.put("workCenterId", workCenterId);
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND strpos(lower(concat_ws(' ', p.plan_no, p.product_code, o.operation, wc.code)), lower(:search)) > 0");
            params.put("search", search.strip());
        }
        sql.append(" ORDER BY p.priority ASC, p.due_date ASC, o.step_seq ASC LIMIT 200");
        return jdbc.query(sql.toString(), params, (rs, n) -> {
            Map<String, Object> m = opRow(rs);
            m.put("planNo", rs.getString("plan_no"));
            m.put("productCode", rs.getString("product_code"));
            m.put("productName", rs.getString("product_name"));
            m.put("dueDate", rs.getObject("due_date", LocalDate.class));
            m.put("planStatus", rs.getString("plan_status"));
            return m;
        });
    }

    @Transactional
    public Map<String, Object> submitReport(Actor actor, WorkReportInput input) {
        actor.require("production.report");
        if (input.goodQty() < 0 || input.scrapQty() < 0 || input.reworkQty() < 0) {
            throw HttpError.bad("报工数量不能为负数");
        }
        OffsetDateTime endAt = input.endAt() == null ? OffsetDateTime.now(SHANGHAI) : input.endAt();
        OffsetDateTime startAt = input.startAt() == null ? endAt.minusMinutes(30) : input.startAt();
        if (endAt.isBefore(startAt)) throw HttpError.bad("结束时间不能早于开始时间");
        int downtimeMin = input.downtimeMinutes() == null ? 0 : Math.max(0, input.downtimeMinutes());

        Map<String, Object> op = loadOp(input.opId());
        long planId = ((Number) op.get("plan_id")).longValue();
        int stepSeq = ((Number) op.get("step_seq")).intValue();
        int plannedQty = ((Number) op.get("planned_qty")).intValue();
        int prevGood = ((Number) op.get("good_qty")).intValue();
        int newGood = prevGood + input.goodQty();

        boolean scrapAlert = isScrapAlert(input.goodQty(), input.scrapQty(), input.reworkQty());
        Long ticketId = null;
        if (Boolean.TRUE.equals(input.createQualityTicket()) && input.scrapQty() > 0) {
            ticketId = createLinkedQualityTicket(actor, op, input);
        }

        Long reportId = jdbc.queryForObject("""
            INSERT INTO work_report (op_id, operator_id, good_qty, scrap_qty, rework_qty, start_at, end_at,
                downtime_reason, downtime_minutes, quality_ticket_id, note, reported_by)
            VALUES (:opId, :operatorId, :goodQty, :scrapQty, :reworkQty, :startAt, :endAt,
                :downtimeReason, :downtimeMinutes, :ticketId, :note, :reportedBy)
            RETURNING id
            """, new MapSqlParameterSource()
            .addValue("opId", input.opId()).addValue("operatorId", input.operatorId())
            .addValue("goodQty", input.goodQty()).addValue("scrapQty", input.scrapQty())
            .addValue("reworkQty", input.reworkQty()).addValue("startAt", startAt).addValue("endAt", endAt)
            .addValue("downtimeReason", optional(input.downtimeReason(), 64))
            .addValue("downtimeMinutes", downtimeMin).addValue("ticketId", ticketId)
            .addValue("note", optional(input.note(), 300)).addValue("reportedBy", actor.id()), Long.class);

        String newOpStatus = newGood >= plannedQty ? "DONE" : "RUNNING";
        jdbc.update("""
            UPDATE work_order_op SET good_qty = good_qty + :goodQty, scrap_qty = scrap_qty + :scrapQty,
                rework_qty = rework_qty + :reworkQty, status = :status
            WHERE id = :id
            """, Map.of("goodQty", input.goodQty(), "scrapQty", input.scrapQty(),
            "reworkQty", input.reworkQty(), "status", newOpStatus, "id", input.opId()));

        // Update plan status & good_qty (if this is the final step)
        Integer maxSeq = jdbc.queryForObject("SELECT MAX(step_seq) FROM work_order_op WHERE plan_id = :planId",
            Map.of("planId", planId), Integer.class);
        boolean isLastStep = maxSeq != null && maxSeq == stepSeq;
        if (isLastStep) {
            int planQty = ((Number) op.get("plan_qty")).intValue();
            String planStatus = newGood >= planQty ? "COMPLETED" : "IN_PROGRESS";
            jdbc.update("""
                UPDATE production_plan SET good_qty = :goodQty, status = :status,
                    completed_at = CASE WHEN :status = 'COMPLETED' THEN COALESCE(completed_at, CURRENT_TIMESTAMP) ELSE completed_at END,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = :planId
                """, Map.of("goodQty", newGood, "status", planStatus, "planId", planId));
        } else {
            jdbc.update("""
                UPDATE production_plan SET status = 'IN_PROGRESS', updated_at = CURRENT_TIMESTAMP
                WHERE id = :planId AND status IN ('RELEASED', 'SCHEDULED')
                """, Map.of("planId", planId));
        }

        audit.log(actor, "work_report.create", "work_report", reportId.toString());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", reportId);
        result.put("opId", input.opId());
        result.put("opStatus", newOpStatus);
        result.put("goodQty", input.goodQty());
        result.put("scrapQty", input.scrapQty());
        result.put("reworkQty", input.reworkQty());
        result.put("scrapAlert", scrapAlert);
        result.put("qualityTicketId", ticketId);
        return result;
    }

    public static boolean isScrapAlert(int goodQty, int scrapQty, int reworkQty) {
        if (scrapQty <= 0) return false;
        int total = goodQty + scrapQty + reworkQty;
        if (scrapQty >= 5) return true;
        return total > 0 && ((double) scrapQty / total) >= 0.05;
    }

    private Long createLinkedQualityTicket(Actor actor, Map<String, Object> op, WorkReportInput input) {
        List<Long> assignees = jdbc.queryForList("""
            SELECT u.id FROM app_user u
            JOIN user_role ur ON ur.user_id = u.id
            JOIN role_permission rp ON rp.role_id = ur.role_id
            WHERE u.active AND rp.permission = 'quality.process'
            ORDER BY u.id LIMIT 1
            """, Map.of(), Long.class);
        long assigneeId = assignees.isEmpty() ? actor.id() : assignees.getFirst();
        String number = "QT-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "-"
            + String.format("%04d", System.currentTimeMillis() % 10000);
        String title = "报工报废超限：" + op.get("plan_no") + " / " + op.get("operation");
        String desc = "工序 " + op.get("operation") + " 报工报废 " + input.scrapQty() + " 件（良品 "
            + input.goodQty() + "，返工 " + input.reworkQty() + "）。"
            + (input.note() != null ? " 备注：" + input.note() : "");
        return jdbc.queryForObject("""
            INSERT INTO quality_ticket (number, kind, status, title, description, category_code, severity_code,
                reporter_id, assignee_id, department_id, product_code, occurred_on, defective_quantity)
            VALUES (:number, 'INTERNAL', 'WAITING_ACCEPTANCE', :title, :desc, 'OTHER', 'MAJOR',
                :reporterId, :assigneeId, :deptId, :productCode, :occurredOn, :scrapQty)
            RETURNING id
            """, new MapSqlParameterSource()
            .addValue("number", number).addValue("title", title).addValue("desc", desc)
            .addValue("reporterId", actor.id()).addValue("assigneeId", assigneeId)
            .addValue("deptId", actor.departmentId())
            .addValue("productCode", op.get("product_code"))
            .addValue("occurredOn", LocalDate.now())
            .addValue("scrapQty", input.scrapQty()), Long.class);
    }

    public List<Map<String, Object>> listReports(Actor actor, Long opId, Long planId, Long operatorId, int limit) {
        actor.require("production.read");
        Map<String, Object> params = new HashMap<>();
        params.put("limit", Math.min(Math.max(limit, 1), 200));
        StringBuilder sql = new StringBuilder("""
            SELECT r.*, o.operation, o.step_seq, p.plan_no, p.product_code, e.emp_no, e.name AS operator_name
            FROM work_report r
            JOIN work_order_op o ON o.id = r.op_id
            JOIN production_plan p ON p.id = o.plan_id
            JOIN employee e ON e.id = r.operator_id
            WHERE true
            """);
        if (opId != null) { sql.append(" AND r.op_id = :opId"); params.put("opId", opId); }
        if (planId != null) { sql.append(" AND o.plan_id = :planId"); params.put("planId", planId); }
        if (operatorId != null) { sql.append(" AND r.operator_id = :operatorId"); params.put("operatorId", operatorId); }
        sql.append(" ORDER BY r.id DESC LIMIT :limit");
        return jdbc.query(sql.toString(), params, (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("opId", rs.getLong("op_id"));
            m.put("planNo", rs.getString("plan_no"));
            m.put("productCode", rs.getString("product_code"));
            m.put("stepSeq", rs.getInt("step_seq"));
            m.put("operation", rs.getString("operation"));
            m.put("operatorId", rs.getLong("operator_id"));
            m.put("empNo", rs.getString("emp_no"));
            m.put("operatorName", rs.getString("operator_name"));
            m.put("goodQty", rs.getInt("good_qty"));
            m.put("scrapQty", rs.getInt("scrap_qty"));
            m.put("reworkQty", rs.getInt("rework_qty"));
            m.put("startAt", rs.getObject("start_at", OffsetDateTime.class));
            m.put("endAt", rs.getObject("end_at", OffsetDateTime.class));
            m.put("downtimeReason", rs.getString("downtime_reason"));
            m.put("downtimeMinutes", rs.getInt("downtime_minutes"));
            m.put("qualityTicketId", rs.getObject("quality_ticket_id", Long.class));
            m.put("note", rs.getString("note"));
            return m;
        });
    }

    // --- Downtime ---

    public List<Map<String, Object>> listDowntime(Actor actor, Long workCenterId, Boolean openOnly) {
        actor.require("production.read");
        Map<String, Object> params = new HashMap<>();
        StringBuilder sql = new StringBuilder("""
            SELECT d.*, wc.code AS work_center_code, wc.name AS work_center_name, p.plan_no
            FROM downtime_event d
            JOIN work_center wc ON wc.id = d.work_center_id
            LEFT JOIN production_plan p ON p.id = d.plan_id
            WHERE true
            """);
        if (workCenterId != null) { sql.append(" AND d.work_center_id = :wcId"); params.put("wcId", workCenterId); }
        if (Boolean.TRUE.equals(openOnly)) { sql.append(" AND d.end_at IS NULL"); }
        sql.append(" ORDER BY d.start_at DESC LIMIT 200");
        return jdbc.query(sql.toString(), params, (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("workCenterId", rs.getLong("work_center_id"));
            m.put("workCenterCode", rs.getString("work_center_code"));
            m.put("workCenterName", rs.getString("work_center_name"));
            m.put("planId", rs.getObject("plan_id", Long.class));
            m.put("planNo", rs.getString("plan_no"));
            m.put("reasonCode", rs.getString("reason_code"));
            m.put("startAt", rs.getObject("start_at", OffsetDateTime.class));
            m.put("endAt", rs.getObject("end_at", OffsetDateTime.class));
            m.put("note", rs.getString("note"));
            m.put("linkedTicketId", rs.getObject("linked_ticket_id", Long.class));
            return m;
        });
    }

    @Transactional
    public Map<String, Object> createDowntime(Actor actor, DowntimeInput input) {
        if (!actor.has("production.report") && !actor.has("production.plan")) throw HttpError.forbidden();
        String reason = required(input.reasonCode(), "停线原因", 30).toUpperCase(Locale.ROOT);
        if (!DOWNTIME_REASONS.contains(reason)) throw HttpError.bad("停线原因无效：" + reason);
        OffsetDateTime startAt = input.startAt() == null ? OffsetDateTime.now(SHANGHAI) : input.startAt();
        Long id = jdbc.queryForObject("""
            INSERT INTO downtime_event (work_center_id, plan_id, reason_code, start_at, end_at, note, linked_ticket_id, created_by)
            VALUES (:wcId, :planId, :reason, :startAt, :endAt, :note, :ticketId, :createdBy) RETURNING id
            """, new MapSqlParameterSource()
            .addValue("wcId", input.workCenterId()).addValue("planId", input.planId())
            .addValue("reason", reason).addValue("startAt", startAt).addValue("endAt", input.endAt())
            .addValue("note", optional(input.note(), 300)).addValue("ticketId", input.linkedTicketId())
            .addValue("createdBy", actor.id()), Long.class);
        audit.log(actor, "downtime.create", "downtime_event", id.toString());
        return Map.of("id", id, "workCenterId", input.workCenterId(), "reasonCode", reason, "startAt", startAt);
    }

    @Transactional
    public Map<String, Object> closeDowntime(Actor actor, long id, CloseDowntimeInput input) {
        if (!actor.has("production.report") && !actor.has("production.plan")) throw HttpError.forbidden();
        OffsetDateTime endAt = input != null && input.endAt() != null ? input.endAt() : OffsetDateTime.now(SHANGHAI);
        int updated = jdbc.update("""
            UPDATE downtime_event SET end_at = :endAt, note = COALESCE(:note, note)
            WHERE id = :id
            """, new MapSqlParameterSource()
            .addValue("endAt", endAt).addValue("note", input == null ? null : optional(input.note(), 300))
            .addValue("id", id));
        if (updated == 0) throw HttpError.notFound();
        audit.log(actor, "downtime.close", "downtime_event", Long.toString(id));
        return Map.of("id", id, "endAt", endAt);
    }

    // --- Progress & KPI ---

    public Map<String, Object> getProgress(Actor actor) {
        actor.require("production.read");
        List<Map<String, Object>> byStatus = jdbc.queryForList(
            "SELECT status, COUNT(*) AS count, COALESCE(SUM(qty), 0) AS qty FROM production_plan GROUP BY status ORDER BY status",
            Map.of());
        List<Map<String, Object>> wipByCenter = jdbc.queryForList("""
            SELECT wc.id, wc.code, wc.name, COUNT(o.id) AS op_count,
                   COALESCE(SUM(o.planned_qty - o.good_qty), 0) AS remaining_qty
            FROM work_order_op o
            JOIN work_center wc ON wc.id = o.work_center_id
            JOIN production_plan p ON p.id = o.plan_id
            WHERE o.status IN ('PENDING', 'RUNNING') AND p.status IN ('RELEASED', 'SCHEDULED', 'IN_PROGRESS', 'PAUSED')
            GROUP BY wc.id, wc.code, wc.name
            ORDER BY remaining_qty DESC
            """, Map.of());
        List<Map<String, Object>> dueRisk = jdbc.queryForList("""
            SELECT p.id, p.plan_no, p.product_code, p.product_name, p.qty, p.good_qty, p.due_date, p.status,
                   MAX(o.planned_end) AS estimated_end
            FROM production_plan p
            LEFT JOIN work_order_op o ON o.plan_id = p.id
            WHERE p.status NOT IN ('COMPLETED', 'CLOSED', 'CANCELLED')
            GROUP BY p.id
            HAVING p.due_date < CURRENT_DATE OR MAX(o.planned_end) > (p.due_date + INTERVAL '1 day')
            ORDER BY p.due_date ASC
            """, Map.of());
        return Map.of("byStatus", byStatus, "wipByCenter", wipByCenter, "dueDateRisks", dueRisk);
    }

    public Map<String, Object> getKpi(Actor actor, LocalDate from, LocalDate to) {
        actor.require("production.read");
        LocalDate start = from == null ? LocalDate.now().minusDays(30) : from;
        LocalDate end = to == null ? LocalDate.now() : to;
        OffsetDateTime startTs = start.atStartOfDay().atOffset(SHANGHAI);
        OffsetDateTime endTs = end.plusDays(1).atStartOfDay().atOffset(SHANGHAI);

        Map<String, Object> planStats = jdbc.queryForMap("""
            SELECT COUNT(*) AS total_plans,
                   COUNT(*) FILTER (WHERE status IN ('COMPLETED', 'CLOSED')) AS completed_plans,
                   COALESCE(SUM(qty), 0) AS planned_qty,
                   COALESCE(SUM(good_qty), 0) AS good_qty
            FROM production_plan
            WHERE status <> 'CANCELLED' AND due_date BETWEEN :start AND :end
            """, Map.of("start", start, "end", end));
        long totalPlans = ((Number) planStats.get("total_plans")).longValue();
        long completedPlans = ((Number) planStats.get("completed_plans")).longValue();
        double attainmentRate = totalPlans == 0 ? 1.0 : BigDecimal.valueOf(completedPlans)
            .divide(BigDecimal.valueOf(totalPlans), 4, RoundingMode.HALF_UP).doubleValue();

        Map<String, Object> reportStats = jdbc.queryForMap("""
            SELECT COALESCE(SUM(good_qty), 0) AS good_qty,
                   COALESCE(SUM(scrap_qty), 0) AS scrap_qty,
                   COALESCE(SUM(rework_qty), 0) AS rework_qty,
                   COUNT(DISTINCT operator_id) AS operators
            FROM work_report
            WHERE end_at >= :startTs AND end_at < :endTs
            """, Map.of("startTs", startTs, "endTs", endTs));
        long good = ((Number) reportStats.get("good_qty")).longValue();
        long scrap = ((Number) reportStats.get("scrap_qty")).longValue();
        long rework = ((Number) reportStats.get("rework_qty")).longValue();
        long operators = ((Number) reportStats.get("operators")).longValue();
        long totalReported = good + scrap + rework;
        double fpy = totalReported == 0 ? 1.0 : BigDecimal.valueOf(good)
            .divide(BigDecimal.valueOf(totalReported), 4, RoundingMode.HALF_UP).doubleValue();
        double outputPerPerson = operators == 0 ? 0.0 : BigDecimal.valueOf(good)
            .divide(BigDecimal.valueOf(operators), 2, RoundingMode.HALF_UP).doubleValue();

        List<Map<String, Object>> downtimeTop = jdbc.queryForList("""
            SELECT reason_code,
                   COUNT(*) AS events,
                   ROUND(COALESCE(SUM(EXTRACT(EPOCH FROM (COALESCE(end_at, CURRENT_TIMESTAMP) - start_at)) / 60.0), 0), 1) AS total_minutes
            FROM downtime_event
            WHERE start_at >= :startTs AND start_at < :endTs
            GROUP BY reason_code
            ORDER BY total_minutes DESC
            """, Map.of("startTs", startTs, "endTs", endTs));

        Map<String, Object> kpi = new LinkedHashMap<>();
        kpi.put("from", start);
        kpi.put("to", end);
        kpi.put("planAttainmentRate", attainmentRate);
        kpi.put("totalPlans", totalPlans);
        kpi.put("completedPlans", completedPlans);
        kpi.put("fpy", fpy);
        kpi.put("goodQty", good);
        kpi.put("scrapQty", scrap);
        kpi.put("reworkQty", rework);
        kpi.put("outputPerPerson", outputPerPerson);
        kpi.put("activeOperators", operators);
        kpi.put("downtimeTopReasons", downtimeTop);
        return kpi;
    }

    // --- Helpers ---

    private Map<String, Object> loadOp(long opId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT o.*, p.plan_no, p.product_code, p.qty AS plan_qty, p.due_date, wc.hours_per_day
            FROM work_order_op o
            JOIN production_plan p ON p.id = o.plan_id
            JOIN work_center wc ON wc.id = o.work_center_id
            WHERE o.id = :id
            """, Map.of("id", opId));
        if (rows.isEmpty()) throw HttpError.notFound();
        return rows.getFirst();
    }

    private Map<String, Object> getOpDetail(long opId) {
        return jdbc.query("""
            SELECT o.*, wc.code AS work_center_code, wc.name AS work_center_name,
                   t.name AS team_name, e.name AS assignee_name
            FROM work_order_op o
            JOIN work_center wc ON wc.id = o.work_center_id
            LEFT JOIN team t ON t.id = o.team_id
            LEFT JOIN employee e ON e.id = o.assignee_id
            WHERE o.id = :id
            """, Map.of("id", opId), (rs, n) -> opRow(rs)).stream().findFirst().orElseThrow(HttpError::notFound);
    }

    private String generatePlanNo() {
        String prefix = "PP-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "-";
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM production_plan WHERE plan_no LIKE :prefix",
            Map.of("prefix", prefix + "%"), Integer.class);
        return prefix + String.format("%03d", (count == null ? 0 : count) + 1);
    }

    private static Map<String, Object> planRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("planNo", rs.getString("plan_no"));
        m.put("productRefId", rs.getObject("product_ref_id", Long.class));
        m.put("productCode", rs.getString("product_code"));
        m.put("productName", rs.getString("product_name"));
        m.put("orderRefId", rs.getObject("order_ref_id", Long.class));
        m.put("orderCode", rs.getString("order_code"));
        m.put("routingId", rs.getObject("routing_id", Long.class));
        m.put("routingName", rs.getString("routing_name"));
        m.put("qty", rs.getInt("qty"));
        m.put("goodQty", rs.getInt("good_qty"));
        m.put("dueDate", rs.getObject("due_date", LocalDate.class));
        m.put("priority", rs.getInt("priority"));
        m.put("status", rs.getString("status"));
        m.put("note", rs.getString("note"));
        m.put("opCount", rs.getInt("op_count"));
        m.put("doneOpCount", rs.getInt("done_op_count"));
        m.put("createdAt", rs.getObject("created_at", OffsetDateTime.class));
        m.put("completedAt", rs.getObject("completed_at", OffsetDateTime.class));
        return m;
    }

    private static Map<String, Object> opRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("planId", rs.getLong("plan_id"));
        m.put("stepSeq", rs.getInt("step_seq"));
        m.put("operation", rs.getString("operation"));
        m.put("workCenterId", rs.getLong("work_center_id"));
        m.put("workCenterCode", rs.getString("work_center_code"));
        m.put("workCenterName", rs.getString("work_center_name"));
        m.put("teamId", rs.getObject("team_id", Long.class));
        m.put("teamName", rs.getString("team_name"));
        m.put("assigneeId", rs.getObject("assignee_id", Long.class));
        m.put("assigneeName", rs.getString("assignee_name"));
        m.put("requiredSkill", rs.getString("required_skill"));
        m.put("stdMinutes", rs.getBigDecimal("std_minutes"));
        m.put("plannedQty", rs.getInt("planned_qty"));
        m.put("plannedStart", rs.getObject("planned_start", OffsetDateTime.class));
        m.put("plannedEnd", rs.getObject("planned_end", OffsetDateTime.class));
        m.put("overload", rs.getBoolean("overload"));
        m.put("status", rs.getString("status"));
        m.put("goodQty", rs.getInt("good_qty"));
        m.put("scrapQty", rs.getInt("scrap_qty"));
        m.put("reworkQty", rs.getInt("rework_qty"));
        return m;
    }

    private static String code(String raw, String label) {
        String v = required(raw, label, 64).toUpperCase(Locale.ROOT);
        if (!v.matches("[A-Z0-9][A-Z0-9_-]{0,63}")) {
            throw HttpError.bad(label + "只能包含英文字母、数字、下划线或连字符");
        }
        return v;
    }

    private static String required(String raw, String label, int max) {
        if (raw == null || raw.isBlank() || raw.strip().length() > max) {
            throw HttpError.bad(label + "不能为空且最多 " + max + " 字符");
        }
        return raw.strip();
    }

    private static String optional(String raw, int max) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.strip();
        if (s.length() > max) throw HttpError.bad("字段长度不能超过 " + max + " 字符");
        return s;
    }
}
