package com.peraon.platform.documents;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.quality.QualityAccess;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class Documents {
    private static final String DOCUMENT_ROWS = """
            SELECT d.id,d.code,d.title,d.category,d.department_id,v.id AS version_id,v.version,
                   f.filename,v.published_at FROM controlled_document d
            """;
    private static final String VERSION_ROWS = """
            SELECT v.id,v.version,f.filename,v.state,v.created_at,v.published_at,v.index_state,v.index_error
            FROM document_version v JOIN private_file f ON f.id=v.file_id
            """;
    public static final String DOCUMENT_SCOPE = "(d.department_id IS NULL OR d.department_id=:department OR :allDepartments)";
    private final JdbcClient db;
    private final PrivateFiles files;
    private final QualityAccess quality;
    private final Audit audit;

    public Documents(JdbcClient db, PrivateFiles files, QualityAccess quality, Audit audit) {
        this.db = db;
        this.files = files;
        this.quality = quality;
        this.audit = audit;
    }

    public List<DocumentRow> list(Actor actor) {
        actor.require("docs.read");
        return scoped(DOCUMENT_ROWS + """
                JOIN document_version v ON v.document_id=d.id AND v.state='PUBLISHED'
                JOIN private_file f ON f.id=v.file_id WHERE
                """ + DOCUMENT_SCOPE + " ORDER BY d.code", actor).query(DocumentRow.class).list();
    }

    public List<DocumentRow> adminList(Actor actor) {
        actor.require("admin.documents");
        return db.sql(DOCUMENT_ROWS + """
                LEFT JOIN document_version v ON v.document_id=d.id AND v.state='PUBLISHED'
                LEFT JOIN private_file f ON f.id=v.file_id ORDER BY d.code
                """).query(DocumentRow.class).list();
    }

    public List<DepartmentOption> departments(Actor actor) {
        actor.require("admin.documents");
        return db.sql("SELECT id,name FROM department ORDER BY name,id").query(DepartmentOption.class).list();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Version> versions(Actor actor, long id, boolean admin) {
        if (admin) {
            actor.require("admin.documents");
            requireDocument(id);
            return db.sql(VERSION_ROWS + " WHERE v.document_id=:id ORDER BY v.version DESC")
                    .param("id", id).query(Version.class).list();
        }
        actor.require("docs.read");
        boolean visible = scoped("SELECT EXISTS (SELECT 1 FROM controlled_document d WHERE d.id=:id AND "
                + DOCUMENT_SCOPE + ")", actor).param("id", id).query(Boolean.class).single();
        if (!visible) throw HttpError.notFound();
        return db.sql(VERSION_ROWS + """
                WHERE v.document_id=:id AND v.state IN ('PUBLISHED','ARCHIVED') ORDER BY v.version DESC
                """).param("id", id).query(Version.class).list();
    }

    @Transactional
    public long create(Actor actor, String code, String title, String category, Long departmentId) {
        actor.require("admin.documents");
        checkDepartment(departmentId);
        long id = db.sql("""
                INSERT INTO controlled_document(code,title,category,department_id,created_by)
                VALUES (:code,:title,:category,:department,:actor) RETURNING id
                """).param("code", code.strip()).param("title", title.strip()).param("category", category.strip())
                .param("department", departmentId).param("actor", actor.id()).query(Long.class).single();
        audit.log(actor, "DOCUMENT_CREATE", "document", Long.toString(id));
        return id;
    }

    @Transactional
    public void changeDepartment(Actor actor, long id, Long departmentId) {
        actor.require("admin.documents");
        checkDepartment(departmentId);
        lockDocument(id);
        db.sql("UPDATE controlled_document SET department_id=:department WHERE id=:id")
                .param("department", departmentId).param("id", id).update();
        audit.log(actor, "DOCUMENT_SCOPE_CHANGE", "document", Long.toString(id));
    }

    @Transactional
    public long uploadVersion(Actor actor, long id, MultipartFile file) {
        actor.require("admin.documents");
        lockDocument(id);
        long fileId = files.store(actor, file).id();
        long versionId = db.sql("""
                INSERT INTO document_version(document_id,version,file_id)
                SELECT :id,coalesce(max(version),0)+1,:file FROM document_version WHERE document_id=:id
                RETURNING id
                """).param("id", id).param("file", fileId).query(Long.class).single();
        audit.log(actor, "DOCUMENT_UPLOAD", "document_version", Long.toString(versionId));
        return versionId;
    }

    @Transactional
    public void publish(Actor actor, long versionId) {
        actor.require("admin.documents");
        long id = documentId(versionId);
        lockDocument(id);
        String state = state(versionId);
        if (state.equals("PUBLISHED")) return;
        if (!state.equals("DRAFT")) throw HttpError.conflict("仅可发布草稿，请上传新的修订版");
        boolean newer = db.sql("""
                SELECT EXISTS (SELECT 1 FROM document_version v JOIN document_version selected ON selected.id=:version
                  WHERE v.document_id=selected.document_id AND v.version>selected.version AND v.published_at IS NOT NULL)
                """).param("version", versionId).query(Boolean.class).single();
        if (newer) throw HttpError.conflict("已有更高版本发布，请上传新的修订版");
        db.sql("UPDATE document_version SET state='ARCHIVED' WHERE document_id=:id AND state='PUBLISHED'")
                .param("id", id).update();
        db.sql("""
                UPDATE document_version SET state='PUBLISHED',published_at=now(),published_by=:actor,
                  index_state='PENDING',index_error=NULL,index_started_at=NULL WHERE id=:version
                """).param("version", versionId).param("actor", actor.id()).update();
        audit.log(actor, "DOCUMENT_PUBLISH", "document_version", Long.toString(versionId));
    }

    @Transactional
    public void withdraw(Actor actor, long versionId) {
        actor.require("admin.documents");
        lockDocument(documentId(versionId));
        String state = state(versionId);
        if (state.equals("WITHDRAWN")) return;
        if (state.equals("DRAFT")) throw HttpError.conflict("草稿尚未发布");
        db.sql("UPDATE document_version SET state='WITHDRAWN' WHERE id=:id").param("id", versionId).update();
        audit.log(actor, "DOCUMENT_WITHDRAW", "document_version", Long.toString(versionId));
    }

    public ResponseEntity<Resource> downloadVersion(Actor actor, long versionId, boolean admin) {
        String sql = """
                SELECT f.id,f.storage_key,f.filename,f.content_type,f.size_bytes,f.created_at
                FROM document_version v JOIN controlled_document d ON d.id=v.document_id
                JOIN private_file f ON f.id=v.file_id WHERE v.id=:id
                """;
        JdbcClient.StatementSpec query;
        if (admin) {
            actor.require("admin.documents");
            query = db.sql(sql);
        } else {
            actor.require("docs.read");
            query = scoped(sql + " AND v.state IN ('PUBLISHED','ARCHIVED') AND " + DOCUMENT_SCOPE, actor);
        }
        return files.download(query.param("id", versionId).query(PrivateFiles.Stored.class)
                .optional().orElseThrow(HttpError::notFound));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<DocumentRow> ticketDocuments(Actor actor, long ticketId) {
        quality.requireView(actor, ticketId);
        if (!actor.has("docs.read")) return List.of();
        return scoped(DOCUMENT_ROWS + """
                JOIN document_version v ON v.document_id=d.id JOIN private_file f ON f.id=v.file_id
                JOIN quality_ticket_document link ON link.document_version_id=v.id
                WHERE link.ticket_id=:ticket AND v.state IN ('PUBLISHED','ARCHIVED') AND
                """ + DOCUMENT_SCOPE + " ORDER BY d.code,v.version", actor).param("ticket", ticketId)
                .query(DocumentRow.class).list();
    }

    @Transactional
    public void link(Actor actor, long ticketId, long versionId) {
        actor.require("docs.read");
        quality.requireAssignee(actor, ticketId);
        lockDocument(documentId(versionId));
        boolean allowed = scoped("""
                SELECT EXISTS (SELECT 1 FROM document_version v JOIN controlled_document d ON d.id=v.document_id
                WHERE v.id=:version AND v.state='PUBLISHED' AND
                """ + DOCUMENT_SCOPE + ")", actor).param("version", versionId).query(Boolean.class).single();
        if (!allowed) throw HttpError.notFound();
        int inserted = db.sql("""
                INSERT INTO quality_ticket_document(ticket_id,document_version_id,linked_by)
                VALUES (:ticket,:version,:actor) ON CONFLICT DO NOTHING
                """).param("ticket", ticketId).param("version", versionId).param("actor", actor.id()).update();
        if (inserted > 0) audit.log(actor, "TICKET_LINK_DOCUMENT", "quality_ticket", Long.toString(ticketId));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<PrivateFiles.Info> ticketFiles(Actor actor, long ticketId) {
        quality.requireView(actor, ticketId);
        return db.sql("""
                SELECT f.id,f.filename,f.content_type,f.size_bytes AS size,f.created_at
                FROM quality_ticket_file link JOIN private_file f ON f.id=link.file_id
                WHERE link.ticket_id=:ticket ORDER BY f.id
                """).param("ticket", ticketId).query(PrivateFiles.Info.class).list();
    }

    @Transactional
    public PrivateFiles.Info addTicketFile(Actor actor, long ticketId, MultipartFile upload) {
        quality.requireAttachmentWrite(actor, ticketId);
        int count = db.sql("SELECT count(*) FROM quality_ticket_file WHERE ticket_id=:ticket")
                .param("ticket", ticketId).query(Integer.class).single();
        if (count >= 30) throw HttpError.bad("一张异常单最多 30 个附件");
        PrivateFiles.Stored file = files.store(actor, upload);
        db.sql("INSERT INTO quality_ticket_file(ticket_id,file_id) VALUES (:ticket,:file)")
                .param("ticket", ticketId).param("file", file.id()).update();
        audit.log(actor, "TICKET_UPLOAD", "quality_ticket", Long.toString(ticketId));
        return file.info();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ResponseEntity<Resource> downloadTicketFile(Actor actor, long fileId) {
        long ticketId = db.sql("SELECT ticket_id FROM quality_ticket_file WHERE file_id=:id")
                .param("id", fileId).query(Long.class).optional().orElseThrow(HttpError::notFound);
        quality.requireView(actor, ticketId);
        PrivateFiles.Stored file = db.sql("""
                SELECT id,storage_key,filename,content_type,size_bytes,created_at FROM private_file WHERE id=:id
                """).param("id", fileId).query(PrivateFiles.Stored.class).single();
        return files.download(file);
    }

    public static boolean allDepartments(Actor actor) {
        return actor.has("docs.read.all-departments");
    }

    private JdbcClient.StatementSpec scoped(String sql, Actor actor) {
        return db.sql(sql).param("department", actor.departmentId()).param("allDepartments", allDepartments(actor));
    }

    private void requireDocument(long id) {
        db.sql("SELECT id FROM controlled_document WHERE id=:id").param("id", id).query(Long.class)
                .optional().orElseThrow(HttpError::notFound);
    }

    private void lockDocument(long id) {
        db.sql("SELECT id FROM controlled_document WHERE id=:id FOR UPDATE").param("id", id).query(Long.class)
                .optional().orElseThrow(HttpError::notFound);
    }

    private void checkDepartment(Long department) {
        if (department != null && !db.sql("SELECT EXISTS (SELECT 1 FROM department WHERE id=:id)")
                .param("id", department).query(Boolean.class).single()) throw HttpError.bad("部门不存在");
    }

    private long documentId(long versionId) {
        return db.sql("SELECT document_id FROM document_version WHERE id=:id").param("id", versionId)
                .query(Long.class).optional().orElseThrow(HttpError::notFound);
    }

    private String state(long versionId) {
        return db.sql("SELECT state FROM document_version WHERE id=:id").param("id", versionId).query(String.class).single();
    }

    public record DocumentRow(long id, String code, String title, String category, Long departmentId,
                              Long versionId, Integer version, String filename, OffsetDateTime publishedAt) {}
    public record Version(long id, int version, String filename, String state, OffsetDateTime createdAt,
                          OffsetDateTime publishedAt, String indexState, String indexError) {}
    public record DepartmentOption(long id, String name) {}
}
