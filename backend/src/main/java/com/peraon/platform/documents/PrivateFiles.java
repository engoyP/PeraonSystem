package com.peraon.platform.documents;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.HttpError;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Service
public class PrivateFiles {
    private static final Logger LOG = LoggerFactory.getLogger(PrivateFiles.class);
    private static final long MAX_SIZE = 25L * 1024 * 1024;
    private final JdbcClient db;
    private final Path directory;

    public PrivateFiles(JdbcClient db, @Value("${platform.files}") String directory) throws IOException {
        this.db = db;
        this.directory = Files.createDirectories(Path.of(directory).toAbsolutePath().normalize());
    }

    public Stored store(Actor actor, MultipartFile upload) {
        if (upload.isEmpty() || upload.getSize() > MAX_SIZE) {
            throw HttpError.bad("请选择 25 MB 以内的非空文件");
        }
        String name = upload.getOriginalFilename();
        name = name == null ? "" : name.replaceAll("[\\p{Cntrl}/\\\\]", "_").strip();
        if (name.isBlank() || name.length() > 220) throw HttpError.bad("文件名为空或超过 220 字符");
        String type = upload.getContentType();
        if (type == null || type.length() > 150 || type.chars().anyMatch(Character::isISOControl)) {
            type = MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("File uploads require a transaction");
        }
        UUID key = UUID.randomUUID();
        Path target = path(key);
        try (InputStream in = upload.getInputStream()) {
            Files.copy(in, target);
        } catch (IOException e) {
            delete(target);
            throw new IllegalStateException("Could not save upload", e);
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) delete(target);
            }
        });
        return db.sql("""
                INSERT INTO private_file(storage_key,filename,content_type,size_bytes,uploaded_by)
                VALUES (:key,:name,:type,:size,:actor)
                RETURNING id,storage_key,filename,content_type,size_bytes,created_at
                """).param("key", key).param("name", name).param("type", type).param("size", upload.getSize())
                .param("actor", actor.id()).query(Stored.class).single();
    }

    public Path path(UUID key) {
        return directory.resolve(key.toString());
    }

    public ResponseEntity<Resource> download(Stored file) {
        Resource data = new FileSystemResource(path(file.storageKey()));
        if (!data.exists() || !data.isReadable()) throw HttpError.notFound();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(file.sizeBytes()).body(data);
    }

    private void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOG.warn("Could not remove rolled-back file {}", path.getFileName(), e);
        }
    }

    public record Stored(long id, UUID storageKey, String filename, String contentType, long sizeBytes,
                         OffsetDateTime createdAt) {
        public Info info() { return new Info(id, filename, contentType, sizeBytes, createdAt); }
    }

    public record Info(long id, String filename, String contentType, long size, OffsetDateTime createdAt) {}
}
