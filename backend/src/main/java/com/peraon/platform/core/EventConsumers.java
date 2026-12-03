package com.peraon.platform.core;

import com.peraon.platform.quality.ExportJobService;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class EventConsumers {
    private static final Logger log = LoggerFactory.getLogger(EventConsumers.class);

    private final NotificationService notifications;
    private final ExportJobService exportJobs;
    private final NamedParameterJdbcTemplate jdbc;

    public EventConsumers(NotificationService notifications, ExportJobService exportJobs,
                          NamedParameterJdbcTemplate jdbc) {
        this.notifications = notifications;
        this.exportJobs = exportJobs;
        this.jdbc = jdbc;
    }

    @RabbitListener(queues = RabbitConfig.QUEUE_QUALITY_NOTIFY)
    public void onQualityEvent(Map<String, Object> event) {
        if (event == null) {
            return;
        }
        log.info("Quality event received: event={}, ticketId={}, action={}, actor={}",
                event.get("event"), event.get("ticketId"), event.get("action"), event.get("actor"));

        Long ticketId = event.get("ticketId") instanceof Number n ? n.longValue() : null;
        if (ticketId == null) {
            return;
        }
        String action = event.get("action") == null ? "" : String.valueOf(event.get("action"));
        String actorName = event.get("actor") == null ? "系统" : String.valueOf(event.get("actor"));

        try {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT id, number, title, reporter_id, assignee_id
                    FROM quality_ticket WHERE id = :id
                    """, Map.of("id", ticketId));
            if (rows.isEmpty()) return;
            Map<String, Object> t = rows.getFirst();
            String number = String.valueOf(t.get("number"));
            String title = String.valueOf(t.get("title"));
            Long reporterId = t.get("reporter_id") instanceof Number n ? n.longValue() : null;
            Long assigneeId = t.get("assignee_id") instanceof Number n ? n.longValue() : null;
            String link = "/app/quality/" + ticketId;

            switch (action) {
                case "CREATE" -> notifications.send(assigneeId, "QUALITY",
                        "新异常单待接单：" + number,
                        actorName + " 提交了异常单「" + title + "」，请及时接单确认。",
                        link, "quality_ticket", ticketId);
                case "REQUEST_SUPPLEMENT", "REQUIRE_SUPPLEMENT" -> notifications.send(reporterId, "QUALITY",
                        "异常单退回待补充：" + number,
                        actorName + " 将异常单「" + title + "」退回补充资料，请修改后重新提交。",
                        link, "quality_ticket", ticketId);
                case "RESUBMIT" -> notifications.send(assigneeId, "QUALITY",
                        "异常单已重新提交：" + number,
                        actorName + " 补充了异常单「" + title + "」的资料，请继续处理。",
                        link, "quality_ticket", ticketId);
                case "REASSIGN", "TRANSFER" -> notifications.send(assigneeId, "QUALITY",
                        "异常单已改派给您：" + number,
                        actorName + " 将异常单「" + title + "」改派给您处理。",
                        link, "quality_ticket", ticketId);
                case "CLOSE" -> notifications.send(reporterId, "QUALITY",
                        "异常单已结案：" + number,
                        actorName + " 已将异常单「" + title + "」归档结案。",
                        link, "quality_ticket", ticketId);
                default -> { }
            }
        } catch (Exception e) {
            log.warn("Failed to process quality notification for ticket {}: {}", ticketId, e.getMessage());
        }
    }

    @RabbitListener(queues = RabbitConfig.QUEUE_QUALITY_EXPORT)
    public void onQualityExport(Map<String, Object> event) {
        if (event == null || !(event.get("jobId") instanceof Number n)) {
            return;
        }
        long jobId = n.longValue();
        log.info("Quality export job received: jobId={}", jobId);
        exportJobs.processJob(jobId);
    }

    @RabbitListener(queues = RabbitConfig.QUEUE_KB_INDEX)
    public void onKbIndexEvent(Map<String, Object> event) {
        if (event == null) {
            return;
        }
        log.info("Knowledge base index event received: event={}, collectionId={}, actor={}",
                event.get("event"), event.get("collectionId"), event.get("actor"));
    }
}
