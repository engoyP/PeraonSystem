package com.peraon.platform.masterdata;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.HttpError;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.csv.DuplicateHeaderMode;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class ProductionReferences {
    public static final String PRODUCT_NAME = "btrim(split_part(translate(pr.name,'（【[','((('),'(',1))";
    public static final String TICKET_PRODUCT_MATCH = """
            (lower(q.product_code)=lower(:product) OR EXISTS (
                SELECT 1 FROM production_reference pr WHERE pr.id=q.product_ref_id
                AND (lower(pr.name)=lower(:product) OR lower(
            """ + PRODUCT_NAME + ")=lower(:product))))";

    private static final Set<String> REQUIRED = Set.of("source", "type", "externalId", "code", "name");
    private static final int MAX_ROWS = 10_000;
    private final NamedParameterJdbcTemplate jdbc;
    private final Audit audit;

    public enum Type { PRODUCT, ORDER, WORK_ORDER, BATCH }

    public ProductionReferences(NamedParameterJdbcTemplate jdbc, Audit audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public record Reference(long id, String source, String type, String externalId, String code, String name,
                            Long productId, Long orderId, Long workOrderId) {}

    record ImportError(long row, String message) {}
    record ImportResult(int inserted, int updated, List<ImportError> errors) {}
    private record Key(String source, Type type, String externalId) {}
    private record Link(boolean supplied, String externalId) {}
    private record Row(long number, Key key, String code, String name,
                       Link product, Link order, Link workOrder) {}

    List<Reference> list(Actor actor, String type, String search, boolean admin, int limit, int offset) {
        actor.require(admin ? "admin.import" : "quality.read");
        if (type != null && !type.isBlank()) type = parseType(type).name();
        Map<String, Object> params = new HashMap<>();
        params.put("limit", Math.min(Math.max(limit, 1), 200));
        params.put("offset", Math.max(offset, 0));
        StringBuilder sql = new StringBuilder("SELECT * FROM production_reference WHERE true");
        if (type != null && !type.isBlank()) {
            sql.append(" AND type=:type");
            params.put("type", type);
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND strpos(lower(concat_ws(' ', code,name,external_id,source)), lower(:search)) > 0");
            params.put("search", value(search, 200, "搜索内容", false));
        }
        sql.append(" ORDER BY type, code, id LIMIT :limit OFFSET :offset");
        return jdbc.query(sql.toString(), params, (rs, row) -> reference(rs));
    }

    public Map<Type, Reference> validateSelection(Map<Type, Long> requested) {
        if (requested.isEmpty()) return Map.of();
        Map<Type, Reference> found = new java.util.EnumMap<>(Type.class);
        jdbc.query("SELECT * FROM production_reference WHERE id IN (:ids)", Map.of("ids", requested.values()), (rs, row) -> reference(rs))
                .forEach(ref -> found.put(Type.valueOf(ref.type()), ref));
        requested.forEach((type, id) -> {
            if (!found.containsKey(type) || found.get(type).id() != id) {
                throw HttpError.bad("所选" + type.name() + "记录不存在或类型不匹配");
            }
        });
        for (Reference record : found.values()) {
            checkLink(requested, Type.PRODUCT, record.productId());
            checkLink(requested, Type.ORDER, record.orderId());
            checkLink(requested, Type.WORK_ORDER, record.workOrderId());
        }
        return found;
    }

    private static void checkLink(Map<Type, Long> selected, Type linkedType, Long linkedId) {
        if (linkedId != null && selected.containsKey(linkedType) && !linkedId.equals(selected.get(linkedType))) {
            throw HttpError.bad("所选生产记录与来源数据中的" + linkedType.name() + "关联不一致");
        }
    }

    private static Reference reference(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Reference(rs.getLong("id"), rs.getString("source"), rs.getString("type"), rs.getString("external_id"),
                rs.getString("code"), rs.getString("name"), rs.getObject("product_id", Long.class),
                rs.getObject("order_id", Long.class), rs.getObject("work_order_id", Long.class));
    }

    @Transactional
    ImportResult importCsv(Actor actor, MultipartFile file) {
        actor.require("admin.import");
        if (file.isEmpty()) throw HttpError.bad("请选择有内容的 CSV 文件");
        if (file.getSize() > 5_000_000) throw HttpError.bad("CSV 文件最大为 5 MB");
        List<ImportError> errors = new ArrayList<>();
        List<Row> rows = read(file, errors);
        // Resolve incoming references before dependents, regardless of the input row order.
        rows.sort(Comparator.comparing(row -> row.key().type()));
        jdbc.getJdbcTemplate().execute("LOCK TABLE production_reference IN SHARE ROW EXCLUSIVE MODE");
        int inserted = 0;
        int updated = 0;
        for (Row row : rows) {
            Key key = row.key();
            try {
                Long productId = resolve(key.source(), Type.PRODUCT, row.product().externalId());
                Long orderId = resolve(key.source(), Type.ORDER, row.order().externalId());
                Long workOrderId = resolve(key.source(), Type.WORK_ORDER, row.workOrder().externalId());
                boolean exists = lookup(key) != null;
                jdbc.update("""
                        INSERT INTO production_reference(source,type,external_id,code,name,product_id,order_id,work_order_id)
                        VALUES (:source,:type,:externalId,:code,:name,:productId,:orderId,:workOrderId)
                        ON CONFLICT(source,type,external_id) DO UPDATE SET code=EXCLUDED.code,name=EXCLUDED.name,
                          product_id=CASE WHEN :hasProduct THEN EXCLUDED.product_id ELSE production_reference.product_id END,
                          order_id=CASE WHEN :hasOrder THEN EXCLUDED.order_id ELSE production_reference.order_id END,
                          work_order_id=CASE WHEN :hasWorkOrder THEN EXCLUDED.work_order_id ELSE production_reference.work_order_id END,
                          updated_at=CURRENT_TIMESTAMP
                        """, params(key).addValue("code", row.code()).addValue("name", row.name())
                        .addValue("productId", productId).addValue("orderId", orderId).addValue("workOrderId", workOrderId)
                        .addValue("hasProduct", row.product().supplied()).addValue("hasOrder", row.order().supplied())
                        .addValue("hasWorkOrder", row.workOrder().supplied()));
                if (exists) updated++;
                else inserted++;
            } catch (RowError ex) {
                errors.add(new ImportError(row.number(), ex.getMessage()));
            }
        }
        errors.sort(Comparator.comparingLong(ImportError::row));
        audit.log(actor, "MASTERDATA_IMPORT", "production_reference", inserted + "/" + updated + "/" + errors.size());
        return new ImportResult(inserted, updated, errors);
    }

    private static List<Row> read(MultipartFile file, List<ImportError> errors) {
        var format = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setIgnoreEmptyLines(true)
                .setDuplicateHeaderMode(DuplicateHeaderMode.DISALLOW).get();
        var utf8 = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        List<Row> rows = new ArrayList<>();
        Set<Key> seen = new HashSet<>();
        try (var reader = new java.io.BufferedReader(new InputStreamReader(file.getInputStream(), utf8))) {
            reader.mark(1);
            if (reader.read() != '\uFEFF') reader.reset();
            try (CSVParser parser = format.parse(reader)) {
                if (!parser.getHeaderMap().keySet().containsAll(REQUIRED)) {
                    throw HttpError.bad("CSV 必须包含 source,type,externalId,code,name 列");
                }
                for (CSVRecord record : parser) {
                    long row = record.getRecordNumber() + 1;
                    if (row > MAX_ROWS + 1) throw HttpError.bad("单次最多导入 " + MAX_ROWS + " 条记录");
                    try {
                        if (!record.isConsistent()) throw new RowError("列数与表头不一致");
                        Row parsed = parse(record, row);
                        if (!seen.add(parsed.key())) throw new RowError("同一文件包含重复的来源、类型与外部标识");
                        rows.add(parsed);
                    } catch (RowError ex) {
                        errors.add(new ImportError(row, ex.getMessage()));
                    }
                }
            }
        } catch (IOException | UncheckedIOException | IllegalArgumentException ex) {
            throw HttpError.bad("无法解析 CSV，请检查 UTF-8 编码、表头和引号");
        }
        return rows;
    }

    private static Row parse(CSVRecord record, long row) {
        Type type;
        try {
            type = Type.valueOf(cell(record, "type", 24, true).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new RowError("type 必须为 PRODUCT、ORDER、WORK_ORDER 或 BATCH");
        }
        String product = cell(record, "productExternalId", 160, false);
        String order = cell(record, "orderExternalId", 160, false);
        String workOrder = cell(record, "workOrderExternalId", 160, false);
        if ((type == Type.PRODUCT && product != null)
                || (type.ordinal() < Type.WORK_ORDER.ordinal() && order != null)
                || (type != Type.BATCH && workOrder != null)) {
            throw new RowError("当前记录类型不允许关联所填写的外部标识");
        }
        return new Row(row, new Key(cell(record, "source", 80, true), type, cell(record, "externalId", 160, true)),
                cell(record, "code", 160, true), cell(record, "name", 200, true),
                new Link(record.isMapped("productExternalId"), product), new Link(record.isMapped("orderExternalId"), order),
                new Link(record.isMapped("workOrderExternalId"), workOrder));
    }

    private Long resolve(String source, Type type, String externalId) {
        if (externalId == null) return null;
        Long id = lookup(new Key(source, type, externalId));
        if (id == null) throw new RowError("同一来源中找不到 " + type.name() + " 记录 " + externalId);
        return id;
    }

    private Long lookup(Key key) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM production_reference WHERE source=:source AND type=:type AND external_id=:externalId",
                params(key), Long.class);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    private static MapSqlParameterSource params(Key key) {
        return new MapSqlParameterSource().addValue("source", key.source()).addValue("type", key.type().name())
                .addValue("externalId", key.externalId());
    }

    private static Type parseType(String type) {
        try {
            return Type.valueOf(type);
        } catch (IllegalArgumentException ex) {
            throw HttpError.bad("生产数据类型无效");
        }
    }

    private static String cell(CSVRecord record, String column, int max, boolean required) {
        String raw = record.isMapped(column) && record.isSet(column) ? record.get(column) : null;
        String trimmed = raw == null ? "" : raw.strip();
        if (required && trimmed.isEmpty()) throw new RowError(column + " 不能为空");
        if (trimmed.length() > max || trimmed.indexOf(0) >= 0) throw new RowError(column + " 长度过长或包含非法字符");
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String value(String raw, int max, String label, boolean required) {
        String result = raw == null ? "" : raw.strip();
        if (required && result.isEmpty()) throw HttpError.bad(label + "不能为空");
        if (result.length() > max || result.indexOf(0) >= 0) throw HttpError.bad(label + "长度过长或包含非法字符");
        return result.isEmpty() ? null : result;
    }

    private static class RowError extends RuntimeException {
        RowError(String message) { super(message); }
    }
}
