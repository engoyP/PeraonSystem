package com.peraon.platform.quality;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.EventPublisher;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.core.NotificationService;
import com.peraon.platform.core.RabbitConfig;
import com.peraon.platform.documents.PrivateFiles;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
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
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.Drawing;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class ExportJobService {
    private static final Logger LOG = LoggerFactory.getLogger(ExportJobService.class);
    private static final int MAX_TICKETS = 50;
    private static final int MAX_IMAGES = 100;
    private static final ExecutorService FALLBACK_POOL = Executors.newVirtualThreadPerTaskExecutor();
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(QualityService.ZONE);

    private final NamedParameterJdbcTemplate jdbc;
    private final QualityAccess access;
    private final PrivateFiles privateFiles;
    private final EventPublisher events;
    private final NotificationService notifications;
    private final Audit audit;
    private final ObjectMapper json;
    private final Path exportDir;

    public ExportJobService(NamedParameterJdbcTemplate jdbc, QualityAccess access, PrivateFiles privateFiles,
                            EventPublisher events, NotificationService notifications, Audit audit, ObjectMapper json,
                            @Value("${platform.files}") String filesRoot) throws IOException {
        this.jdbc = jdbc;
        this.access = access;
        this.privateFiles = privateFiles;
        this.events = events;
        this.notifications = notifications;
        this.audit = audit;
        this.json = json;
        this.exportDir = Files.createDirectories(Path.of(filesRoot, "exports").toAbsolutePath().normalize());
    }

    public record BatchExportRequest(String kind, String status, String search, LocalDate from, LocalDate to,
                                     String category, String product, List<Long> ticketIds) {}

    public Map<String, Object> submitBatchExport(Actor actor, BatchExportRequest req) {
        actor.require("quality.export");
        BatchExportRequest safe = req == null ? new BatchExportRequest(null, null, null, null, null, null, null, null) : req;

        String paramsJson;
        try {
            paramsJson = json.writeValueAsString(safe);
        } catch (Exception e) {
            paramsJson = "{}";
        }
        String dedupeKey = Integer.toHexString(paramsJson.hashCode());

        // 任务去重：若当前用户已有相同条件且正在排队/执行中的任务，直接复用
        List<Map<String, Object>> existing = jdbc.queryForList("""
                SELECT id, job_type, status, ticket_count, image_count, filename, error_message, created_at, finished_at
                FROM export_job
                WHERE requested_by = :uid AND dedupe_key = :key AND status IN ('PENDING', 'RUNNING')
                ORDER BY id DESC LIMIT 1
                """, Map.of("uid", actor.id(), "key", dedupeKey));
        if (!existing.isEmpty()) {
            Map<String, Object> row = new LinkedHashMap<>(existing.getFirst());
            row.put("reused", true);
            return row;
        }

        // 预先查出当前用户有权访问且符合条件的工单 ID（上限 50 条），避免后台任务脱离权限上下文
        List<Long> matchedIds = resolveMatchedTicketIds(actor, safe);
        if (matchedIds.isEmpty()) {
            throw HttpError.bad("当前筛选条件下没有可导出的异常单");
        }

        Map<String, Object> storedPayload = new LinkedHashMap<>();
        storedPayload.put("ticketIds", matchedIds);
        storedPayload.put("filters", safe);
        String storedJson;
        try {
            storedJson = json.writeValueAsString(storedPayload);
        } catch (Exception e) {
            storedJson = "{}";
        }

        Long jobId = jdbc.queryForObject("""
                INSERT INTO export_job(job_type, dedupe_key, status, requested_by, params_json, ticket_count)
                VALUES ('QUALITY_BATCH_XLSX', :key, 'PENDING', :uid, :params, :cnt)
                RETURNING id
                """, new MapSqlParameterSource()
                .addValue("key", dedupeKey)
                .addValue("uid", actor.id())
                .addValue("params", storedJson)
                .addValue("cnt", matchedIds.size()), Long.class);

        audit.log(actor, "QUALITY_BATCH_EXPORT", "export_job", String.valueOf(jobId));

        boolean published = events.publish(RabbitConfig.ROUTING_QUALITY_EXPORT, Map.of("jobId", jobId));
        if (!published) {
            // 若 RabbitMQ 不可用，降级为本地虚拟线程异步执行
            long id = jobId;
            FALLBACK_POOL.submit(() -> processJob(id));
        }

        return getJobRow(actor, jobId);
    }

    public List<Map<String, Object>> listJobs(Actor actor) {
        actor.require("quality.export");
        return jdbc.queryForList("""
                SELECT id, job_type, status, ticket_count, image_count, filename, error_message,
                       created_at, started_at, finished_at, expires_at
                FROM export_job
                WHERE requested_by = :uid
                ORDER BY id DESC
                LIMIT 20
                """, Map.of("uid", actor.id()));
    }

    public ResponseEntity<Resource> download(Actor actor, long jobId) {
        actor.require("quality.export");
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id, requested_by, status, filename, file_path
                FROM export_job WHERE id = :id
                """, Map.of("id", jobId));
        if (rows.isEmpty()) throw HttpError.notFound();
        Map<String, Object> job = rows.getFirst();
        Long ownerId = ((Number) job.get("requested_by")).longValue();
        if (!ownerId.equals(actor.id()) && !actor.has("admin.enter")) {
            throw HttpError.forbidden();
        }
        if (!"DONE".equals(job.get("status")) || job.get("file_path") == null) {
            throw HttpError.conflict("导出文件尚未就绪或已过期");
        }
        Path filePath = Path.of(String.valueOf(job.get("file_path"))).normalize();
        if (!filePath.startsWith(exportDir) || !Files.exists(filePath)) {
            throw HttpError.notFound();
        }
        String filename = String.valueOf(job.get("filename"));
        Resource resource = new FileSystemResource(filePath);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(resource);
    }

    /**
     * 后台消费队列执行导出（可由 RabbitMQ Consumer 或启动恢复逻辑调用）
     */
    public void processJob(long jobId) {
        int claimed = jdbc.update("""
                UPDATE export_job
                SET status = 'RUNNING', started_at = CURRENT_TIMESTAMP, error_message = NULL
                WHERE id = :id AND status = 'PENDING'
                """, Map.of("id", jobId));
        if (claimed == 0) {
            return;
        }

        Long requestedBy = null;
        try {
            Map<String, Object> job = jdbc.queryForMap(
                    "SELECT id, requested_by, params_json FROM export_job WHERE id = :id",
                    Map.of("id", jobId));
            requestedBy = ((Number) job.get("requested_by")).longValue();
            String paramsJson = String.valueOf(job.get("params_json"));
            var node = json.readTree(paramsJson);
            List<Long> ticketIds = new ArrayList<>();
            if (node.has("ticketIds") && node.get("ticketIds").isArray()) {
                for (var n : node.get("ticketIds")) {
                    ticketIds.add(n.asLong());
                }
            }
            if (ticketIds.isEmpty()) {
                throw new IllegalStateException("导出工单列表为空");
            }

            List<Map<String, Object>> tickets = jdbc.queryForList("""
                    SELECT q.id, q.number, q.kind, q.status, q.product_code, q.title, q.customer,
                           q.occurred_on, q.description, q.containment, q.root_cause, q.closed_at,
                           r.display_name AS reporter_name, a.display_name AS assignee_name
                    FROM quality_ticket q
                    JOIN app_user r ON r.id = q.reporter_id
                    JOIN app_user a ON a.id = q.assignee_id
                    WHERE q.id IN (:ids)
                    ORDER BY q.id DESC
                    """, Map.of("ids", ticketIds));

            List<Map<String, Object>> attachments = jdbc.queryForList("""
                    SELECT tf.ticket_id, q.number, f.storage_key, f.filename, f.content_type
                    FROM quality_ticket_file tf
                    JOIN quality_ticket q ON q.id = tf.ticket_id
                    JOIN private_file f ON f.id = tf.file_id
                    WHERE tf.ticket_id IN (:ids)
                    ORDER BY tf.ticket_id DESC, f.id ASC
                    """, Map.of("ids", ticketIds));

            int embeddedImages = 0;
            String filename = "peraon-quality-export-" + TS_FMT.format(Instant.now()) + "-job" + jobId + ".xlsx";
            Path targetPath = exportDir.resolve(filename);

            try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                CellStyle headerStyle = wb.createCellStyle();
                Font bold = wb.createFont();
                bold.setBold(true);
                headerStyle.setFont(bold);

                CellStyle wrapStyle = wb.createCellStyle();
                wrapStyle.setWrapText(true);

                // Sheet 1: 异常工单总表
                Sheet sheet1 = wb.createSheet("异常工单总表");
                String[] headers = {"工单编号", "类型", "状态", "产品编码", "标题", "客户", "发生日期",
                        "异常描述", "临时围堵", "原因分析", "提报人", "处理人", "结案时间"};
                Row hRow = sheet1.createRow(0);
                for (int i = 0; i < headers.length; i++) {
                    var c = hRow.createCell(i);
                    c.setCellValue(headers[i]);
                    c.setCellStyle(headerStyle);
                }
                int rIdx = 1;
                for (Map<String, Object> t : tickets) {
                    Row row = sheet1.createRow(rIdx++);
                    setCell(row, 0, t.get("number"), wrapStyle);
                    setCell(row, 1, "COMPLAINT".equals(t.get("kind")) ? "客诉" : "内部异常", wrapStyle);
                    setCell(row, 2, t.get("status"), wrapStyle);
                    setCell(row, 3, t.get("product_code"), wrapStyle);
                    setCell(row, 4, t.get("title"), wrapStyle);
                    setCell(row, 5, t.get("customer"), wrapStyle);
                    setCell(row, 6, t.get("occurred_on"), wrapStyle);
                    setCell(row, 7, t.get("description"), wrapStyle);
                    setCell(row, 8, t.get("containment"), wrapStyle);
                    setCell(row, 9, t.get("root_cause"), wrapStyle);
                    setCell(row, 10, t.get("reporter_name"), wrapStyle);
                    setCell(row, 11, t.get("assignee_name"), wrapStyle);
                    setCell(row, 12, t.get("closed_at"), wrapStyle);
                }
                int[] widths = {18, 10, 16, 16, 26, 16, 14, 34, 28, 28, 12, 12, 20};
                for (int i = 0; i < widths.length; i++) {
                    sheet1.setColumnWidth(i, widths[i] * 256);
                }

                // Sheet 2: 工单图片附件（上限 100 张）
                Sheet sheet2 = wb.createSheet("工单图片附件");
                Row imgHeader = sheet2.createRow(0);
                String[] imgHeaders = {"工单编号", "文件名", "图片预览 / 说明"};
                for (int i = 0; i < imgHeaders.length; i++) {
                    var c = imgHeader.createCell(i);
                    c.setCellValue(imgHeaders[i]);
                    c.setCellStyle(headerStyle);
                }
                sheet2.setColumnWidth(0, 20 * 256);
                sheet2.setColumnWidth(1, 30 * 256);
                sheet2.setColumnWidth(2, 42 * 256);

                CreationHelper helper = wb.getCreationHelper();
                Drawing<?> drawing = sheet2.createDrawingPatriarch();
                int imgRowIdx = 1;

                for (Map<String, Object> att : attachments) {
                    String fname = String.valueOf(att.get("filename"));
                    String ctype = att.get("content_type") == null ? "" : String.valueOf(att.get("content_type")).toLowerCase(Locale.ROOT);
                    Integer poiType = detectPictureType(fname, ctype);
                    Row row = sheet2.createRow(imgRowIdx);
                    setCell(row, 0, att.get("number"), wrapStyle);
                    setCell(row, 1, fname, wrapStyle);

                    if (poiType == null) {
                        setCell(row, 2, "非 JPG/PNG 图片附件，跳过嵌图", wrapStyle);
                        imgRowIdx++;
                        continue;
                    }
                    if (embeddedImages >= MAX_IMAGES) {
                        setCell(row, 2, "已达单次导出 " + MAX_IMAGES + " 张图片上限", wrapStyle);
                        imgRowIdx++;
                        continue;
                    }

                    UUID storageKey = att.get("storage_key") instanceof UUID u
                            ? u : UUID.fromString(String.valueOf(att.get("storage_key")));
                    Path diskFile = privateFiles.path(storageKey);
                    if (Files.exists(diskFile) && Files.size(diskFile) <= 10L * 1024 * 1024) {
                        byte[] imgBytes = Files.readAllBytes(diskFile);
                        int picIdx = wb.addPicture(imgBytes, poiType);
                        row.setHeightInPoints(110f);
                        ClientAnchor anchor = helper.createClientAnchor();
                        anchor.setCol1(2);
                        anchor.setRow1(imgRowIdx);
                        anchor.setCol2(3);
                        anchor.setRow2(imgRowIdx + 1);
                        drawing.createPicture(anchor, picIdx);
                        embeddedImages++;
                    } else {
                        setCell(row, 2, "文件不存在或超过 10MB", wrapStyle);
                    }
                    imgRowIdx++;
                }

                wb.write(out);
                Files.write(targetPath, out.toByteArray());
            }

            OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC).plusHours(24);
            jdbc.update("""
                    UPDATE export_job
                    SET status = 'DONE', ticket_count = :tc, image_count = :ic,
                        filename = :fn, file_path = :fp, finished_at = CURRENT_TIMESTAMP, expires_at = :exp
                    WHERE id = :id
                    """, new MapSqlParameterSource()
                    .addValue("id", jobId)
                    .addValue("tc", tickets.size())
                    .addValue("ic", embeddedImages)
                    .addValue("fn", filename)
                    .addValue("fp", targetPath.toString())
                    .addValue("exp", expiresAt));

            notifications.send(
                    requestedBy,
                    "EXPORT",
                    "Excel 图文导出已完成",
                    "导出任务 #" + jobId + " 已完成（共 " + tickets.size() + " 张工单、" + embeddedImages
                            + " 张图片），请在 24 小时内前往异常反馈页下载。",
                    "/app/quality",
                    "export_job",
                    jobId
            );
        } catch (Exception e) {
            LOG.warn("Export job {} failed: {}", jobId, e.getMessage());
            jdbc.update("""
                    UPDATE export_job
                    SET status = 'FAILED', error_message = :err, finished_at = CURRENT_TIMESTAMP
                    WHERE id = :id
                    """, Map.of("id", jobId, "err", e.getMessage() == null ? "导出失败" : e.getMessage()));
            if (requestedBy != null) {
                notifications.send(
                        requestedBy,
                        "EXPORT",
                        "Excel 导出任务失败",
                        "导出任务 #" + jobId + " 执行失败：" + (e.getMessage() == null ? "未知错误" : e.getMessage()),
                        "/app/quality",
                        "export_job",
                        jobId
                );
            }
        }
    }

    /**
     * 服务启动恢复：把上次意外中断卡在 RUNNING 的任务重置为 PENDING 并重新投递。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterruptedJobs() {
        try {
            jdbc.update("UPDATE export_job SET status = 'PENDING' WHERE status = 'RUNNING'", Map.of());
            List<Long> pending = jdbc.queryForList(
                    "SELECT id FROM export_job WHERE status = 'PENDING' ORDER BY id ASC LIMIT 20",
                    Map.of(), Long.class);
            for (Long id : pending) {
                boolean sent = events.publish(RabbitConfig.ROUTING_QUALITY_EXPORT, Map.of("jobId", id));
                if (!sent) {
                    FALLBACK_POOL.submit(() -> processJob(id));
                }
            }
            if (!pending.isEmpty()) {
                LOG.info("Recovered {} pending export jobs on startup", pending.size());
            }
        } catch (Exception e) {
            LOG.warn("Export job startup recovery skipped: {}", e.getMessage());
        }
    }

    /**
     * 每小时清理一次已超过 24 小时的过期导出文件。
     */
    @Scheduled(fixedDelay = 3600_000L)
    public void cleanupExpiredExports() {
        try {
            List<Map<String, Object>> expired = jdbc.queryForList("""
                    SELECT id, file_path FROM export_job
                    WHERE expires_at IS NOT NULL AND expires_at < NOW() AND file_path IS NOT NULL
                    """, Map.of());
            for (Map<String, Object> row : expired) {
                Path p = Path.of(String.valueOf(row.get("file_path"))).normalize();
                if (p.startsWith(exportDir)) {
                    Files.deleteIfExists(p);
                }
                jdbc.update("UPDATE export_job SET file_path = NULL WHERE id = :id",
                        Map.of("id", ((Number) row.get("id")).longValue()));
            }
        } catch (Exception e) {
            LOG.warn("Failed to cleanup expired exports: {}", e.getMessage());
        }
    }

    private List<Long> resolveMatchedTicketIds(Actor actor, BatchExportRequest req) {
        Map<String, Object> params = new HashMap<>();
        StringBuilder sql = new StringBuilder("SELECT q.id FROM quality_ticket q WHERE ")
                .append(access.predicate(actor, "q", params));
        if (req.ticketIds() != null && !req.ticketIds().isEmpty()) {
            sql.append(" AND q.id IN (:ticketIds)");
            params.put("ticketIds", req.ticketIds().stream().limit(MAX_TICKETS).toList());
        } else {
            if (req.kind() != null && !req.kind().isBlank()) {
                sql.append(" AND q.kind = :kind");
                params.put("kind", req.kind().strip());
            }
            if (req.status() != null && !req.status().isBlank()) {
                sql.append(" AND q.status = :status");
                params.put("status", req.status().strip());
            }
            if (req.search() != null && !req.search().isBlank()) {
                sql.append(" AND (q.number ILIKE :search OR q.title ILIKE :search OR q.product_code ILIKE :search)");
                params.put("search", "%" + req.search().strip() + "%");
            }
            if (req.from() != null) {
                sql.append(" AND q.occurred_on >= :fromDate");
                params.put("fromDate", req.from());
            }
            if (req.to() != null) {
                sql.append(" AND q.occurred_on <= :toDate");
                params.put("toDate", req.to());
            }
        }
        sql.append(" ORDER BY q.id DESC LIMIT ").append(MAX_TICKETS);
        return jdbc.queryForList(sql.toString(), params, Long.class);
    }

    private Map<String, Object> getJobRow(Actor actor, long jobId) {
        return jdbc.queryForMap("""
                SELECT id, job_type, status, ticket_count, image_count, filename, error_message,
                       created_at, started_at, finished_at, expires_at
                FROM export_job WHERE id = :id AND requested_by = :uid
                """, Map.of("id", jobId, "uid", actor.id()));
    }

    private static void setCell(Row row, int col, Object value, CellStyle style) {
        var cell = row.createCell(col);
        cell.setCellValue(value == null ? "" : String.valueOf(value));
        cell.setCellStyle(style);
    }

    private static Integer detectPictureType(String filename, String contentType) {
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png") || contentType.contains("png")) {
            return Workbook.PICTURE_TYPE_PNG;
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || contentType.contains("jpeg") || contentType.contains("jpg")) {
            return Workbook.PICTURE_TYPE_JPEG;
        }
        return null;
    }
}
