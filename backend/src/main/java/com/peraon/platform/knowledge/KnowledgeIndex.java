package com.peraon.platform.knowledge;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.documents.PrivateFiles;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class KnowledgeIndex {
    private static final Logger LOG = LoggerFactory.getLogger(KnowledgeIndex.class);
    private final JdbcClient db;
    private final PrivateFiles files;
    private final ModelClient model;
    private final Audit audit;
    private final TransactionTemplate transactions;

    public KnowledgeIndex(JdbcClient db, PrivateFiles files, ModelClient model, Audit audit,
                          PlatformTransactionManager manager) {
        this.db = db;
        this.files = files;
        this.model = model;
        this.audit = audit;
        this.transactions = new TransactionTemplate(manager);
    }

    public List<Entry> list(Actor actor) {
        actor.require("admin.knowledge");
        return db.sql("""
                SELECT v.id,d.code,d.title,v.version,v.state,v.index_state,v.index_error,
                       (SELECT count(*) FROM document_chunk c WHERE c.version_id=v.id) AS chunks
                FROM document_version v JOIN controlled_document d ON d.id=v.document_id
                WHERE v.state='PUBLISHED' ORDER BY v.id DESC
                """).query(Entry.class).list();
    }

    @Transactional
    public void retry(Actor actor, long id) {
        actor.require("admin.knowledge");
        int updated = db.sql("""
                UPDATE document_version SET index_state='PENDING',index_error=NULL,index_started_at=NULL
                WHERE id=:id AND state='PUBLISHED' AND index_state<>'INDEXING'
                """).param("id", id).update();
        if (updated == 0) throw HttpError.conflict("只有当前生效且未在索引中的版本可重试");
        audit.log(actor, "KNOWLEDGE_RETRY", "document_version", Long.toString(id));
    }

    @Scheduled(fixedDelayString = "${platform.ai.index-delay-ms:3500}", initialDelay = 1000)
    public void indexNext() {
        Job job = db.sql("""
                UPDATE document_version v SET index_state='INDEXING',index_started_at=now(),index_error=NULL
                FROM private_file f
                WHERE v.file_id=f.id AND v.id=(
                    SELECT id FROM document_version WHERE state='PUBLISHED' AND
                    (index_state='PENDING' OR (index_state='INDEXING' AND index_started_at<now()-interval '20 minutes'))
                    ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED
                ) RETURNING v.id,f.storage_key,f.filename
                """).query(Job.class).optional().orElse(null);
        if (job == null) return;
        try {
            List<DocumentText.Chunk> chunks = DocumentText.read(files.path(job.storageKey()), job.filename());
            List<String> vectors = new java.util.ArrayList<>();
            List<String> inputs = chunks.stream().map(DocumentText.Chunk::text).toList();
            for (int start = 0; start < inputs.size(); start += 24) {
                vectors.addAll(model.embed(inputs.subList(start, Math.min(start + 24, inputs.size()))));
            }
            transactions.executeWithoutResult(status -> save(job, chunks, vectors));
        } catch (UnsupportedOperationException e) {
            mark(job, "SKIPPED", e.getMessage());
        } catch (ModelClient.ModelFailure e) {
            mark(job, "FAILED", e.getMessage());
        } catch (IOException | RuntimeException e) {
            LOG.warn("Document index failed for version {}", job.id(), e);
            mark(job, "FAILED", "读取或索引失败。扫描件需要文字层，其他文件请确认格式、内容和大小。");
        }
    }

    private void save(Job job, List<DocumentText.Chunk> chunks, List<String> vectors) {
        boolean live = db.sql("SELECT state='PUBLISHED' FROM document_version WHERE id=:id FOR UPDATE")
                .param("id", job.id()).query(Boolean.class).single();
        if (!live) return;
        db.sql("DELETE FROM document_chunk WHERE version_id=:id").param("id", job.id()).update();
        for (int i = 0; i < chunks.size(); i++) {
            var chunk = chunks.get(i);
            String vector = vectors.get(i);
            db.sql("""
                    INSERT INTO document_chunk(version_id,position,page,body,embedding,embedding_model)
                    VALUES (:version,:position,:page,:body,CAST(:vector AS vector),:model)
                    """).param("version", job.id()).param("position", i).param("page", chunk.page())
                    .param("body", chunk.text()).param("vector", vector)
                    .param("model", vector == null ? null : model.embeddingModel()).update();
        }
        mark(job, "READY", null);
    }

    private void mark(Job job, String state, String error) {
        db.sql("""
                UPDATE document_version SET index_state=:state,index_error=:error,index_started_at=NULL
                WHERE id=:id AND state='PUBLISHED' AND index_state='INDEXING'
                """).param("id", job.id()).param("state", state).param("error", error).update();
    }

    public record Job(long id, UUID storageKey, String filename) {}
    public record Entry(long id, String code, String title, int version, String state, String indexState, String indexError, long chunks) {}
}
