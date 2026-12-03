package com.peraon.platform.quality;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.core.NotificationService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class QualityReminderService {
    private static final Logger LOG = LoggerFactory.getLogger(QualityReminderService.class);

    private final NamedParameterJdbcTemplate jdbc;
    private final QualityAccess access;
    private final NotificationService notifications;
    private final Audit audit;

    public QualityReminderService(NamedParameterJdbcTemplate jdbc, QualityAccess access,
                                  NotificationService notifications, Audit audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.notifications = notifications;
        this.audit = audit;
    }

    /**
     * 改善阶段手动催办：仅向尚未通过效果复核（status <> 'VERIFIED'）的措施负责人发送站内通知。
     */
    public Map<String, Object> notifyImprovement(Actor actor, long ticketId) {
        actor.require("quality.process");
        access.requireView(actor, ticketId);

        List<Map<String, Object>> tickets = jdbc.queryForList("""
                SELECT id, number, title, status, assignee_id
                FROM quality_ticket WHERE id = :id
                """, Map.of("id", ticketId));
        if (tickets.isEmpty()) throw HttpError.notFound();
        Map<String, Object> ticket = tickets.getFirst();
        String status = String.valueOf(ticket.get("status"));
        if ("CLOSED".equals(status)) {
            throw HttpError.conflict("已结案工单无需发送提醒");
        }
        Long assigneeId = ticket.get("assignee_id") instanceof Number n ? n.longValue() : null;
        if (!Long.valueOf(actor.id()).equals(assigneeId) && !"ALL".equals(actor.scope())) {
            throw HttpError.forbidden();
        }

        List<Map<String, Object>> pendingMeasures = jdbc.queryForList("""
                SELECT m.id, m.responsible_id, m.description, m.due_date, m.status, u.display_name
                FROM quality_measure m
                JOIN app_user u ON u.id = m.responsible_id
                WHERE m.ticket_id = :id AND m.status <> 'VERIFIED'
                ORDER BY m.id
                """, Map.of("id", ticketId));

        if (pendingMeasures.isEmpty()) {
            return Map.of("notifiedCount", 0, "recipients", List.of(), "message", "当前没有待确认的改善措施");
        }

        String number = String.valueOf(ticket.get("number"));
        String title = String.valueOf(ticket.get("title"));
        String link = "/app/quality/" + ticketId;

        Map<Long, List<String>> byUser = new LinkedHashMap<>();
        Map<Long, String> userNames = new LinkedHashMap<>();
        for (Map<String, Object> m : pendingMeasures) {
            Long uid = ((Number) m.get("responsible_id")).longValue();
            byUser.computeIfAbsent(uid, k -> new ArrayList<>())
                    .add(String.valueOf(m.get("description")) + "（期限：" + m.get("due_date") + "）");
            userNames.put(uid, String.valueOf(m.get("display_name")));
        }

        for (var entry : byUser.entrySet()) {
            String body = "异常单 " + number + "（" + title + "）有 " + entry.getValue().size()
                    + " 条待完成/待复核改善措施：" + String.join("；", entry.getValue());
            notifications.send(
                    entry.getKey(),
                    "REMINDER",
                    "改善措施催办：" + number,
                    body,
                    link,
                    "quality_ticket",
                    ticketId
            );
        }

        jdbc.update("""
                INSERT INTO quality_event(ticket_id, actor_id, action, note)
                VALUES (:id, :actor, 'NOTIFY_IMPROVEMENT', :note)
                """, Map.of(
                "id", ticketId,
                "actor", actor.id(),
                "note", "向未确认改善措施负责人发送站内催办：" + String.join("、", userNames.values())
        ));
        audit.log(actor, "QUALITY_NOTIFY_IMPROVEMENT", "quality_ticket", Long.toString(ticketId));

        return Map.of(
                "notifiedCount", byUser.size(),
                "recipients", new ArrayList<>(userNames.values()),
                "message", "已向 " + byUser.size() + " 位负责人发送站内提醒"
        );
    }

    /**
     * 每日北京时间 09:00 自动检查：
     * 1) 未结案且当前阶段已超期的工单 → 通知品质接收人
     * 2) 未结案且处于/早于改善阶段、存在逾期未确认改善措施的工单 → 通知品质接收人与措施负责人
     */
    @Scheduled(cron = "0 0 9 * * *", zone = "Asia/Shanghai")
    public void scheduledDailyOverdueReminder() {
        Map<String, Object> summary = runOverdueScan();
        LOG.info("Daily 09:00 overdue reminder completed: {}", summary);
    }

    public Map<String, Object> runOverdueScan() {
        int stageNotified = 0;
        int measureNotified = 0;

        // 1. 阶段超期工单
        List<Map<String, Object>> overdueStages = jdbc.queryForList("""
                SELECT q.id, q.number, q.title, q.assignee_id, st.stage, st.due_at
                FROM quality_ticket q
                JOIN quality_stage_timing st ON st.ticket_id = q.id AND st.completed_at IS NULL
                WHERE q.status NOT IN ('CLOSED', 'DRAFT')
                  AND st.due_at < NOW()
                ORDER BY st.due_at ASC
                """, Map.of());

        for (Map<String, Object> row : overdueStages) {
            Long ticketId = ((Number) row.get("id")).longValue();
            Long assigneeId = row.get("assignee_id") instanceof Number n ? n.longValue() : null;
            String number = String.valueOf(row.get("number"));
            String title = String.valueOf(row.get("title"));
            String stage = String.valueOf(row.get("stage"));
            notifications.send(
                    assigneeId,
                    "REMINDER",
                    "阶段时效超期提醒：" + number,
                    "异常单 " + number + "（" + title + "）在阶段 [" + stage + "] 已超过规定时效，请尽快推进处理。",
                    "/app/quality/" + ticketId,
                    "quality_ticket",
                    ticketId
            );
            stageNotified++;
        }

        // 2. 逾期未确认的改善措施
        LocalDate today = LocalDate.now(QualityService.ZONE);
        List<Map<String, Object>> overdueMeasures = jdbc.queryForList("""
                SELECT m.id, m.ticket_id, m.responsible_id, m.description, m.due_date,
                       q.number, q.title, q.assignee_id
                FROM quality_measure m
                JOIN quality_ticket q ON q.id = m.ticket_id
                WHERE q.status IN ('WAITING_ACCEPTANCE', 'SUPPLEMENT', 'CONFIRMATION', 'RESPONSIBILITY', 'IMPROVEMENT')
                  AND m.status <> 'VERIFIED'
                  AND m.due_date < :today
                ORDER BY m.due_date ASC
                """, Map.of("today", today));

        Set<String> notifiedAssigneeTicket = new LinkedHashSet<>();
        for (Map<String, Object> m : overdueMeasures) {
            Long ticketId = ((Number) m.get("ticket_id")).longValue();
            Long responsibleId = ((Number) m.get("responsible_id")).longValue();
            Long assigneeId = m.get("assignee_id") instanceof Number n ? n.longValue() : null;
            String number = String.valueOf(m.get("number"));
            String title = String.valueOf(m.get("title"));
            String desc = String.valueOf(m.get("description"));
            String dueDate = String.valueOf(m.get("due_date"));
            String link = "/app/quality/" + ticketId;

            notifications.send(
                    responsibleId,
                    "REMINDER",
                    "改善措施逾期提醒：" + number,
                    "您负责的改善措施「" + desc + "」（期限 " + dueDate + "）已逾期且未完成效果确认，请及时处理。",
                    link,
                    "quality_ticket",
                    ticketId
            );
            measureNotified++;

            if (assigneeId != null && !assigneeId.equals(responsibleId)
                    && notifiedAssigneeTicket.add(assigneeId + ":" + ticketId)) {
                notifications.send(
                        assigneeId,
                        "REMINDER",
                        "工单存在逾期改善措施：" + number,
                        "异常单 " + number + "（" + title + "）存在逾期未填写效果确认的改善措施，请跟进督办。",
                        link,
                        "quality_ticket",
                        ticketId
                );
            }
        }

        return Map.of(
                "overdueStageCount", stageNotified,
                "overdueMeasureCount", measureNotified,
                "scannedAt", today.toString()
        );
    }
}
