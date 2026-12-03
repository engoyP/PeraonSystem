package com.peraon.platform.documents;

import com.peraon.platform.identity.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
public class DocumentController {
    private final AuthService auth;
    private final Documents documents;

    public DocumentController(AuthService auth, Documents documents) {
        this.auth = auth;
        this.documents = documents;
    }

    @GetMapping("/api/documents")
    public List<Documents.DocumentRow> list(HttpServletRequest request) {
        return documents.list(auth.current(request));
    }

    @GetMapping("/api/documents/{id}/versions")
    public List<Documents.Version> versions(HttpServletRequest request, @PathVariable long id) {
        return documents.versions(auth.current(request), id, false);
    }

    @GetMapping("/api/document-versions/{id}/download")
    public ResponseEntity<Resource> download(HttpServletRequest request, @PathVariable long id) {
        return documents.downloadVersion(auth.current(request), id, false);
    }

    @GetMapping("/api/admin/documents")
    public List<Documents.DocumentRow> adminList(HttpServletRequest request) {
        return documents.adminList(auth.current(request));
    }

    @GetMapping("/api/admin/document-departments")
    public List<Documents.DepartmentOption> departments(HttpServletRequest request) {
        return documents.departments(auth.current(request));
    }

    @PostMapping("/api/admin/documents")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Long> create(HttpServletRequest request, @Valid @RequestBody NewDocument input) {
        return Map.of("id", documents.create(auth.current(request), input.code(), input.title(),
                input.category(), input.departmentId()));
    }

    @PutMapping("/api/admin/documents/{id}/scope")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void scope(HttpServletRequest request, @PathVariable long id, @RequestBody Scope input) {
        documents.changeDepartment(auth.current(request), id, input.departmentId());
    }

    @GetMapping("/api/admin/documents/{id}/versions")
    public List<Documents.Version> adminVersions(HttpServletRequest request, @PathVariable long id) {
        return documents.versions(auth.current(request), id, true);
    }

    @PostMapping(path = "/api/admin/documents/{id}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Long> uploadVersion(HttpServletRequest request, @PathVariable long id,
                                           @RequestPart("file") MultipartFile file) {
        return Map.of("id", documents.uploadVersion(auth.current(request), id, file));
    }

    @GetMapping("/api/admin/document-versions/{id}/download")
    public ResponseEntity<Resource> downloadDraft(HttpServletRequest request, @PathVariable long id) {
        return documents.downloadVersion(auth.current(request), id, true);
    }

    @PostMapping("/api/admin/document-versions/{id}/publish")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void publish(HttpServletRequest request, @PathVariable long id) {
        documents.publish(auth.current(request), id);
    }

    @PostMapping("/api/admin/document-versions/{id}/withdraw")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(HttpServletRequest request, @PathVariable long id) {
        documents.withdraw(auth.current(request), id);
    }

    @GetMapping("/api/quality/tickets/{id}/documents")
    public List<Documents.DocumentRow> ticketDocuments(HttpServletRequest request, @PathVariable long id) {
        return documents.ticketDocuments(auth.current(request), id);
    }

    @PostMapping("/api/quality/tickets/{id}/documents")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void link(HttpServletRequest request, @PathVariable long id, @RequestBody Link input) {
        documents.link(auth.current(request), id, input.versionId());
    }

    @GetMapping("/api/quality/tickets/{id}/files")
    public List<PrivateFiles.Info> ticketFiles(HttpServletRequest request, @PathVariable long id) {
        return documents.ticketFiles(auth.current(request), id);
    }

    @PostMapping(path = "/api/quality/tickets/{id}/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public PrivateFiles.Info addTicketFile(HttpServletRequest request, @PathVariable long id,
                                           @RequestPart("file") MultipartFile file) {
        return documents.addTicketFile(auth.current(request), id, file);
    }

    @GetMapping("/api/files/{id}/download")
    public ResponseEntity<Resource> downloadFile(HttpServletRequest request, @PathVariable long id) {
        return documents.downloadTicketFile(auth.current(request), id);
    }

    public record NewDocument(@NotBlank @Size(max = 80) String code, @NotBlank @Size(max = 200) String title,
                              @NotBlank @Size(max = 80) String category, Long departmentId) {}
    public record Scope(Long departmentId) {}
    public record Link(long versionId) {}
}
