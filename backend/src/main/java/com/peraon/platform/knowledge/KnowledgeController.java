package com.peraon.platform.knowledge;

import com.peraon.platform.identity.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class KnowledgeController {
    private final AuthService auth;
    private final Assistant assistant;
    private final KnowledgeIndex index;

    public KnowledgeController(AuthService auth, Assistant assistant, KnowledgeIndex index) {
        this.auth = auth;
        this.assistant = assistant;
        this.index = index;
    }

    @PostMapping("/api/ai/ask")
    public ResponseEntity<Assistant.Reply> ask(HttpServletRequest request, @Valid @RequestBody Assistant.Question question) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(assistant.ask(auth.current(request), question));
    }

    @GetMapping("/api/admin/knowledge")
    public List<KnowledgeIndex.Entry> list(HttpServletRequest request) {
        return index.list(auth.current(request));
    }

    @PostMapping("/api/admin/knowledge/{id}/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void retry(HttpServletRequest request, @PathVariable long id) {
        index.retry(auth.current(request), id);
    }
}
