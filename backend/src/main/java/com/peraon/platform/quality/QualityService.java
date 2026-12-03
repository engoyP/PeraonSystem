package com.peraon.platform.quality;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.EventPublisher;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.identity.AuthService;
import com.peraon.platform.masterdata.ProductionReferences;
import com.peraon.platform.masterdata.ProductionReferences.Type;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class QualityService {
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final String CATEGORY_MATCH = """
            (q.category_code=:category OR EXISTS (
              SELECT 1 FROM quality_problem p WHERE p.ticket_id=q.id AND :category=ANY(p.categories)))
            """;
    private static final String TICKET_COLUMNS = """
            SELECT q.*, reporter.display_name AS reporter_name, assignee.display_name AS assignee_name,
              d.name AS department_name, COALESCE(category.label,q.category_code) AS category_label,
              COALESCE(severity.label,q.severity_code) AS severity_label,
              COALESCE(workshop.label,q.workshop_code) AS workshop_label, owner.display_name AS containment_owner_name,
              EXISTS (SELECT 1 FROM quality_problem p WHERE p.ticket_id=q.id) AS structured_feedback
            FROM quality_ticket q
            JOIN app_user reporter ON reporter.id=q.reporter_id
            JOIN app_user assignee ON assignee.id=q.assignee_id
            LEFT JOIN app_user owner ON owner.id=q.containment_owner_id
            LEFT JOIN department d ON d.id=q.department_id
            LEFT JOIN dictionary_entry category ON category.kind='category' AND category.code=q.category_code
            LEFT JOIN dictionary_entry severity ON severity.kind='severity' AND severity.code=q.severity_code
            LEFT JOIN dictionary_entry workshop ON workshop.kind='workshop' AND workshop.code=q.workshop_code
            """;
    private static final Set<String> KINDS = Set.of("COMPLAINT", "INTERNAL");
    private static final Set<String> PRODUCT_TYPES = Set.of("BT", "ZJ", "DJ", "CQG", "LGJ");
    private static final Set<String> RESP_TYPES = Set.of("DIRECT", "MANAGEMENT", "INSPECTION");
    private static final Set<String> STATUSES = Set.of("WAITING_ACCEPTANCE", "SUPPLEMENT", "CONFIRMATION",
            "RESPONSIBILITY", "IMPROVEMENT", "ARCHIVE_REVIEW", "CLOSED");
    private final NamedParameterJdbcTemplate jdbc;
    private final QualityAccess access;
    private final ProductionReferences references;
    private final AuthService auth;
    private final Audit audit;
    private final QualityTimingService timingService;
    private final EventPublisher events;

    public QualityService(NamedParameterJdbcTemplate jdbc, QualityAccess access, ProductionReferences references,
                          AuthService auth, Audit audit, QualityTimingService timingService, EventPublisher events) {
        this.jdbc = jdbc;
        this.access = access;
        this.references = references;
        this.auth = auth;
        this.audit = audit;
        this.timingService = timingService;
        this.events = events;
    }

    record Filters(String kind, String status, String search, boolean mine, LocalDate from, LocalDate to,
                   String category, String product, int limit, int offset) {}

    record NewTicket(String kind, String title, String description, String categoryCode, String severityCode,
                     String workshopCode, Long assigneeId, String customer, Long productRefId, Long orderRefId,
                     Long workOrderRefId, Long batchRefId, String productCode, String orderCode, String workOrderCode,
                     String batchCode, LocalDate occurredOn, String specification, String customerContact,
                     String feedbackChannel, Integer inspectionQuantity, Integer defectiveQuantity, List<Problem> problems,
                     String productType, String occurredTime, String discoveryLocation, String exceptionSource,
                     String channelOther, String sourceOther) {}
    record Problem(List<String> categories, String description, String otherCategory) {}
    record ContainmentMeasureInput(String content, Long ownerId, LocalDate dueDate, String notifyStatus) {}
    record ResponsibilityInput(String respType, String departmentName, String workshopName, String workshopOther,
                               String positionName, String personName, String signNote, String remark) {}

    record TicketAction(String action, String note, Long assigneeId, String title, String description,
                        String containment, String rootCause, String responsibility, String caseSummary,
                        Long containmentOwnerId, LocalDate containmentDueDate, BigDecimal lossAmount,
                        String productType, String compilerName, String reviewerName,
                        List<ContainmentMeasureInput> containmentMeasures,
                        List<ResponsibilityInput> responsibilities) {}
    record NewMeasure(String description, Long responsibleId, LocalDate dueDate) {}
    record MeasureAction(String action, String evidence, String note) {}

    Map<String, Object> options(Actor actor) {
        actor.require("quality.read");
        return Map.of(
                "categories", dictionary("category"),
                "severities", dictionary("severity"),
                "workshops", dictionary("workshop"),
                "assignees", assigneeOptions(),
                "users", actor.has("quality.process") ? auth.eligible("quality.read") : List.of());
    }

    private List<AuthService.UserOption> assigneeOptions() {
        Set<Long> readers = auth.eligible("quality.read").stream()
                .map(AuthService.UserOption::id).collect(java.util.stream.Collectors.toSet());
        return auth.eligible("quality.process").stream().filter(user -> readers.contains(user.id())).toList();
    }

    private List<Map<String, Object>> dictionary(String kind) {
        return jdbc.queryForList("SELECT code,label FROM dictionary_entry WHERE kind=:kind AND active ORDER BY id",
                Map.of("kind", kind));
    }

    List<Map<String, Object>> list(Actor actor, Filters filters) {
        Map<String, Object> args = new HashMap<>();
        StringBuilder where = new StringBuilder(" WHERE ").append(access.predicate(actor, "q", args));
        filter(where, args, "kind", "q.kind=:kind", choice(filters.kind(), KINDS, "反馈类型", false));
        filter(where, args, "status", "q.status=:status", choice(filters.status(), STATUSES, "工单状态", false));
        filter(where, args, "search",
                """
                (strpos(lower(concat_ws(' ',q.number,q.title,q.description,q.specification,q.customer,q.product_code,
                   q.order_code,q.work_order_code,q.batch_code)),lower(:search)) > 0 OR EXISTS (
                   SELECT 1 FROM quality_problem p WHERE p.ticket_id=q.id AND
                   strpos(lower(concat_ws(' ',p.description,p.other_category)),lower(:search)) > 0))
                """,
                string(filters.search(), 200, "搜索条件", false));
        filter(where, args, "category", CATEGORY_MATCH, string(filters.category(), 80, "异常分类", false));
        filter(where, args, "product", ProductionReferences.TICKET_PRODUCT_MATCH, string(filters.product(), 160, "产品编号或名称", false));
        if (filters.from() != null && filters.to() != null && filters.to().isBefore(filters.from())) {
            throw HttpError.bad("结束日期不能早于开始日期");
        }
        filter(where, args, "from", "q.created_at>=:from", boundary(filters.from(), 0));
        filter(where, args, "to", "q.created_at<:to", boundary(filters.to(), 1));
        if (filters.mine()) {
            filter(where, args, "mineActor", """
                    (q.reporter_id=:mineActor OR q.assignee_id=:mineActor OR EXISTS (
                      SELECT 1 FROM quality_measure mine_m WHERE mine_m.ticket_id=q.id AND mine_m.responsible_id=:mineActor))
                    """, actor.id());
        }
        args.put("limit", Math.min(Math.max(1, filters.limit()), 200));
        args.put("offset", Math.max(0, filters.offset()));
        return jdbc.query(TICKET_COLUMNS + where + " ORDER BY q.updated_at DESC,q.id DESC LIMIT :limit OFFSET :offset", args,
                QualityService::record);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Map<String, Object> workbench(Actor actor) {
        Map<String, Object> args = new HashMap<>(Map.of("actor", actor.id()));
        String scope = access.predicate(actor, "q", args);
        String overdue = "m.due_date < (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Shanghai')::date";
        Map<String, Object> totals = jdbc.queryForMap("""
                SELECT count(*) FILTER(WHERE q.status='WAITING_ACCEPTANCE' AND q.assignee_id=:actor) AS pending_accept,
                  count(*) FILTER(WHERE q.status='SUPPLEMENT' AND q.reporter_id=:actor) AS pending_supplement,
                  count(*) FILTER(WHERE q.status NOT IN ('WAITING_ACCEPTANCE','SUPPLEMENT','CLOSED')
                     AND q.assignee_id=:actor) AS active
                FROM quality_ticket q WHERE
                """ + scope, args);
        String measureWhere = " FROM quality_measure m JOIN quality_ticket q ON q.id=m.ticket_id WHERE "
                + scope + " AND q.status='IMPROVEMENT' AND m.status<>'VERIFIED'"
                + " AND (m.responsible_id=:actor OR q.assignee_id=:actor)";
        long overdueCount = jdbc.queryForObject("SELECT count(*)" + measureWhere + " AND " + overdue, args, Long.class);
        List<Map<String, Object>> measures = jdbc.query("""
                SELECT m.id,m.ticket_id,m.description,m.status,m.due_date,q.number,q.title,
                """ + overdue + " AS overdue" + measureWhere + " ORDER BY m.due_date,m.id LIMIT 50", args,
                QualityService::record);
        List<Map<String, Object>> tickets = jdbc.query(TICKET_COLUMNS + " WHERE " + scope + """
                 AND q.status<>'CLOSED' AND (q.assignee_id=:actor OR q.reporter_id=:actor)
                 ORDER BY q.updated_at DESC,q.id DESC LIMIT 50
                """, args, QualityService::record);
        Map<String, Object> counts = Map.of("pendingAccept", totals.get("pending_accept"),
                "pendingSupplement", totals.get("pending_supplement"), "active", totals.get("active"),
                "overdueMeasures", overdueCount);
        return Map.of("counts", counts, "tickets", tickets, "measures", measures);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> detail(Actor actor, long id) {
        Map<String, Object> ticket = ticket(actor, id, false);
        ticket.put("actions", actions(actor, ticket));
        ticket.put("problems", jdbc.query("""
                SELECT p.position,p.description,p.other_category,
                  ARRAY(SELECT COALESCE(d.label,c.code) FROM unnest(p.categories) WITH ORDINALITY AS c(code,ord)
                    LEFT JOIN dictionary_entry d ON d.kind='category' AND d.code=c.code ORDER BY c.ord) AS category_labels,
                  p.categories
                FROM quality_problem p WHERE p.ticket_id=:id ORDER BY p.position
                """, Map.of("id", id), (rs, index) -> {
                    var row = record(rs, index);
                    row.put("categories", (String[]) rs.getArray("categories").getArray());
                    row.put("categoryLabels", (String[]) rs.getArray("category_labels").getArray());
                    return row;
                }));
        if (ticket.get("inspectionQuantity") instanceof Integer quantity
                && ticket.get("defectiveQuantity") instanceof Integer defective) {
            ticket.put("defectRate", BigDecimal.valueOf(100L * defective)
                    .divide(BigDecimal.valueOf(quantity), 2, RoundingMode.HALF_UP));
        }
        List<Map<String, Object>> measures = jdbc.query("""
                SELECT m.*, owner.display_name AS responsible_name, verifier.display_name AS verified_by_name
                FROM quality_measure m JOIN app_user owner ON owner.id=m.responsible_id
                LEFT JOIN app_user verifier ON verifier.id=m.verified_by
                WHERE m.ticket_id=:id ORDER BY m.id
                """, Map.of("id", id), QualityService::record);
        for (var measure : measures) measure.put("actions", measureActions(actor, ticket, measure));
        ticket.put("measures", measures);
        ticket.put("canAddMeasure", assignedProcessor(actor, ticket) && "IMPROVEMENT".equals(ticket.get("status")));
        boolean ownsMeasure = measures.stream().anyMatch(measure -> actor.id() == (Long) measure.get("responsibleId")
                && Set.of("OPEN", "REJECTED").contains(measure.get("status")));
        ticket.put("canAttach", QualityAccess.canAttach(actor, (long) ticket.get("assigneeId"),
                (long) ticket.get("reporterId"), (String) ticket.get("kind"), (String) ticket.get("status"), ownsMeasure));
        ticket.put("canLink", assignedProcessor(actor, ticket) && actor.has("docs.read") && !"CLOSED".equals(ticket.get("status")));
        ticket.put("events", jdbc.query("""
                SELECT e.id,e.action,e.note,e.measure_id,e.created_at,u.display_name AS actor_name
                FROM quality_event e JOIN app_user u ON u.id=e.actor_id
                WHERE e.ticket_id=:id ORDER BY e.id
                """, Map.of("id", id), QualityService::record));
        ticket.put("containmentMeasures", jdbc.query("""
                SELECT c.*, u.display_name AS owner_name
                FROM quality_containment_measure c
                LEFT JOIN app_user u ON u.id=c.owner_id
                WHERE c.ticket_id=:id ORDER BY c.id
                """, Map.of("id", id), QualityService::record));
        ticket.put("responsibilities", jdbc.query("""
                SELECT * FROM quality_responsibility
                WHERE ticket_id=:id ORDER BY id
                """, Map.of("id", id), QualityService::record));
        ticket.put("timings", timingService.ticketTimings(id, Instant.now()));
        return ticket;
    }

    @Transactional
    Map<String, Object> create(Actor actor, NewTicket form) {
        return saveFeedback(actor, null, form);
    }

    @Transactional
    Map<String, Object> editFeedback(Actor actor, long id, NewTicket form) {
        var existing = ticket(actor, id, true);
        if (!canEditFeedback(actor, existing)) throw HttpError.forbidden();
        return saveFeedback(actor, existing, form);
    }

    private Map<String, Object> saveFeedback(Actor actor, Map<String, Object> existing, NewTicket form) {
        actor.require("quality.read");
        String kind = existing == null ? choice(form.kind(), KINDS, "反馈类型", true) : (String) existing.get("kind");
        actor.require(reportPermission(kind));
        boolean complaint = "COMPLAINT".equals(kind);
        if (existing == null) checkAssignee(form.assigneeId(), "品质接收人");
        List<Problem> problems = validateProblems(form.problems(), existing);
        Problem first = problems.isEmpty() ? null : problems.getFirst();
        Map<String, Object> args = new HashMap<>();
        args.put("kind", kind);
        args.put("title", string(form.title(), 200, "标题", true));
        args.put("description", first == null ? string(form.description(), 8000, "异常说明", true) : first.description());
        args.put("reporter", actor.id());
        args.put("department", actor.departmentId());
        args.put("assignee", form.assigneeId());
        args.put("category", first == null ? activeDictionary("category", form.categoryCode(), "异常分类", true) : first.categories().getFirst());
        args.put("severity", retainedDictionary(existing, "severity", form.severityCode(), "严重度"));
        args.put("workshop", complaint ? null : retainedDictionary(existing, "workshop", form.workshopCode(), "车间"));
        args.put("customer", complaint ? string(form.customer(), 200, "客户", true) : null);
        args.put("occurredOn", validDate(form.occurredOn(), "反馈或发生日期"));
        args.put("specification", string(form.specification(), 200, "规格型号", false));
        args.put("customerContact", complaint ? string(form.customerContact(), 120, "客户反馈人", false) : null);
        args.put("feedbackChannel", complaint ? string(form.feedbackChannel(), 80, "反馈渠道", false) : null);
        args.put("productType", choice(form.productType(), PRODUCT_TYPES, "产品类型", false));
        args.put("occurredTime", complaint ? null : string(form.occurredTime(), 40, "发生时间", false));
        args.put("discoveryLocation", complaint ? null : string(form.discoveryLocation(), 120, "发现地点", false));
        args.put("exceptionSource", complaint ? null : string(form.exceptionSource(), 80, "异常来源", false));
        args.put("channelOther", complaint ? string(form.channelOther(), 120, "其他反馈渠道", false) : null);
        args.put("sourceOther", complaint ? null : string(form.sourceOther(), 120, "其他异常来源", false));
        Integer inspected = form.inspectionQuantity();
        Integer defective = form.defectiveQuantity();
        if ((inspected == null) != (defective == null)
                || inspected != null && (inspected <= 0 || defective < 0 || defective > inspected)) {
            throw HttpError.bad("请同时填写数量，且不良或异常数量不能超过检验或订单数量");
        }
        args.put("inspectionQuantity", inspected);
        args.put("defectiveQuantity", defective);
        Map<Type, Long> requested = new EnumMap<>(Type.class);
        select(requested, Type.PRODUCT, form.productRefId());
        select(requested, Type.ORDER, form.orderRefId());
        select(requested, Type.WORK_ORDER, form.workOrderRefId());
        select(requested, Type.BATCH, form.batchRefId());
        Map<Type, ProductionReferences.Reference> links = references.validateSelection(requested);
        productionReference(args, "product", links.get(Type.PRODUCT), form.productCode());
        productionReference(args, "order", links.get(Type.ORDER), form.orderCode());
        productionReference(args, "workOrder", links.get(Type.WORK_ORDER), form.workOrderCode());
        productionReference(args, "batch", links.get(Type.BATCH), form.batchCode());
        long id;
        if (existing == null) {
            id = jdbc.queryForObject("""
                INSERT INTO quality_ticket(kind,title,description,status,reporter_id,department_id,assignee_id,
                  category_code,severity_code,workshop_code,customer,product_ref_id,order_ref_id,work_order_ref_id,
                  batch_ref_id,product_code,order_code,work_order_code,batch_code,occurred_on,specification,
                  customer_contact,feedback_channel,inspection_quantity,defective_quantity,
                  product_type,occurred_time,discovery_location,exception_source,channel_other,source_other)
                VALUES (:kind,:title,:description,'WAITING_ACCEPTANCE',:reporter,:department,:assignee,
                  :category,:severity,:workshop,:customer,:productRefId,:orderRefId,:workOrderRefId,
                  :batchRefId,:productCode,:orderCode,:workOrderCode,:batchCode,:occurredOn,:specification,
                  :customerContact,:feedbackChannel,:inspectionQuantity,:defectiveQuantity,
                  :productType,:occurredTime,:discoveryLocation,:exceptionSource,:channelOther,:sourceOther) RETURNING id
                """, args, Long.class);
            timingService.startStage(id, "ACCEPTANCE", kind, Instant.now());
            event(actor, id, "CREATE", null, null);
        } else {
            id = (long) existing.get("id");
            args.put("id", id);
            boolean supplement = "SUPPLEMENT".equals(existing.get("status"));
            args.put("status", supplement ? "CONFIRMATION" : "WAITING_ACCEPTANCE");
            updateTicket(args, """
                    status=:status,title=:title,description=:description,category_code=:category,severity_code=:severity,
                    workshop_code=:workshop,customer=:customer,product_ref_id=:productRefId,order_ref_id=:orderRefId,
                    work_order_ref_id=:workOrderRefId,batch_ref_id=:batchRefId,product_code=:productCode,order_code=:orderCode,
                    work_order_code=:workOrderCode,batch_code=:batchCode,occurred_on=:occurredOn,specification=:specification,
                    customer_contact=:customerContact,feedback_channel=:feedbackChannel,
                    inspection_quantity=:inspectionQuantity,defective_quantity=:defectiveQuantity,
                    product_type=:productType,occurred_time=:occurredTime,discovery_location=:discoveryLocation,
                    exception_source=:exceptionSource,channel_other=:channelOther,source_other=:sourceOther
                    """);
            if (supplement) {
                reallocateNumbersIfProductTypeChanged(id, existing, (String) args.get("productType"));
                timingService.resumeStage(id, "CONFIRMATION");
            }
            jdbc.update("DELETE FROM quality_problem WHERE ticket_id=:id", args);
            event(actor, id, supplement ? "RESUBMIT" : "EDIT_FEEDBACK",
                    "原始标题：" + existing.get("title") + "\n原始说明：" + existing.get("description"), null);
        }
        for (int i = 0; i < problems.size(); i++) {
            Problem problem = problems.get(i);
            var params = new HashMap<String, Object>();
            params.put("id", id);
            params.put("position", i + 1);
            params.put("categories", new SqlArrayValue("text", problem.categories().toArray()));
            params.put("description", problem.description());
            params.put("other", problem.otherCategory());
            jdbc.update("""
                    INSERT INTO quality_problem(ticket_id,position,categories,description,other_category)
                    VALUES (:id,:position,:categories,:description,:other)
                    """, params);
        }
        return detail(actor, id);
    }

    private String retainedDictionary(Map<String, Object> existing, String kind, String code, String label) {
        if (existing != null && code != null && code.equals(existing.get(kind + "Code"))) return code;
        return activeDictionary(kind, code, label, true);
    }

    private List<Problem> validateProblems(List<Problem> problems, Map<String, Object> existing) {
        if (problems == null && existing == null) return List.of();
        if (problems == null || problems.isEmpty() || problems.size() > 15) throw HttpError.bad("每张异常单须填写 1 至 15 条问题");
        Set<String> available = dictionary("category").stream().map(row -> (String) row.get("code"))
                .collect(java.util.stream.Collectors.toSet());
        if (existing != null) {
            available.add((String) existing.get("categoryCode"));
            available.addAll(jdbc.queryForList("SELECT unnest(categories) FROM quality_problem WHERE ticket_id=:id",
                    Map.of("id", existing.get("id")), String.class));
        }
        return problems.stream().map(problem -> {
            if (problem == null || problem.categories() == null || problem.categories().isEmpty()
                    || problem.categories().stream().anyMatch(code -> !available.contains(code))) {
                throw HttpError.bad("每条问题须选择有效的异常分类");
            }
            List<String> categories = problem.categories().stream().distinct().toList();
            return new Problem(categories, string(problem.description(), 4000, "问题描述", true),
                    categories.contains("OTHER") ? string(problem.otherCategory(), 100, "其他分类说明", true) : null);
        }).toList();
    }

    private static LocalDate validDate(LocalDate value, String label) {
        if (value != null && (value.getYear() < 1900 || value.getYear() > 9999)) throw HttpError.bad(label + "超出有效范围");
        return value;
    }

    private static void select(Map<Type, Long> refs, Type type, Long id) {
        if (id != null) refs.put(type, id);
    }

    private static void productionReference(Map<String, Object> args, String key, ProductionReferences.Reference link, String raw) {
        args.put(key + "RefId", link == null ? null : link.id());
        args.put(key + "Code", link == null ? string(raw, 160, "业务编号", false) : link.code());
    }

    @Transactional
    Map<String, Object> apply(Actor actor, long id, TicketAction form) {
        var ticket = ticket(actor, id, true);
        String action = string(form.action(), 40, "操作", true);
        List<String> allowed = actions(actor, ticket);
        if (!allowed.contains(action)) throw HttpError.conflict("当前角色或工单阶段不允许此操作");
        Map<String, Object> args = new HashMap<>(Map.of("id", id));
        String note = string(form.note(), 4000, "处理说明", false);
        String kind = (String) ticket.get("kind");
        String status = (String) ticket.get("status");
        Instant now = Instant.now();
        switch (action) {
            case "ACCEPT" -> {
                String productType = ticket.get("productType") instanceof String pt && PRODUCT_TYPES.contains(pt) ? pt : "BT";
                LocalDate acceptDate = now.atZone(ZONE).toLocalDate();
                args.put("number", allocateNumber(productType, "YC", acceptDate));
                args.put("ledgerNumber", "COMPLAINT".equals(kind) ? allocateNumber(productType, "KH", acceptDate) : null);
                updateTicket(args, "status='CONFIRMATION',accepted_at=CURRENT_TIMESTAMP,number=:number,ledger_number=:ledgerNumber");
                timingService.completeStage(id, "ACCEPTANCE", now);
                timingService.startStage(id, "CONFIRMATION", kind, now);
            }
            case "REQUEST_SUPPLEMENT", "REQUIRE_SUPPLEMENT" -> {
                note = string(form.note(), 4000, "补资料要求", true);
                updateTicket(args, "status='SUPPLEMENT'");
                timingService.pauseStage(id, "CONFIRMATION", now);
            }
            case "RESUBMIT" -> {
                args.put("title", form.title() == null ? ticket.get("title") : string(form.title(), 200, "标题", true));
                args.put("description", string(form.description(), 8000, "补充后的异常说明", true));
                String newProductType = form.productType() == null
                        ? (String) ticket.get("productType")
                        : choice(form.productType(), PRODUCT_TYPES, "产品类型", false);
                args.put("productType", newProductType);
                updateTicket(args, "status='CONFIRMATION',title=:title,description=:description,product_type=:productType");
                reallocateNumbersIfProductTypeChanged(id, ticket, newProductType);
                timingService.resumeStage(id, "CONFIRMATION");
                note = (note == null ? "" : note + "\n") + "原始标题：" + ticket.get("title") + "\n原始说明：" + ticket.get("description");
            }
            case "REASSIGN", "TRANSFER" -> {
                checkAssignee(form.assigneeId(), "新接收人");
                if (form.assigneeId().equals(ticket.get("assigneeId"))) throw HttpError.bad("请选择其他品质接收人");
                note = string(form.note(), 4000, "改派原因", true) + "（原接收人：" + ticket.get("assigneeName")
                        + "，新接收人：" + userName(form.assigneeId()) + "）";
                args.put("assignee", form.assigneeId());
                updateTicket(args, "assignee_id=:assignee");
            }
            case "SAVE_DRAFT" -> saveStageDraft(id, status, form, args);
            case "CONFIRM" -> {
                args.put("containment", string(form.containment(), 4000, "异常确认与临时处置", true));
                LocalDate due = validDate(form.containmentDueDate(), "临时措施计划完成日期");
                if ((form.containmentOwnerId() == null) != (due == null)) throw HttpError.bad("请同时填写临时措施负责人和计划完成日期");
                if (due != null) checkUser(form.containmentOwnerId(), "quality.read", "临时措施负责人");
                args.put("owner", form.containmentOwnerId());
                args.put("due", due);
                updateTicket(args, "status='RESPONSIBILITY',containment=:containment,containment_owner_id=:owner,containment_due_date=:due");
                if (form.containmentMeasures() != null) saveContainmentMeasures(id, form.containmentMeasures());
                timingService.completeStage(id, "CONFIRMATION", now);
                timingService.startStage(id, "RESPONSIBILITY", kind, now);
            }
            case "ASSIGN_RESPONSIBILITY" -> {
                args.put("responsibility", string(form.responsibility(), 4000, "责任划分", true));
                BigDecimal loss = validLossAmount(form.lossAmount());
                args.put("loss", loss);
                args.put("rootCause", form.rootCause() == null ? ticket.get("rootCause") : string(form.rootCause(), 4000, "原因分析", false));
                args.put("compilerName", string(form.compilerName(), 80, "编制人", false));
                args.put("reviewerName", string(form.reviewerName(), 80, "审核人", false));
                updateTicket(args, "status='IMPROVEMENT',responsibility=:responsibility,loss_amount=:loss,root_cause=:rootCause,compiler_name=:compilerName,reviewer_name=:reviewerName");
                if (form.responsibilities() != null) saveResponsibilities(id, form.responsibilities());
                timingService.completeStage(id, "RESPONSIBILITY", now);
                timingService.startStage(id, "IMPROVEMENT", kind, now);
            }
            case "RETURN_PREVIOUS" -> {
                note = string(form.note(), 4000, "退回原因", true);
                String targetStage = switch (status) {
                    case "RESPONSIBILITY" -> "CONFIRMATION";
                    case "IMPROVEMENT" -> "RESPONSIBILITY";
                    case "ARCHIVE_REVIEW" -> "OUTSIDE_RESPONSIBILITY".equals(ticket.get("archiveRoute"))
                            ? "CONFIRMATION" : "IMPROVEMENT";
                    default -> throw HttpError.conflict("当前阶段不允许退回");
                };
                String extra = "CONFIRMATION".equals(targetStage) || "IMPROVEMENT".equals(targetStage) ? ",archive_route=NULL" : "";
                args.put("targetStatus", targetStage);
                updateTicket(args, "status=:targetStatus" + extra);
                timingService.startStage(id, targetStage, kind, now);
            }
            case "BACK_TO_CONFIRMATION" -> {
                updateTicket(args, "status='CONFIRMATION',archive_route=NULL");
                timingService.startStage(id, "CONFIRMATION", kind, now);
            }
            case "BACK_TO_RESPONSIBILITY" -> {
                updateTicket(args, "status='RESPONSIBILITY'");
                timingService.startStage(id, "RESPONSIBILITY", kind, now);
            }
            case "BACK_TO_IMPROVEMENT" -> {
                updateTicket(args, "status='IMPROVEMENT',archive_route=NULL");
                timingService.startStage(id, "IMPROVEMENT", kind, now);
            }
            case "OUTSIDE_RESPONSIBILITY" -> {
                note = string(form.note(), 4000, "非本公司责任说明", true);
                if ((Long) measureCounts(args).get("pending") > 0) {
                    throw HttpError.conflict("请先完成已有改善措施的效果复核");
                }
                updateTicket(args, "status='ARCHIVE_REVIEW',archive_route='OUTSIDE_RESPONSIBILITY'");
                timingService.completeStage(id, "CONFIRMATION", now);
                timingService.startStage(id, "ARCHIVE_REVIEW", kind, now);
            }
            case "SUBMIT_ARCHIVE" -> {
                checkImprovement(args, note);
                args.put("rootCause", string(form.rootCause(), 4000, "原因分析", true));
                updateTicket(args, "status='ARCHIVE_REVIEW',archive_route='SUBMIT_ARCHIVE',root_cause=:rootCause");
                timingService.completeStage(id, "IMPROVEMENT", now);
                timingService.startStage(id, "ARCHIVE_REVIEW", kind, now);
            }
            case "CLOSE" -> {
                if ("IMPROVEMENT".equals(status)) checkImprovement(args, note);
                updateTicket(args, "status='CLOSED',closed_at=CURRENT_TIMESTAMP");
                timingService.completeStage(id, status, now);
            }
            case "PUBLISH_CASE" -> {
                args.put("summary", string(form.caseSummary(), 5000, "审核后的案例摘要", true));
                args.put("publisher", actor.id());
                updateTicket(args, "case_published=true,case_summary=:summary,case_published_at=CURRENT_TIMESTAMP,case_published_by=:publisher");
            }
            case "UNPUBLISH_CASE" -> updateTicket(args, "case_published=false");
            default -> throw HttpError.bad("未知工单操作");
        }
        event(actor, id, action, note, null);
        if (("REASSIGN".equals(action) || "TRANSFER".equals(action)) && !visible(actor, id)) {
            return Map.of("id", id, "reassigned", true, "visible", false);
        }
        return detail(actor, id);
    }

    private Map<String, Object> measureCounts(Map<String, Object> args) {
        return jdbc.queryForMap("""
                SELECT count(*) AS total, count(*) FILTER(WHERE status<>'VERIFIED') AS pending
                FROM quality_measure WHERE ticket_id=:id
                """, args);
    }

    private void checkImprovement(Map<String, Object> args, String note) {
        var state = measureCounts(args);
        if ((Long) state.get("pending") > 0) throw HttpError.conflict("所有改善措施通过效果复核后才能归档");
        if ((Long) state.get("total") == 0 && note == null) throw HttpError.bad("无需改善措施时，请填写原因");
    }

    @Transactional
    Map<String, Object> addMeasure(Actor actor, long id, NewMeasure form) {
        var ticket = ticket(actor, id, true);
        if (!assignedProcessor(actor, ticket)) throw HttpError.forbidden();
        if (!"IMPROVEMENT".equals(ticket.get("status"))) throw HttpError.conflict("只有在改善阶段才能添加措施");
        checkUser(form.responsibleId(), "quality.read", "措施负责人");
        if (form.dueDate() == null) throw HttpError.bad("请填写改善期限");
        if (form.dueDate().getYear() < 1900 || form.dueDate().getYear() > 9999) throw HttpError.bad("改善期限超出有效范围");
        String description = string(form.description(), 4000, "改善措施", true);
        Long measureId = jdbc.queryForObject("""
                INSERT INTO quality_measure(ticket_id,responsible_id,description,due_date)
                VALUES(:id,:owner,:description,:dueDate) RETURNING id
                """, Map.of("id", id, "owner", form.responsibleId(), "description", description,
                "dueDate", form.dueDate()), Long.class);
        event(actor, id, "ADD_MEASURE", null, measureId);
        touch(id);
        return detail(actor, id);
    }

    @Transactional
    Map<String, Object> applyMeasure(Actor actor, long id, long measureId, MeasureAction form) {
        var ticket = ticket(actor, id, true);
        var params = new HashMap<String, Object>(Map.of("id", id, "measureId", measureId));
        List<Map<String, Object>> found = jdbc.query("SELECT * FROM quality_measure WHERE id=:measureId AND ticket_id=:id",
                params, QualityService::record);
        if (found.isEmpty()) throw HttpError.notFound();
        var measure = found.getFirst();
        String action = string(form.action(), 40, "措施操作", true);
        if (!measureActions(actor, ticket, measure).contains(action)) {
            throw HttpError.conflict("当前角色或措施阶段不允许此操作");
        }
        String note = string(form.note(), 4000, "复核说明", "REJECT".equals(action));
        String update;
        if ("COMPLETE".equals(action)) {
            params.put("evidence", string(form.evidence(), 6000, "改善完成证据", true));
            update = "status='SUBMITTED',evidence=:evidence,completed_at=CURRENT_TIMESTAMP,review_note=NULL,verified_by=NULL,verified_at=NULL";
            if (note == null) note = (String) params.get("evidence");
        } else {
            params.put("review", note);
            params.put("actor", actor.id());
            params.put("status", "VERIFY".equals(action) ? "VERIFIED" : "REJECTED");
            update = "status=:status,review_note=:review,verified_by=:actor,verified_at=CURRENT_TIMESTAMP";
        }
        jdbc.update("UPDATE quality_measure SET " + update + ",updated_at=CURRENT_TIMESTAMP WHERE id=:measureId", params);
        event(actor, id, "MEASURE_" + action, note, measureId);
        touch(id);
        return detail(actor, id);
    }

    private List<String> actions(Actor actor, Map<String, Object> ticket) {
        String status = (String) ticket.get("status");
        if ("CLOSED".equals(status)) {
            if (!actor.has("quality.case.publish")) return List.of();
            return List.of(Boolean.TRUE.equals(ticket.get("casePublished")) ? "UNPUBLISH_CASE" : "PUBLISH_CASE");
        }
        List<String> allowed = new ArrayList<>();
        if (assignedProcessor(actor, ticket)) {
            switch (status) {
                case "WAITING_ACCEPTANCE" -> allowed.add("ACCEPT");
                case "CONFIRMATION" -> allowed.addAll(List.of("CONFIRM", "REQUEST_SUPPLEMENT", "REQUIRE_SUPPLEMENT",
                        "OUTSIDE_RESPONSIBILITY", "SAVE_DRAFT"));
                case "RESPONSIBILITY" -> allowed.addAll(List.of("ASSIGN_RESPONSIBILITY", "BACK_TO_CONFIRMATION",
                        "RETURN_PREVIOUS", "SAVE_DRAFT"));
                case "IMPROVEMENT" -> {
                    allowed.addAll(List.of("SUBMIT_ARCHIVE", "BACK_TO_RESPONSIBILITY", "RETURN_PREVIOUS", "SAVE_DRAFT"));
                    if (!hasProblems(ticket)) allowed.add("CLOSE");
                }
                case "ARCHIVE_REVIEW" -> allowed.addAll(List.of("CLOSE", "RETURN_PREVIOUS",
                        "OUTSIDE_RESPONSIBILITY".equals(ticket.get("archiveRoute")) ? "BACK_TO_CONFIRMATION" : "BACK_TO_IMPROVEMENT"));
                default -> { }
            }
            allowed.addAll(List.of("REASSIGN", "TRANSFER"));
        } else if ("ALL".equals(actor.scope()) && actor.has("quality.process")
                && !eligibleAssignee((Long) ticket.get("assigneeId"))) {
            allowed.addAll(List.of("REASSIGN", "TRANSFER"));
        }
        if (canEditFeedback(actor, ticket)) {
            allowed.add("EDIT_FEEDBACK");
            if ("SUPPLEMENT".equals(status) && !hasProblems(ticket)) allowed.add("RESUBMIT");
        }
        return allowed;
    }

    private static boolean hasProblems(Map<String, Object> ticket) {
        return Boolean.TRUE.equals(ticket.get("structuredFeedback"));
    }

    private static boolean canEditFeedback(Actor actor, Map<String, Object> ticket) {
        return Set.of("WAITING_ACCEPTANCE", "SUPPLEMENT").contains(ticket.get("status"))
                && actor.id() == (Long) ticket.get("reporterId")
                && actor.has(reportPermission((String) ticket.get("kind")));
    }

    private static List<String> measureActions(Actor actor, Map<String, Object> ticket, Map<String, Object> measure) {
        if (!"IMPROVEMENT".equals(ticket.get("status"))) return List.of();
        String status = (String) measure.get("status");
        if (("OPEN".equals(status) || "REJECTED".equals(status)) && actor.id() == (Long) measure.get("responsibleId")) {
            return List.of("COMPLETE");
        }
        if ("SUBMITTED".equals(status) && assignedProcessor(actor, ticket)) return List.of("VERIFY", "REJECT");
        return List.of();
    }

    public static String formatTicketNumber(String productType, String seqKind, String yymm, long counter) {
        String pt = (productType != null && PRODUCT_TYPES.contains(productType)) ? productType : "BT";
        return pt + "-" + seqKind + "-" + yymm + "-" + String.format(Locale.ROOT, "%02d", counter);
    }

    private String allocateNumber(String productType, String seqKind, LocalDate monthDate) {
        String yymm = monthDate.format(DateTimeFormatter.ofPattern("yyMM"));
        String prefixMonth = seqKind + "-" + yymm;
        long next = jdbc.queryForObject("""
                INSERT INTO quality_number_counter(prefix_month, counter) VALUES (:pm, 1)
                ON CONFLICT (prefix_month) DO UPDATE SET counter = quality_number_counter.counter + 1
                RETURNING counter
                """, Map.of("pm", prefixMonth), Long.class);
        return formatTicketNumber(productType, seqKind, yymm, next);
    }

    private void reallocateNumbersIfProductTypeChanged(long id, Map<String, Object> existing, String newProductType) {
        String oldNumber = (String) existing.get("number");
        String oldProductType = (String) existing.get("productType");
        if (oldNumber == null || newProductType == null || newProductType.equals(oldProductType)) return;
        Instant acceptedAt = existing.get("acceptedAt") instanceof Instant inst ? inst : Instant.now();
        LocalDate acceptDate = acceptedAt.atZone(ZONE).toLocalDate();
        String newNumber = allocateNumber(newProductType, "YC", acceptDate);
        String oldLedger = (String) existing.get("ledgerNumber");
        String newLedger = "COMPLAINT".equals(existing.get("kind"))
                ? allocateNumber(newProductType, "KH", acceptDate)
                : oldLedger;
        List<String> prev = new ArrayList<>();
        if (existing.get("previousNumbers") instanceof String[] arr) {
            prev.addAll(java.util.Arrays.asList(arr));
        }
        prev.add(oldNumber);
        if (oldLedger != null) prev.add(oldLedger);
        var params = new HashMap<String, Object>();
        params.put("id", id);
        params.put("number", newNumber);
        params.put("ledgerNumber", newLedger);
        params.put("prev", new SqlArrayValue("text", prev.toArray(String[]::new)));
        updateTicket(params, "number=:number,ledger_number=:ledgerNumber,previous_numbers=:prev");
    }

    private void saveStageDraft(long id, String status, TicketAction form, Map<String, Object> args) {
        switch (status) {
            case "CONFIRMATION" -> {
                args.put("containment", string(form.containment(), 4000, "异常确认与临时处置", false));
                LocalDate due = validDate(form.containmentDueDate(), "临时措施计划完成日期");
                if (form.containmentOwnerId() != null) checkUser(form.containmentOwnerId(), "quality.read", "临时措施负责人");
                args.put("owner", form.containmentOwnerId());
                args.put("due", due);
                updateTicket(args, "containment=:containment,containment_owner_id=:owner,containment_due_date=:due");
                if (form.containmentMeasures() != null) saveContainmentMeasures(id, form.containmentMeasures());
            }
            case "RESPONSIBILITY" -> {
                args.put("responsibility", string(form.responsibility(), 4000, "责任划分", false));
                args.put("loss", validLossAmount(form.lossAmount()));
                args.put("rootCause", string(form.rootCause(), 4000, "原因分析", false));
                args.put("compilerName", string(form.compilerName(), 80, "编制人", false));
                args.put("reviewerName", string(form.reviewerName(), 80, "审核人", false));
                updateTicket(args, "responsibility=:responsibility,loss_amount=:loss,root_cause=:rootCause,compiler_name=:compilerName,reviewer_name=:reviewerName");
                if (form.responsibilities() != null) saveResponsibilities(id, form.responsibilities());
            }
            case "IMPROVEMENT" -> {
                args.put("rootCause", string(form.rootCause(), 4000, "原因分析", false));
                updateTicket(args, "root_cause=:rootCause");
            }
            default -> throw HttpError.conflict("当前阶段不支持保存草稿");
        }
    }

    private void saveContainmentMeasures(long ticketId, List<ContainmentMeasureInput> items) {
        if (items.size() > 50) throw HttpError.bad("临时处置措施最多填写 50 条");
        jdbc.update("DELETE FROM quality_containment_measure WHERE ticket_id=:ticketId", Map.of("ticketId", ticketId));
        for (var item : items) {
            if (item == null) continue;
            String content = string(item.content(), 4000, "临时措施内容", true);
            if (item.ownerId() != null) checkUser(item.ownerId(), "quality.read", "临时措施负责人");
            LocalDate due = validDate(item.dueDate(), "临时措施期限");
            String notifyStatus = string(item.notifyStatus(), 40, "通知状态", false);
            var params = new HashMap<String, Object>();
            params.put("ticketId", ticketId);
            params.put("content", content);
            params.put("ownerId", item.ownerId());
            params.put("dueDate", due);
            params.put("notifyStatus", notifyStatus);
            jdbc.update("""
                    INSERT INTO quality_containment_measure(ticket_id, content, owner_id, due_date, notify_status)
                    VALUES (:ticketId, :content, :ownerId, :dueDate, :notifyStatus)
                    """, params);
        }
    }

    private void saveResponsibilities(long ticketId, List<ResponsibilityInput> items) {
        if (items.size() > 50) throw HttpError.bad("责任划分记录最多填写 50 条");
        jdbc.update("DELETE FROM quality_responsibility WHERE ticket_id=:ticketId", Map.of("ticketId", ticketId));
        for (var item : items) {
            if (item == null) continue;
            String respType = choice(item.respType(), RESP_TYPES, "责任类型", true);
            var params = new HashMap<String, Object>();
            params.put("ticketId", ticketId);
            params.put("respType", respType);
            params.put("departmentName", string(item.departmentName(), 120, "责任部门", false));
            params.put("workshopName", string(item.workshopName(), 120, "责任车间", false));
            params.put("workshopOther", string(item.workshopOther(), 120, "其他车间", false));
            params.put("positionName", string(item.positionName(), 120, "岗位", false));
            params.put("personName", string(item.personName(), 80, "责任人", false));
            params.put("signNote", string(item.signNote(), 200, "签字说明", false));
            params.put("remark", string(item.remark(), 1000, "备注", false));
            jdbc.update("""
                    INSERT INTO quality_responsibility(ticket_id, resp_type, department_name, workshop_name, workshop_other,
                      position_name, person_name, sign_note, remark)
                    VALUES (:ticketId, :respType, :departmentName, :workshopName, :workshopOther,
                      :positionName, :personName, :signNote, :remark)
                    """, params);
        }
    }

    private static BigDecimal validLossAmount(BigDecimal loss) {
        if (loss != null && (loss.signum() < 0 || loss.scale() > 2 || loss.compareTo(new BigDecimal("1000000000000")) >= 0)) {
            throw HttpError.bad("直接经济损失须为非负金额，最多保留两位小数");
        }
        return loss;
    }

    private Map<String, Object> ticket(Actor actor, long id, boolean lock) {
        Map<String, Object> args = new HashMap<>(Map.of("id", id));
        String scope = access.predicate(actor, "q", args);
        String sql = TICKET_COLUMNS + " WHERE q.id=:id AND " + scope + (lock ? " FOR UPDATE OF q" : "");
        List<Map<String, Object>> found = jdbc.query(sql, args, QualityService::record);
        if (found.isEmpty()) throw HttpError.notFound();
        return found.getFirst();
    }

    private boolean visible(Actor actor, long id) {
        Map<String, Object> args = new HashMap<>(Map.of("id", id));
        String scope = access.predicate(actor, "q", args);
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM quality_ticket q WHERE q.id=:id AND "
                + scope + ")", args, Boolean.class));
    }

    private void updateTicket(Map<String, Object> args, String updates) {
        jdbc.update("UPDATE quality_ticket SET " + updates + ",updated_at=CURRENT_TIMESTAMP WHERE id=:id", args);
    }

    private void touch(long id) {
        jdbc.update("UPDATE quality_ticket SET updated_at=CURRENT_TIMESTAMP WHERE id=:id", Map.of("id", id));
    }

    private void event(Actor actor, long id, String action, String note, Long measureId) {
        Map<String, Object> args = new HashMap<>(Map.of("id", id, "actor", actor.id(), "action", action));
        args.put("note", note);
        args.put("measureId", measureId);
        jdbc.update("""
                INSERT INTO quality_event(ticket_id,actor_id,action,note,measure_id)
                VALUES(:id,:actor,:action,:note,:measureId)
                """, args);
        audit.log(actor, "QUALITY_" + action, "quality_ticket", Long.toString(id));
        String routingKey = "CREATE".equals(action) ? "quality.ticket.created" : "quality.ticket.action";
        events.publish(routingKey, Map.of(
                "ticketId", id,
                "action", action,
                "actor", actor.username(),
                "actorId", actor.id()));
    }

    private void checkUser(Long id, String permission, String label) {
        if (id == null || !auth.eligible(id, permission)) throw HttpError.bad("请选择有效的" + label);
    }

    private void checkAssignee(Long id, String label) {
        if (id == null || !eligibleAssignee(id)) throw HttpError.bad("请选择有效的" + label);
    }

    private boolean eligibleAssignee(long id) {
        return auth.eligible(id, "quality.process") && auth.eligible(id, "quality.read");
    }

    private String userName(long id) {
        return jdbc.queryForObject("SELECT display_name FROM app_user WHERE id=:id", Map.of("id", id), String.class);
    }

    private String activeDictionary(String kind, String raw, String label, boolean required) {
        String code = string(raw, 80, label, required);
        if (code != null && !Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM dictionary_entry WHERE kind=:kind AND code=:code AND active)
                """, Map.of("kind", kind, "code", code), Boolean.class))) throw HttpError.bad(label + "不存在或已停用");
        return code;
    }

    private static boolean assignedProcessor(Actor actor, Map<String, Object> ticket) {
        return actor.has("quality.process") && actor.id() == (Long) ticket.get("assigneeId");
    }

    private static String reportPermission(String kind) {
        return "COMPLAINT".equals(kind) ? "quality.report.complaint" : "quality.report.internal";
    }

    private static void filter(StringBuilder sql, Map<String, Object> args, String name, String expr, Object val) {
        if (val == null) return;
        sql.append(" AND ").append(expr);
        args.put(name, val);
    }

    private static Object boundary(LocalDate value, int days) {
        if (value == null) return null;
        if (value.getYear() < 1900 || value.getYear() > 9999) throw HttpError.bad("日期超出可查询范围");
        return value.plusDays(days).atStartOfDay(ZONE).toOffsetDateTime();
    }

    private static String choice(String value, Set<String> allowed, String label, boolean required) {
        String v = string(value, 80, label, required);
        if (v != null && !allowed.contains(v)) throw HttpError.bad(label + "无效");
        return v;
    }

    private static String string(String value, int max, String label, boolean required) {
        String v = value == null ? "" : value.strip();
        if (required && v.isEmpty()) throw HttpError.bad(label + "不能为空");
        if (v.length() > max || v.indexOf(0) >= 0) throw HttpError.bad(label + "长度过长或含非法字符");
        return v.isEmpty() ? null : v;
    }

    private static Map<String, Object> record(ResultSet rs, int index) throws SQLException {
        var record = new LinkedHashMap<String, Object>();
        var columns = rs.getMetaData();
        for (int i = 1; i <= columns.getColumnCount(); i++) {
            String[] parts = columns.getColumnLabel(i).split("_");
            StringBuilder name = new StringBuilder(parts[0]);
            for (int j = 1; j < parts.length; j++) {
                name.append(Character.toUpperCase(parts[j].charAt(0))).append(parts[j].substring(1));
            }
            Object value = rs.getObject(i);
            if (value instanceof java.sql.Timestamp ts) value = ts.toInstant();
            if (value instanceof java.sql.Date date) value = date.toLocalDate();
            if (value instanceof java.sql.Array arr) value = arr.getArray();
            record.put(name.toString(), value);
        }
        return record;
    }
}
