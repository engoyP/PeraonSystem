package com.peraon.platform.quality;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.HttpError;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class QualityTimingService {
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final List<String> STAGES = List.of(
            "ACCEPTANCE", "CONFIRMATION", "RESPONSIBILITY", "IMPROVEMENT", "ARCHIVE_REVIEW");
    private static final Map<String, String> STAGE_LABELS = Map.of(
            "ACCEPTANCE", "异常接收",
            "CONFIRMATION", "异常确认",
            "RESPONSIBILITY", "责任划分",
            "IMPROVEMENT", "改善措施",
            "ARCHIVE_REVIEW", "归档审核");

    private final NamedParameterJdbcTemplate jdbc;
    private final QualityAccess access;

    public QualityTimingService(NamedParameterJdbcTemplate jdbc, QualityAccess access) {
        this.jdbc = jdbc;
        this.access = access;
    }

    public static String stageLabel(String stage) {
        return STAGE_LABELS.getOrDefault(stage, stage);
    }

    /**
     * Calculates the deadline for a given stage and ticket kind from {@code startedAt}.
     * Workday stages skip Sunday only and preserve the time-of-day in Asia/Shanghai.
     */
    public static Instant calculateDueAt(String stage, String kind, Instant startedAt) {
        boolean complaint = "COMPLAINT".equals(kind);
        return switch (stage) {
            case "ACCEPTANCE" -> startedAt.plus(complaint ? Duration.ofHours(2) : Duration.ofMinutes(30));
            case "CONFIRMATION", "RESPONSIBILITY" ->
                    startedAt.plus(complaint ? Duration.ofHours(4) : Duration.ofHours(2));
            case "IMPROVEMENT" -> addWorkdaysSkippingSunday(startedAt.atZone(ZONE), 6).toInstant();
            case "ARCHIVE_REVIEW" -> addWorkdaysSkippingSunday(startedAt.atZone(ZONE), 12).toInstant();
            default -> throw new IllegalArgumentException("Unknown timing stage: " + stage);
        };
    }

    public static ZonedDateTime addWorkdaysSkippingSunday(ZonedDateTime start, int workdays) {
        ZonedDateTime current = start;
        int added = 0;
        while (added < workdays) {
            current = current.plusDays(1);
            if (current.getDayOfWeek() != DayOfWeek.SUNDAY) {
                added++;
            }
        }
        return current;
    }

    public void startStage(long ticketId, String stage, String kind, Instant startedAt) {
        if (!STAGE_LABELS.containsKey(stage)) return;
        Instant dueAt = calculateDueAt(stage, kind, startedAt);
        var params = new HashMap<String, Object>();
        params.put("ticketId", ticketId);
        params.put("stage", stage);
        params.put("startedAt", Timestamp.from(startedAt));
        params.put("dueAt", Timestamp.from(dueAt));
        jdbc.update("""
                INSERT INTO quality_stage_timing(ticket_id, stage, started_at, due_at)
                VALUES (:ticketId, :stage, :startedAt, :dueAt)
                ON CONFLICT (ticket_id, stage) DO UPDATE
                SET completed_at = NULL, paused_at = NULL
                """, params);
    }

    public void completeStage(long ticketId, String stage, Instant completedAt) {
        if (!STAGE_LABELS.containsKey(stage)) return;
        jdbc.update("""
                UPDATE quality_stage_timing
                SET completed_at = :completedAt, paused_at = NULL
                WHERE ticket_id = :ticketId AND stage = :stage
                """, Map.of("ticketId", ticketId, "stage", stage, "completedAt", Timestamp.from(completedAt)));
    }

    public void pauseStage(long ticketId, String stage, Instant pausedAt) {
        if (!STAGE_LABELS.containsKey(stage)) return;
        jdbc.update("""
                UPDATE quality_stage_timing
                SET paused_at = :pausedAt
                WHERE ticket_id = :ticketId AND stage = :stage AND completed_at IS NULL
                """, Map.of("ticketId", ticketId, "stage", stage, "pausedAt", Timestamp.from(pausedAt)));
    }

    public void resumeStage(long ticketId, String stage) {
        if (!STAGE_LABELS.containsKey(stage)) return;
        jdbc.update("""
                UPDATE quality_stage_timing
                SET paused_at = NULL
                WHERE ticket_id = :ticketId AND stage = :stage AND completed_at IS NULL
                """, Map.of("ticketId", ticketId, "stage", stage));
    }

    public List<Map<String, Object>> ticketTimings(long ticketId, Instant now) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT stage, started_at, due_at, completed_at, paused_at
                FROM quality_stage_timing
                WHERE ticket_id = :ticketId
                ORDER BY started_at, id
                """, Map.of("ticketId", ticketId));
        List<Map<String, Object>> result = new ArrayList<>(rows.size());
        for (var row : rows) {
            String stage = (String) row.get("stage");
            Instant startedAt = toInstant(row.get("started_at"));
            Instant dueAt = toInstant(row.get("due_at"));
            Instant completedAt = toInstant(row.get("completed_at"));
            Instant pausedAt = toInstant(row.get("paused_at"));
            Instant effectiveEnd = completedAt != null ? completedAt : (pausedAt != null ? pausedAt : now);
            boolean overdue = effectiveEnd.isAfter(dueAt);
            long diffMinutes = Duration.between(dueAt, effectiveEnd).toMinutes();
            long overdueMinutes = overdue ? Math.max(1L, diffMinutes) : 0L;
            long remainingMinutes = (completedAt == null && !overdue)
                    ? Math.max(0L, Duration.between(effectiveEnd, dueAt).toMinutes())
                    : 0L;
            var item = new LinkedHashMap<String, Object>();
            item.put("stage", stage);
            item.put("label", stageLabel(stage));
            item.put("startedAt", startedAt);
            item.put("dueAt", dueAt);
            item.put("completedAt", completedAt);
            item.put("pausedAt", pausedAt);
            item.put("overdue", overdue);
            item.put("overdueMinutes", overdueMinutes);
            item.put("remainingMinutes", remainingMinutes);
            result.add(item);
        }
        return result;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> monitor(Actor actor, String range, LocalDate from, LocalDate to,
                                       String stage, String kind, Long assigneeId, int page, int size) {
        actor.require("quality.read");
        LocalDate today = LocalDate.now(ZONE);
        LocalDate startDate;
        LocalDate endDate;
        String normalizedRange = range == null || range.isBlank() ? "month" : range.strip().toLowerCase();
        switch (normalizedRange) {
            case "week" -> {
                startDate = today.with(DayOfWeek.MONDAY);
                endDate = today;
            }
            case "last_month" -> {
                LocalDate firstOfLast = today.minusMonths(1).withDayOfMonth(1);
                startDate = firstOfLast;
                endDate = firstOfLast.withDayOfMonth(firstOfLast.lengthOfMonth());
            }
            case "custom" -> {
                if (from == null || to == null) throw HttpError.bad("自定义范围请选择开始和结束日期");
                if (to.isBefore(from)) throw HttpError.bad("结束日期不能早于开始日期");
                startDate = from;
                endDate = to;
            }
            default -> {
                startDate = today.withDayOfMonth(1);
                endDate = today;
            }
        }

        Map<String, Object> params = new HashMap<>();
        String scope = access.predicate(actor, "q", params);
        params.put("start", Timestamp.from(startDate.atStartOfDay(ZONE).toInstant()));
        params.put("end", Timestamp.from(endDate.plusDays(1).atStartOfDay(ZONE).toInstant()));
        StringBuilder where = new StringBuilder(" WHERE ").append(scope)
                .append(" AND q.created_at >= :start AND q.created_at < :end");
        if (stage != null && !stage.isBlank()) {
            where.append(" AND t.stage = :stage");
            params.put("stage", stage.strip());
        }
        if (kind != null && !kind.isBlank()) {
            where.append(" AND q.kind = :kind");
            params.put("kind", kind.strip());
        }
        if (assigneeId != null) {
            where.append(" AND q.assignee_id = :assigneeId");
            params.put("assigneeId", assigneeId);
        }

        String overdueExpr = "COALESCE(t.completed_at, t.paused_at, CURRENT_TIMESTAMP) > t.due_at";
        Map<String, Object> summary = jdbc.queryForMap("""
                SELECT
                  count(DISTINCT q.id) FILTER (WHERE q.status = 'CLOSED') AS total_closed,
                  count(DISTINCT q.id) FILTER (WHERE q.status = 'CLOSED' AND %s) AS overdue_closed_tickets,
                  count(DISTINCT q.id) FILTER (WHERE %s) AS deduplicated_overdue_tickets
                FROM quality_stage_timing t
                JOIN quality_ticket q ON q.id = t.ticket_id
                """.formatted(overdueExpr, overdueExpr) + where, params);

        long totalClosed = ((Number) summary.get("total_closed")).longValue();
        long overdueClosedTickets = ((Number) summary.get("overdue_closed_tickets")).longValue();
        long deduplicatedOverdue = ((Number) summary.get("deduplicated_overdue_tickets")).longValue();
        BigDecimal closedOverdueRate = totalClosed == 0
                ? BigDecimal.ZERO
                : BigDecimal.valueOf(overdueClosedTickets * 100.0 / totalClosed).setScale(2, RoundingMode.HALF_UP);

        List<Map<String, Object>> stageRows = jdbc.queryForList("""
                SELECT t.stage,
                  count(*) FILTER (WHERE %s) AS all_overdue,
                  count(*) FILTER (WHERE q.status = 'CLOSED' AND %s) AS closed_overdue
                FROM quality_stage_timing t
                JOIN quality_ticket q ON q.id = t.ticket_id
                """.formatted(overdueExpr, overdueExpr) + where + " GROUP BY t.stage", params);
        Map<String, Map<String, Object>> stageMap = new LinkedHashMap<>();
        for (String s : STAGES) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("stage", s);
            entry.put("label", stageLabel(s));
            entry.put("allOverdue", 0L);
            entry.put("closedOverdue", 0L);
            stageMap.put(s, entry);
        }
        for (var row : stageRows) {
            String s = (String) row.get("stage");
            if (stageMap.containsKey(s)) {
                stageMap.get(s).put("allOverdue", ((Number) row.get("all_overdue")).longValue());
                stageMap.get(s).put("closedOverdue", ((Number) row.get("closed_overdue")).longValue());
            }
        }

        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        int offset = (safePage - 1) * safeSize;
        params.put("limit", safeSize);
        params.put("offset", offset);

        List<Map<String, Object>> openItems = queryMonitorItems(where + " AND q.status <> 'CLOSED' AND " + overdueExpr, params);
        List<Map<String, Object>> closedItems = queryMonitorItems(where + " AND q.status = 'CLOSED' AND " + overdueExpr, params);

        return Map.of(
                "from", startDate,
                "to", endDate,
                "closedOverdueRate", closedOverdueRate,
                "deduplicatedOverdueTickets", deduplicatedOverdue,
                "stageOverdueCounts", new ArrayList<>(stageMap.values()),
                "overdueOpenItems", openItems,
                "overdueClosedItems", closedItems);
    }

    private List<Map<String, Object>> queryMonitorItems(String whereClause, Map<String, Object> params) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT q.id AS ticket_id, q.number, q.title, q.kind, q.status,
                  u.display_name AS assignee_name, t.stage, t.started_at, t.due_at, t.completed_at, t.paused_at,
                  GREATEST(1, FLOOR(EXTRACT(EPOCH FROM (COALESCE(t.completed_at, t.paused_at, CURRENT_TIMESTAMP) - t.due_at)) / 60))::bigint AS overdue_minutes
                FROM quality_stage_timing t
                JOIN quality_ticket q ON q.id = t.ticket_id
                JOIN app_user u ON u.id = q.assignee_id
                """ + whereClause + " ORDER BY overdue_minutes DESC, q.id DESC LIMIT :limit OFFSET :offset", params);
        for (var row : rows) {
            row.put("stageLabel", stageLabel((String) row.get("stage")));
        }
        return rows;
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Timestamp ts) return ts.toInstant();
        if (value instanceof Instant inst) return inst;
        return null;
    }
}
