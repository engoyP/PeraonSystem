package com.peraon.platform.ai.knowledge;

import com.peraon.platform.ai.gateway.ModelGatewayService;
import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.documents.Documents;
import com.peraon.platform.documents.PrivateFiles;
import com.peraon.platform.quality.QualityAccess;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeBaseService {
    private static final Logger LOG = LoggerFactory.getLogger(KnowledgeBaseService.class);

    private final NamedParameterJdbcTemplate jdbc;
    private final PrivateFiles privateFiles;
    private final QualityAccess qualityAccess;
    private final ModelGatewayService gateway;
    private final Audit audit;

    public KnowledgeBaseService(NamedParameterJdbcTemplate jdbc, PrivateFiles privateFiles,
                                QualityAccess qualityAccess, ModelGatewayService gateway, Audit audit) {
        this.jdbc = jdbc;
        this.privateFiles = privateFiles;
        this.qualityAccess = qualityAccess;
        this.gateway = gateway;
        this.audit = audit;
    }

    public record CollectionInput(String code, String name, String description, Long departmentId,
                                  Boolean sharedAll, Boolean active) {}
    public record TestSearchInput(String query, Long collectionId, Integer topK) {}
    public record SearchHit(long chunkId, long collectionId, Long documentVersionId, String sourceType,
                            Long sourceId, String title, String headingPath, Integer pageNo,
                            String excerpt, double score, String href) {}

    // --- Collection CRUD ---

    public List<Map<String, Object>> listCollections(Actor actor) {
        if (!actor.has("kb.manage") && !actor.has("ai.use") && !actor.has("docs.read")) {
            throw HttpError.forbidden();
        }
        Map<String, Object> params = new HashMap<>();
        String where = "";
        if (!actor.has("kb.manage")) {
            params.put("dept", actor.departmentId());
            params.put("allDepts", Documents.allDepartments(actor));
            where = " WHERE c.active AND (c.shared_all OR c.department_id = :dept OR :allDepts)";
        }
        return jdbc.query("""
            SELECT c.*, d.name AS department_name,
                   (SELECT count(*) FROM kb_chunk k WHERE k.collection_id = c.id) AS chunk_count
            FROM kb_collection c LEFT JOIN department d ON d.id = c.department_id
            """ + where + " ORDER BY c.id", params, (rs, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getLong("id"));
            row.put("code", rs.getString("code"));
            row.put("name", rs.getString("name"));
            row.put("description", rs.getString("description"));
            row.put("departmentId", rs.getObject("department_id", Long.class));
            row.put("departmentName", rs.getString("department_name"));
            row.put("sharedAll", rs.getBoolean("shared_all"));
            row.put("active", rs.getBoolean("active"));
            row.put("chunkCount", rs.getLong("chunk_count"));
            row.put("createdAt", rs.getObject("created_at", OffsetDateTime.class));
            return row;
        });
    }

    @Transactional
    public Map<String, Object> saveCollection(Actor actor, Long id, CollectionInput input) {
        actor.require("kb.manage");
        if (input == null || input.name() == null || input.name().isBlank()) {
            throw HttpError.bad("知识库名称不能为空");
        }
        String name = input.name().strip();
        boolean sharedAll = !Boolean.FALSE.equals(input.sharedAll());
        boolean active = !Boolean.FALSE.equals(input.active());
        boolean created = id == null;
        if (created) {
            if (input.code() == null || input.code().isBlank()) throw HttpError.bad("知识库编码不能为空");
            String code = input.code().strip().toUpperCase(Locale.ROOT);
            if (!code.matches("[A-Z0-9][A-Z0-9_-]{0,63}")) throw HttpError.bad("知识库编码格式无效");
            id = jdbc.queryForObject("""
                INSERT INTO kb_collection (code, name, description, department_id, shared_all, active)
                VALUES (:code, :name, :desc, :dept, :shared, :active) RETURNING id
                """, new MapSqlParameterSource()
                .addValue("code", code).addValue("name", name).addValue("desc", input.description())
                .addValue("dept", input.departmentId()).addValue("shared", sharedAll).addValue("active", active),
                Long.class);
        } else {
            int updated = jdbc.update("""
                UPDATE kb_collection
                SET name = :name, description = :desc, department_id = :dept, shared_all = :shared, active = :active
                WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("name", name).addValue("desc", input.description())
                .addValue("dept", input.departmentId()).addValue("shared", sharedAll).addValue("active", active)
                .addValue("id", id));
            if (updated == 0) throw HttpError.notFound();
        }
        audit.log(actor, created ? "kb.collection.create" : "kb.collection.update", "kb_collection", id.toString());
        long finalId = id;
        return listCollections(actor).stream().filter(c -> finalId == (Long) c.get("id")).findFirst()
            .orElseThrow(HttpError::notFound);
    }

    @Transactional
    public void deleteCollection(Actor actor, long id) {
        actor.require("kb.manage");
        int deleted = jdbc.update("DELETE FROM kb_collection WHERE id = :id", Map.of("id", id));
        if (deleted == 0) throw HttpError.notFound();
        audit.log(actor, "kb.collection.delete", "kb_collection", Long.toString(id));
    }

    // --- Chunk Preview ---

    public List<Map<String, Object>> listChunks(Actor actor, Long collectionId, Long documentVersionId,
                                                String search, int limit, int offset) {
        actor.require("kb.manage");
        int safeLimit = Math.max(1, Math.min(limit, 200));
        int safeOffset = Math.max(0, offset);
        Map<String, Object> params = new HashMap<>();
        params.put("limit", safeLimit);
        params.put("offset", safeOffset);
        List<String> where = new ArrayList<>();
        if (collectionId != null) {
            where.add("k.collection_id = :cid");
            params.put("cid", collectionId);
        }
        if (documentVersionId != null) {
            where.add("k.document_version_id = :dvid");
            params.put("dvid", documentVersionId);
        }
        if (search != null && !search.isBlank()) {
            where.add("(k.title ILIKE :q OR k.content ILIKE :q)");
            params.put("q", "%" + search.strip() + "%");
        }
        String clause = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        return jdbc.query("""
            SELECT k.id, k.collection_id, c.name AS collection_name, k.document_version_id,
                   k.source_type, k.source_id, k.title, k.heading_path, k.page_no, k.chunk_index,
                   k.content, (k.embedding IS NOT NULL) AS has_embedding, k.created_at
            FROM kb_chunk k JOIN kb_collection c ON c.id = k.collection_id
            """ + clause + " ORDER BY k.id DESC LIMIT :limit OFFSET :offset", params, (rs, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getLong("id"));
            row.put("collectionId", rs.getLong("collection_id"));
            row.put("collectionName", rs.getString("collection_name"));
            row.put("documentVersionId", rs.getObject("document_version_id", Long.class));
            row.put("sourceType", rs.getString("source_type"));
            row.put("sourceId", rs.getObject("source_id", Long.class));
            row.put("title", rs.getString("title"));
            row.put("headingPath", rs.getString("heading_path"));
            row.put("pageNo", rs.getObject("page_no", Integer.class));
            row.put("chunkIndex", rs.getInt("chunk_index"));
            row.put("content", rs.getString("content"));
            row.put("hasEmbedding", rs.getBoolean("has_embedding"));
            row.put("createdAt", rs.getObject("created_at", OffsetDateTime.class));
            return row;
        });
    }

    // --- Rebuild Index ---

    @Transactional
    public Map<String, Object> rebuildIndex(Actor actor, Long collectionId) {
        actor.require("kb.manage");
        long docCollectionId = collectionId != null ? collectionId : findCollectionByCode("DEFAULT");
        long caseCollectionId = collectionId != null ? collectionId : findCollectionByCode("QUALITY_CASES");

        if (collectionId != null) {
            jdbc.update("DELETE FROM kb_chunk WHERE collection_id = :cid", Map.of("cid", collectionId));
        } else {
            jdbc.update("DELETE FROM kb_chunk WHERE source_type IN ('DOCUMENT', 'QUALITY_CASE')", Map.of());
        }

        int docsIndexed = 0;
        int casesIndexed = 0;
        int chunksCreated = 0;
        int embeddedChunks = 0;

        // 1. Index PUBLISHED controlled documents
        List<Map<String, Object>> docs = jdbc.queryForList("""
            SELECT v.id AS version_id, d.id AS doc_id, d.code, d.title, f.storage_key, f.filename
            FROM document_version v
            JOIN controlled_document d ON d.id = v.document_id
            JOIN private_file f ON f.id = v.file_id
            WHERE v.state = 'PUBLISHED'
            ORDER BY v.id
            """, Map.of());

        for (Map<String, Object> doc : docs) {
            long versionId = ((Number) doc.get("version_id")).longValue();
            String title = doc.get("code") + " · " + doc.get("title");
            UUID storageKey = (UUID) doc.get("storage_key");
            String filename = (String) doc.get("filename");
            try {
                List<TextChunker.Chunk> chunks = extractDocumentChunks(privateFiles.path(storageKey), filename);
                if (chunks.isEmpty()) continue;
                int[] counts = insertChunks(actor, docCollectionId, versionId, "DOCUMENT", versionId, title, chunks);
                docsIndexed++;
                chunksCreated += counts[0];
                embeddedChunks += counts[1];
            } catch (Exception e) {
                LOG.warn("Skipping document version {} during KB rebuild: {}", versionId, e.getMessage());
            }
        }

        // 2. Index published quality cases
        List<Map<String, Object>> cases = jdbc.queryForList("""
            SELECT q.id, q.number, q.title, q.product_code, q.case_summary, q.root_cause, q.containment
            FROM quality_ticket q
            WHERE q.status = 'CLOSED' AND q.case_published = true AND q.case_summary IS NOT NULL
            ORDER BY q.id
            """, Map.of());

        for (Map<String, Object> qc : cases) {
            long ticketId = ((Number) qc.get("id")).longValue();
            String title = qc.get("number") + " · " + qc.get("title");
            StringBuilder body = new StringBuilder();
            if (qc.get("product_code") != null) body.append("产品: ").append(qc.get("product_code")).append("\n");
            if (qc.get("case_summary") != null) body.append("## 案例总结\n").append(qc.get("case_summary")).append("\n");
            if (qc.get("root_cause") != null) body.append("## 根本原因\n").append(qc.get("root_cause")).append("\n");
            if (qc.get("containment") != null) body.append("## 围堵措施\n").append(qc.get("containment")).append("\n");
            List<TextChunker.Chunk> chunks = TextChunker.chunk(body.toString(), null);
            if (chunks.isEmpty()) continue;
            int[] counts = insertChunks(actor, caseCollectionId, null, "QUALITY_CASE", ticketId, title, chunks);
            casesIndexed++;
            chunksCreated += counts[0];
            embeddedChunks += counts[1];
        }

        audit.log(actor, "kb.rebuild", "kb_collection", collectionId == null ? "ALL" : collectionId.toString());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("documentsIndexed", docsIndexed);
        result.put("casesIndexed", casesIndexed);
        result.put("chunksCreated", chunksCreated);
        result.put("embeddedChunks", embeddedChunks);
        return result;
    }

    // --- Hybrid Search (Vector + Keyword/FTS RRF) ---

    public List<SearchHit> search(Actor actor, String query, Long collectionId, int topK) {
        if (query == null || query.isBlank()) return List.of();
        int safeTopK = Math.max(1, Math.min(topK, 20));
        String cleaned = query.strip();

        Map<String, Object> scopeParams = new HashMap<>();
        String scopeSql = buildAccessScope(actor, collectionId, scopeParams);
        if ("false".equals(scopeSql)) return List.of();

        // 1. Keyword + FTS search
        Map<String, Object> kwParams = new HashMap<>(scopeParams);
        kwParams.put("q", cleaned);
        kwParams.put("like", "%" + cleaned + "%");
        kwParams.put("lim", safeTopK * 3);
        List<RrfFusion.RankedItem<SearchHit>> kwHits = jdbc.query("""
            SELECT k.id, k.collection_id, k.document_version_id, k.source_type, k.source_id,
                   k.title, k.heading_path, k.page_no, k.content,
                   (ts_rank(to_tsvector('simple', k.content), plainto_tsquery('simple', :q))
                    + CASE WHEN k.title ILIKE :like THEN 0.5 ELSE 0 END
                    + CASE WHEN k.content ILIKE :like THEN 0.3 ELSE 0 END)::double precision AS score
            FROM kb_chunk k
            JOIN kb_collection col ON col.id = k.collection_id
            LEFT JOIN document_version dv ON dv.id = k.document_version_id
            LEFT JOIN controlled_document d ON d.id = dv.document_id
            LEFT JOIN quality_ticket qt ON k.source_type = 'QUALITY_CASE' AND qt.id = k.source_id
            WHERE (""" + scopeSql + """
            ) AND (
                to_tsvector('simple', k.content) @@ plainto_tsquery('simple', :q)
                OR k.content ILIKE :like
                OR k.title ILIKE :like
            )
            ORDER BY score DESC, k.id DESC LIMIT :lim
            """, kwParams, (rs, n) -> mapRankedHit(rs, cleaned));

        // 2. Vector search (if embedding model is configured)
        List<RrfFusion.RankedItem<SearchHit>> vecHits = List.of();
        if (gateway.hasEmbeddingModel()) {
            try {
                List<String> vecs = gateway.embed(actor, List.of(cleaned));
                String vec = vecs.isEmpty() ? null : vecs.getFirst();
                if (vec != null) {
                    Map<String, Object> vParams = new HashMap<>(scopeParams);
                    vParams.put("vec", vec);
                    vParams.put("lim", safeTopK * 3);
                    vecHits = jdbc.query("""
                        SELECT k.id, k.collection_id, k.document_version_id, k.source_type, k.source_id,
                               k.title, k.heading_path, k.page_no, k.content,
                               (1.0 - (k.embedding <=> CAST(:vec AS vector)))::double precision AS score
                        FROM kb_chunk k
                        JOIN kb_collection col ON col.id = k.collection_id
                        LEFT JOIN document_version dv ON dv.id = k.document_version_id
                        LEFT JOIN controlled_document d ON d.id = dv.document_id
                        LEFT JOIN quality_ticket qt ON k.source_type = 'QUALITY_CASE' AND qt.id = k.source_id
                        WHERE (""" + scopeSql + """
                        ) AND k.embedding IS NOT NULL
                        ORDER BY k.embedding <=> CAST(:vec AS vector) ASC LIMIT :lim
                        """, vParams, (rs, n) -> mapRankedHit(rs, cleaned));
                }
            } catch (Exception e) {
                LOG.debug("Vector search skipped, falling back to keyword-only: {}", e.getMessage());
            }
        }

        List<RrfFusion.RankedItem<SearchHit>> fused = RrfFusion.fuse(List.of(vecHits, kwHits), safeTopK);
        return fused.stream().map(item -> {
            SearchHit h = item.payload();
            return new SearchHit(h.chunkId(), h.collectionId(), h.documentVersionId(), h.sourceType(),
                h.sourceId(), h.title(), h.headingPath(), h.pageNo(), h.excerpt(), item.score(), h.href());
        }).toList();
    }

    public Map<String, Object> testSearch(Actor actor, TestSearchInput input) {
        actor.require("kb.manage");
        if (input == null || input.query() == null || input.query().isBlank()) {
            throw HttpError.bad("检索关键词不能为空");
        }
        int topK = input.topK() == null ? 6 : input.topK();
        long start = System.currentTimeMillis();
        List<SearchHit> hits = search(actor, input.query(), input.collectionId(), topK);
        long latency = System.currentTimeMillis() - start;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("query", input.query().strip());
        result.put("mode", gateway.hasEmbeddingModel() ? "hybrid" : "keyword");
        result.put("latencyMs", latency);
        result.put("hits", hits);
        return result;
    }

    // --- Internal Helpers ---

    private String buildAccessScope(Actor actor, Long collectionId, Map<String, Object> params) {
        boolean canDocs = actor.has("docs.read");
        boolean canQuality = actor.has("quality.read");
        if (!canDocs && !canQuality && !actor.has("kb.manage")) return "false";

        params.put("department", actor.departmentId());
        params.put("allDepartments", Documents.allDepartments(actor));

        StringBuilder scope = new StringBuilder("col.active AND (col.shared_all OR col.department_id = :department OR :allDepartments)");
        if (collectionId != null) {
            scope.append(" AND k.collection_id = :filterCid");
            params.put("filterCid", collectionId);
        }

        List<String> sourceClauses = new ArrayList<>();
        if (canDocs || actor.has("kb.manage")) {
            sourceClauses.add("(k.source_type = 'DOCUMENT' AND dv.state = 'PUBLISHED' AND " + Documents.DOCUMENT_SCOPE + ")");
            sourceClauses.add("(k.source_type = 'MANUAL')");
        }
        if (canQuality) {
            String qPred = qualityAccess.predicate(actor, "qt", params);
            sourceClauses.add("(k.source_type = 'QUALITY_CASE' AND qt.case_published AND qt.status = 'CLOSED' AND " + qPred + ")");
        }
        if (sourceClauses.isEmpty()) return "false";
        scope.append(" AND (").append(String.join(" OR ", sourceClauses)).append(")");
        return scope.toString();
    }

    private RrfFusion.RankedItem<SearchHit> mapRankedHit(java.sql.ResultSet rs, String query) throws java.sql.SQLException {
        long id = rs.getLong("id");
        long cid = rs.getLong("collection_id");
        Long dvid = rs.getObject("document_version_id", Long.class);
        String sourceType = rs.getString("source_type");
        Long sourceId = rs.getObject("source_id", Long.class);
        String title = rs.getString("title");
        String heading = rs.getString("heading_path");
        Integer page = rs.getObject("page_no", Integer.class);
        String content = rs.getString("content");
        double score = rs.getDouble("score");
        String href = "DOCUMENT".equals(sourceType) && dvid != null
            ? "/api/document-versions/" + dvid + "/download"
            : ("QUALITY_CASE".equals(sourceType) && sourceId != null ? "/app/quality/" + sourceId : "");
        SearchHit hit = new SearchHit(id, cid, dvid, sourceType, sourceId, title, heading, page,
            excerpt(content, query), score, href);
        return new RrfFusion.RankedItem<>(id, hit, score);
    }

    private int[] insertChunks(Actor actor, long collectionId, Long docVersionId, String sourceType,
                               Long sourceId, String title, List<TextChunker.Chunk> chunks) {
        List<String> vectors = new ArrayList<>();
        if (gateway.hasEmbeddingModel()) {
            List<String> texts = chunks.stream().map(TextChunker.Chunk::content).toList();
            for (int start = 0; start < texts.size(); start += 16) {
                try {
                    vectors.addAll(gateway.embed(actor, texts.subList(start, Math.min(start + 16, texts.size()))));
                } catch (Exception e) {
                    LOG.warn("Embedding batch failed, storing chunks without vectors: {}", e.getMessage());
                    for (int i = start; i < Math.min(start + 16, texts.size()); i++) vectors.add(null);
                }
            }
        }
        int embedded = 0;
        for (int i = 0; i < chunks.size(); i++) {
            TextChunker.Chunk c = chunks.get(i);
            String vec = i < vectors.size() ? vectors.get(i) : null;
            if (vec != null) embedded++;
            jdbc.update("""
                INSERT INTO kb_chunk (collection_id, document_version_id, source_type, source_id,
                    title, heading_path, page_no, chunk_index, content, embedding)
                VALUES (:cid, :dvid, :stype, :sid, :title, :heading, :page, :idx, :content, CAST(:vec AS vector))
                """, new MapSqlParameterSource()
                .addValue("cid", collectionId).addValue("dvid", docVersionId).addValue("stype", sourceType)
                .addValue("sid", sourceId).addValue("title", title).addValue("heading", c.headingPath())
                .addValue("page", c.pageNo()).addValue("idx", c.chunkIndex())
                .addValue("content", c.content()).addValue("vec", vec));
        }
        return new int[]{chunks.size(), embedded};
    }

    private List<TextChunker.Chunk> extractDocumentChunks(Path file, String filename) throws IOException {
        String name = filename.toLowerCase(Locale.ROOT);
        List<TextChunker.Chunk> all = new ArrayList<>();
        if (name.endsWith(".pdf")) {
            try (var pdf = Loader.loadPDF(file.toFile())) {
                var stripper = new PDFTextStripper();
                int pages = Math.min(pdf.getNumberOfPages(), 500);
                for (int page = 1; page <= pages; page++) {
                    stripper.setStartPage(page);
                    stripper.setEndPage(page);
                    all.addAll(TextChunker.chunk(stripper.getText(pdf), page));
                }
            }
        } else if (name.endsWith(".docx")) {
            try (InputStream in = Files.newInputStream(file);
                 XWPFDocument doc = new XWPFDocument(in);
                 XWPFWordExtractor ext = new XWPFWordExtractor(doc)) {
                all.addAll(TextChunker.chunk(ext.getText(), null));
            }
        } else if (name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".csv")) {
            all.addAll(TextChunker.chunk(Files.readString(file, StandardCharsets.UTF_8), null));
        }
        return all;
    }

    private long findCollectionByCode(String code) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM kb_collection WHERE code = :code", Map.of("code", code), Long.class);
        if (!ids.isEmpty()) return ids.getFirst();
        return jdbc.queryForObject("SELECT id FROM kb_collection ORDER BY id LIMIT 1", Map.of(), Long.class);
    }

    private static String excerpt(String content, String query) {
        if (content == null) return "";
        if (content.length() <= 320) return content;
        int idx = content.toLowerCase(Locale.ROOT).indexOf(query.toLowerCase(Locale.ROOT));
        int start = idx > 60 ? idx - 60 : 0;
        int end = Math.min(content.length(), start + 320);
        return (start > 0 ? "…" : "") + content.substring(start, end) + (end < content.length() ? "…" : "");
    }
}
