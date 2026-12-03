package com.peraon.platform.masterdata;

import com.peraon.platform.identity.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
class ProductionReferenceController {
    private final AuthService auth;
    private final ProductionReferences references;

    ProductionReferenceController(AuthService auth, ProductionReferences references) {
        this.auth = auth;
        this.references = references;
    }

    @GetMapping("/api/masterdata")
    List<ProductionReferences.Reference> list(HttpServletRequest request,
            @RequestParam(required = false) String type, @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "0") int offset) {
        return references.list(auth.current(request), type, search, false, limit, offset);
    }

    @GetMapping("/api/admin/masterdata")
    List<ProductionReferences.Reference> adminList(HttpServletRequest request,
            @RequestParam(required = false) String type, @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "0") int offset) {
        return references.list(auth.current(request), type, search, true, limit, offset);
    }

    @PostMapping("/api/admin/masterdata/import")
    ProductionReferences.ImportResult upload(HttpServletRequest request, @RequestParam("file") MultipartFile file) {
        return references.importCsv(auth.current(request), file);
    }
}
