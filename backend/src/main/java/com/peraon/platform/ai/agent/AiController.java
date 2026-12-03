package com.peraon.platform.ai.agent;

import com.peraon.platform.ai.gateway.ModelGatewayService;
import com.peraon.platform.ai.knowledge.KnowledgeBaseService;
import com.peraon.platform.core.Actor;
import com.peraon.platform.core.EventPublisher;
import com.peraon.platform.core.RedisCache;
import com.peraon.platform.identity.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/ai")
public class AiController {
    private final AuthService auth;
    private final ModelGatewayService gateway;
    private final KnowledgeBaseService kb;
    private final AgentService agent;
    private final ReportGeneratorService reports;
    private final RedisCache cache;
    private final EventPublisher events;

    public AiController(AuthService auth, ModelGatewayService gateway, KnowledgeBaseService kb,
                        AgentService agent, ReportGeneratorService reports, RedisCache cache, EventPublisher events) {
        this.auth = auth;
        this.gateway = gateway;
        this.kb = kb;
        this.agent = agent;
        this.reports = reports;
        this.cache = cache;
        this.events = events;
    }

    @GetMapping("/system-status")
    public Map<String, Object> systemStatus(HttpServletRequest req) {
        Actor actor = auth.current(req);
        actor.require("admin.enter");
        return Map.of(
                "redis", cache.ping(),
                "rabbitmq", events.ping()
        );
    }

    // --- Model Gateway: Providers ---

    @GetMapping("/provider-presets")
    public List<Map<String, Object>> listProviderPresets(HttpServletRequest req) {
        return gateway.listProviderPresets(auth.current(req));
    }

    @GetMapping("/providers")
    public List<Map<String, Object>> listProviders(HttpServletRequest req) {
        return gateway.listProviders(auth.current(req));
    }

    @PostMapping("/providers")
    public Map<String, Object> createProvider(HttpServletRequest req, @RequestBody ModelGatewayService.ProviderInput body) {
        return gateway.saveProvider(auth.current(req), null, body);
    }

    @PutMapping("/providers/{id}")
    public Map<String, Object> updateProvider(HttpServletRequest req, @PathVariable long id,
                                              @RequestBody ModelGatewayService.ProviderInput body) {
        return gateway.saveProvider(auth.current(req), id, body);
    }

    @DeleteMapping("/providers/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteProvider(HttpServletRequest req, @PathVariable long id) {
        gateway.deleteProvider(auth.current(req), id);
    }

    @PostMapping("/providers/{id}/test")
    public Map<String, Object> testProvider(HttpServletRequest req, @PathVariable long id) {
        return gateway.testProvider(auth.current(req), id);
    }

    // --- Model Gateway: Models ---

    @GetMapping("/models")
    public List<Map<String, Object>> listModels(HttpServletRequest req,
                                                @RequestParam(required = false) String type) {
        return gateway.listModels(auth.current(req), type);
    }

    @PostMapping("/models")
    public Map<String, Object> createModel(HttpServletRequest req, @RequestBody ModelGatewayService.ModelInput body) {
        return gateway.saveModel(auth.current(req), null, body);
    }

    @PutMapping("/models/{id}")
    public Map<String, Object> updateModel(HttpServletRequest req, @PathVariable long id,
                                           @RequestBody ModelGatewayService.ModelInput body) {
        return gateway.saveModel(auth.current(req), id, body);
    }

    @DeleteMapping("/models/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteModel(HttpServletRequest req, @PathVariable long id) {
        gateway.deleteModel(auth.current(req), id);
    }

    // --- Model Gateway: Routes, Usage & Logs ---

    @GetMapping("/routes")
    public List<Map<String, Object>> listRoutes(HttpServletRequest req) {
        return gateway.listRoutes(auth.current(req));
    }

    @PutMapping("/routes/{scene}")
    public Map<String, Object> updateRoute(HttpServletRequest req, @PathVariable String scene,
                                           @RequestBody ModelGatewayService.RouteInput body) {
        return gateway.updateRoute(auth.current(req), scene, body);
    }

    @GetMapping("/usage")
    public Map<String, Object> usage(HttpServletRequest req,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return gateway.usageStats(auth.current(req), from, to);
    }

    @GetMapping("/logs")
    public List<Map<String, Object>> logs(HttpServletRequest req,
                                          @RequestParam(required = false) String scene,
                                          @RequestParam(defaultValue = "50") int limit,
                                          @RequestParam(defaultValue = "0") int offset) {
        return gateway.callLogs(auth.current(req), scene, limit, offset);
    }

    // --- Knowledge Base ---

    @GetMapping("/kb/collections")
    public List<Map<String, Object>> listCollections(HttpServletRequest req) {
        return kb.listCollections(auth.current(req));
    }

    @PostMapping("/kb/collections")
    public Map<String, Object> createCollection(HttpServletRequest req, @RequestBody KnowledgeBaseService.CollectionInput body) {
        return kb.saveCollection(auth.current(req), null, body);
    }

    @PutMapping("/kb/collections/{id}")
    public Map<String, Object> updateCollection(HttpServletRequest req, @PathVariable long id,
                                                @RequestBody KnowledgeBaseService.CollectionInput body) {
        return kb.saveCollection(auth.current(req), id, body);
    }

    @DeleteMapping("/kb/collections/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteCollection(HttpServletRequest req, @PathVariable long id) {
        kb.deleteCollection(auth.current(req), id);
    }

    @GetMapping("/kb/chunks")
    public List<Map<String, Object>> listChunks(HttpServletRequest req,
                                                @RequestParam(required = false) Long collectionId,
                                                @RequestParam(required = false) Long documentVersionId,
                                                @RequestParam(required = false) String search,
                                                @RequestParam(defaultValue = "50") int limit,
                                                @RequestParam(defaultValue = "0") int offset) {
        return kb.listChunks(auth.current(req), collectionId, documentVersionId, search, limit, offset);
    }

    @PostMapping("/kb/rebuild")
    public Map<String, Object> rebuildIndex(HttpServletRequest req,
                                            @RequestParam(required = false) Long collectionId) {
        return kb.rebuildIndex(auth.current(req), collectionId);
    }

    @PostMapping("/kb/test-search")
    public Map<String, Object> testSearch(HttpServletRequest req,
                                          @RequestBody KnowledgeBaseService.TestSearchInput body) {
        return kb.testSearch(auth.current(req), body);
    }

    // --- Business Agent ---

    @GetMapping("/agent/tools")
    public List<Map<String, Object>> listTools(HttpServletRequest req) {
        return agent.listTools(auth.current(req));
    }

    @PostMapping("/agent/chat")
    public AgentService.ChatResponse chat(HttpServletRequest req, @RequestBody AgentService.ChatRequest body) {
        return agent.chat(auth.current(req), body);
    }

    @PostMapping("/reports/generate")
    public Map<String, Object> generateReport(HttpServletRequest req,
                                              @RequestBody(required = false) ReportGeneratorService.ReportRequest body) {
        return reports.generate(auth.current(req), body);
    }

    @PostMapping(value = "/agent/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(HttpServletRequest req, @RequestBody AgentService.ChatRequest body) {
        return agent.chatStream(auth.current(req), body);
    }
}
