package com.peraon.platform.quality;

import com.peraon.platform.core.Actor;
import com.peraon.platform.documents.Documents;
import com.peraon.platform.identity.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.core.io.Resource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/quality")
class QualityController {
    private final AuthService auth;
    private final QualityService service;
    private final QualityTimingService timingService;
    private final QualityReminderService reminderService;
    private final ExportJobService exportJobs;
    private final Documents documents;

    QualityController(AuthService auth, QualityService service, QualityTimingService timingService,
                      QualityReminderService reminderService, ExportJobService exportJobs, Documents documents) {
        this.auth = auth;
        this.service = service;
        this.timingService = timingService;
        this.reminderService = reminderService;
        this.exportJobs = exportJobs;
        this.documents = documents;
    }

    @GetMapping("/options")
    Map<String, Object> options(HttpServletRequest request) {
        return service.options(auth.current(request));
    }

    @GetMapping("/workbench")
    Map<String, Object> workbench(HttpServletRequest request) {
        return service.workbench(auth.current(request));
    }

    @GetMapping("/timing-monitor")
    Map<String, Object> timingMonitor(HttpServletRequest request,
            @RequestParam(defaultValue = "month") String range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String stage,
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) Long assigneeId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return timingService.monitor(auth.current(request), range, from, to, stage, kind, assigneeId, page, size);
    }

    @GetMapping("/tickets")
    List<Map<String, Object>> list(HttpServletRequest request,
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "false") boolean mine,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String product,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return service.list(auth.current(request), new QualityService.Filters(kind, status, search, mine, from, to,
                category, product, limit, offset));
    }

    @GetMapping("/tickets/{id}")
    Map<String, Object> detail(HttpServletRequest request, @PathVariable long id) {
        return service.detail(auth.current(request), id);
    }

    @PostMapping("/tickets")
    Map<String, Object> create(HttpServletRequest request, @RequestBody QualityService.NewTicket body) {
        return service.create(auth.current(request), body);
    }

    @PutMapping("/tickets/{id}/feedback")
    Map<String, Object> editFeedback(HttpServletRequest request, @PathVariable long id,
                                    @RequestBody QualityService.NewTicket body) {
        return service.editFeedback(auth.current(request), id, body);
    }

    @PostMapping("/tickets/{id}/actions")
    Map<String, Object> action(HttpServletRequest request, @PathVariable long id,
                               @RequestBody QualityService.TicketAction body) {
        return service.apply(auth.current(request), id, body);
    }

    @PostMapping("/tickets/{id}/measures")
    Map<String, Object> addMeasure(HttpServletRequest request, @PathVariable long id,
                                   @RequestBody QualityService.NewMeasure body) {
        return service.addMeasure(auth.current(request), id, body);
    }

    @PostMapping("/tickets/{id}/measures/{measureId}/actions")
    Map<String, Object> actionMeasure(HttpServletRequest request, @PathVariable long id, @PathVariable long measureId,
                                      @RequestBody QualityService.MeasureAction body) {
        return service.applyMeasure(auth.current(request), id, measureId, body);
    }

    @PostMapping("/tickets/{id}/notify-improvement")
    Map<String, Object> notifyImprovement(HttpServletRequest request, @PathVariable long id) {
        return reminderService.notifyImprovement(auth.current(request), id);
    }

    @PostMapping("/reminders/run-overdue")
    Map<String, Object> runOverdueReminders(HttpServletRequest request) {
        Actor actor = auth.current(request);
        if (!actor.has("admin.enter") && !actor.has("quality.process")) {
            throw com.peraon.platform.core.HttpError.forbidden();
        }
        return reminderService.runOverdueScan();
    }

    @PostMapping("/exports")
    Map<String, Object> submitBatchExport(HttpServletRequest request,
                                          @RequestBody(required = false) ExportJobService.BatchExportRequest body) {
        return exportJobs.submitBatchExport(auth.current(request), body);
    }

    @GetMapping("/exports")
    List<Map<String, Object>> listExports(HttpServletRequest request) {
        return exportJobs.listJobs(auth.current(request));
    }

    @GetMapping("/exports/{jobId}/download")
    ResponseEntity<Resource> downloadExport(HttpServletRequest request, @PathVariable long jobId) {
        return exportJobs.download(auth.current(request), jobId);
    }

    @GetMapping("/tickets/{id}/export.xlsx")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    ResponseEntity<byte[]> export(HttpServletRequest request, @PathVariable long id) throws IOException {
        Actor actor = auth.current(request);
        actor.require("quality.export");
        Map<String, Object> ticket = service.detail(actor, id);
        byte[] bytes;
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            writeTicket(workbook, ticket);
            writeReferences(workbook, actor, id);
            workbook.write(output);
            bytes = output.toByteArray();
        }
        Object number = ticket.get("number");
        String fileName = "quality-" + (number == null ? id : number) + ".xlsx";
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .cacheControl(CacheControl.noStore())
                .headers(headers -> headers.setContentDisposition(ContentDisposition.attachment().filename(fileName).build()))
                .body(bytes);
    }

    private void writeReferences(Workbook workbook, Actor actor, long id) {
        Sheet sheet = workbook.createSheet("资料与附件");
        var style = workbook.createCellStyle();
        style.setWrapText(true);
        addRow(sheet, style, "类型", "编号", "版本", "标题或文件名");
        for (var document : documents.ticketDocuments(actor, id)) {
            addRow(sheet, style, "关联资料", document.code(), document.version(), document.title());
        }
        for (var file : documents.ticketFiles(actor, id)) {
            addRow(sheet, style, "工单附件", "", "", file.filename());
        }
        sheet.setColumnWidth(0, 16 * 256);
        sheet.setColumnWidth(1, 24 * 256);
        sheet.setColumnWidth(2, 12 * 256);
        sheet.setColumnWidth(3, 48 * 256);
    }

    @SuppressWarnings("unchecked")
    private static void writeTicket(Workbook workbook, Map<String, Object> ticket) {
        CellStyle heading = workbook.createCellStyle();
        var font = workbook.createFont();
        font.setBold(true);
        heading.setFont(font);
        CellStyle wrap = workbook.createCellStyle();
        wrap.setWrapText(true);
        Sheet summary = workbook.createSheet("品质异常处理单");
        summary.setColumnWidth(0, 20 * 256);
        summary.setColumnWidth(1, 72 * 256);
        addRow(summary, heading, "品质异常处理单", ticket.get("number"));
        addRow(summary, heading, "一、异常反馈");
        addRow(summary, wrap, "编号", ticket.get("number"));
        addRow(summary, wrap, "类型", "COMPLAINT".equals(ticket.get("kind")) ? "客诉" : "内部异常");
        addRow(summary, wrap, "标题", ticket.get("title"));
        addRow(summary, wrap, "状态", label(ticket.get("status")));
        addRow(summary, wrap, "严重度", ticket.get("severityLabel"));
        addRow(summary, wrap, "提交人", ticket.get("reporterName"));
        addRow(summary, wrap, "品质接收人", ticket.get("assigneeName"));
        addRow(summary, wrap, "部门", ticket.get("departmentName"));
        addRow(summary, wrap, "车间", ticket.get("workshopLabel"));
        addRow(summary, wrap, "客户", ticket.get("customer"));
        addRow(summary, wrap, "客户反馈人", ticket.get("customerContact"));
        addRow(summary, wrap, "反馈渠道", ticket.get("feedbackChannel"));
        addRow(summary, wrap, "反馈或发生日期", ticket.get("occurredOn"));
        addRow(summary, wrap, "产品编号", ticket.get("productCode"));
        addRow(summary, wrap, "规格型号", ticket.get("specification"));
        addRow(summary, wrap, "订单编号", ticket.get("orderCode"));
        addRow(summary, wrap, "生产工单", ticket.get("workOrderCode"));
        addRow(summary, wrap, "批次", ticket.get("batchCode"));
        boolean complaint = "COMPLAINT".equals(ticket.get("kind"));
        addRow(summary, wrap, complaint ? "订单数量" : "检验数量", ticket.get("inspectionQuantity"));
        addRow(summary, wrap, complaint ? "异常数量" : "不良数量", ticket.get("defectiveQuantity"));
        addRow(summary, wrap, "本单比例", ticket.get("defectRate") == null ? null : ticket.get("defectRate") + "%");
        var problems = (List<Map<String, Object>>) ticket.get("problems");
        if (problems.isEmpty()) {
            addRow(summary, wrap, "异常分类", ticket.get("categoryLabel"));
            addRow(summary, wrap, "异常说明", ticket.get("description"));
        }
        for (var problem : problems) {
            String[] labels = (String[]) problem.get("categoryLabels");
            Object other = problem.get("otherCategory");
            addRow(summary, wrap, "问题 " + problem.get("position"),
                    String.join("、", labels) + (other == null ? "" : "（" + other + "）") + "\n" + problem.get("description"));
        }
        addRow(summary, wrap, "提交时间", ticket.get("createdAt"));
        addRow(summary, heading, "二、异常确认");
        addRow(summary, wrap, "接单时间", ticket.get("acceptedAt"));
        addRow(summary, wrap, "临时措施", ticket.get("containment"));
        addRow(summary, wrap, "临时措施负责人", ticket.get("containmentOwnerName"));
        addRow(summary, wrap, "计划完成日期", ticket.get("containmentDueDate"));
        addRow(summary, heading, "三、异常责任划分");
        addRow(summary, wrap, "责任划分", ticket.get("responsibility"));
        addRow(summary, wrap, "直接经济损失（元）", ticket.get("lossAmount"));
        addRow(summary, heading, "四、异常改善");
        addRow(summary, wrap, "原因分析", ticket.get("rootCause"));
        addRow(summary, heading, "五、结案归档");
        addRow(summary, wrap, "结案时间", ticket.get("closedAt"));
        Sheet measures = workbook.createSheet("改善措施");
        String[] measureKeys = {"description", "responsibleName", "dueDate", "status", "evidence", "verifiedByName", "reviewNote"};
        addRow(measures, heading, "措施", "负责人", "截止日期", "状态", "完成证据", "复核人", "复核意见");
        for (var measure : (List<Map<String, Object>>) ticket.get("measures")) {
            addRow(measures, wrap, java.util.Arrays.stream(measureKeys).map(key ->
                    key.equals("status") ? label(measure.get(key)) : measure.get(key)).toArray());
        }
        Sheet events = workbook.createSheet("处理历史");
        addRow(events, heading, "时间", "操作者", "动作", "说明");
        for (var event : (List<Map<String, Object>>) ticket.get("events")) {
            addRow(events, wrap, event.get("createdAt"), event.get("actorName"), label(event.get("action")), event.get("note"));
        }
        for (int column = 0; column < measureKeys.length; column++) {
            measures.setColumnWidth(column, (column == 0 || column == 4 || column == 6 ? 45 : 18) * 256);
        }
        for (int column = 0; column < 4; column++) events.setColumnWidth(column, (column == 3 ? 54 : 23) * 256);
    }

    private static void addRow(Sheet sheet, CellStyle style, Object... values) {
        var row = sheet.createRow(sheet.getPhysicalNumberOfRows());
        for (int i = 0; i < values.length; i++) {
            var cell = row.createCell(i);
            cell.setCellStyle(style);
            Object value = values[i];
            if (value instanceof Instant time) {
                cell.setCellValue(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withZone(QualityService.ZONE).format(time));
            } else if (value != null) cell.setCellValue(value.toString());
        }
    }

    private static String label(Object value) {
        if (value == null) return "";
        return switch (value.toString()) {
            case "WAITING_ACCEPTANCE" -> "待接单";
            case "SUPPLEMENT" -> "待补充";
            case "CONFIRMATION" -> "异常确认";
            case "RESPONSIBILITY" -> "责任划分";
            case "IMPROVEMENT" -> "异常改善";
            case "ARCHIVE_REVIEW" -> "待归档复核";
            case "CLOSED" -> "已结案";
            case "OPEN" -> "待完成";
            case "SUBMITTED" -> "待复核";
            case "REJECTED" -> "复核退回";
            case "VERIFIED" -> "复核通过";
            case "CREATE" -> "提交异常";
            case "EDIT_FEEDBACK" -> "修改反馈";
            case "OUTSIDE_RESPONSIBILITY" -> "非本公司责任";
            case "SUBMIT_ARCHIVE" -> "提交归档复核";
            case "BACK_TO_CONFIRMATION", "BACK_TO_RESPONSIBILITY", "BACK_TO_IMPROVEMENT" -> "退回上一阶段";
            case "ACCEPT" -> "接单";
            case "REQUEST_SUPPLEMENT" -> "要求补充";
            case "RESUBMIT" -> "提交补充";
            case "REASSIGN" -> "改派";
            case "CONFIRM" -> "确认异常";
            case "ASSIGN_RESPONSIBILITY" -> "划分责任";
            case "CLOSE" -> "结案";
            case "PUBLISH_CASE" -> "发布案例";
            case "UNPUBLISH_CASE" -> "撤回案例";
            case "ADD_MEASURE" -> "添加措施";
            case "MEASURE_COMPLETE" -> "完成措施";
            case "MEASURE_VERIFY" -> "复核通过";
            case "MEASURE_REJECT" -> "复核退回";
            default -> value.toString();
        };
    }
}
