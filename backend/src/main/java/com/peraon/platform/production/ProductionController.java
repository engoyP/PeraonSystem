package com.peraon.platform.production;

import com.fasterxml.jackson.core.type.TypeReference;
import com.peraon.platform.core.Actor;
import com.peraon.platform.core.RedisCache;
import com.peraon.platform.identity.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/production")
class ProductionController {
    private static final Duration CACHE_TTL = Duration.ofSeconds(30);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private final AuthService auth;
    private final ProductionService service;
    private final RedisCache cache;

    ProductionController(AuthService auth, ProductionService service, RedisCache cache) {
        this.auth = auth;
        this.service = service;
        this.cache = cache;
    }

    // --- Work Centers ---

    @GetMapping("/work-centers")
    List<Map<String, Object>> workCenters(HttpServletRequest req, @RequestParam(required = false) Boolean active) {
        return service.listWorkCenters(auth.current(req), active);
    }

    @PostMapping("/work-centers")
    Map<String, Object> createWorkCenter(HttpServletRequest req, @RequestBody ProductionService.WorkCenterInput body) {
        return service.saveWorkCenter(auth.current(req), null, body);
    }

    @PutMapping("/work-centers/{id}")
    Map<String, Object> updateWorkCenter(HttpServletRequest req, @PathVariable long id,
            @RequestBody ProductionService.WorkCenterInput body) {
        return service.saveWorkCenter(auth.current(req), id, body);
    }

    // --- Routings ---

    @GetMapping("/routings")
    List<Map<String, Object>> routings(HttpServletRequest req, @RequestParam(required = false) String productCode) {
        return service.listRoutings(auth.current(req), productCode);
    }

    @PostMapping("/routings")
    Map<String, Object> createRouting(HttpServletRequest req, @RequestBody ProductionService.RoutingInput body) {
        return service.saveRouting(auth.current(req), null, body);
    }

    @PutMapping("/routings/{id}")
    Map<String, Object> updateRouting(HttpServletRequest req, @PathVariable long id,
            @RequestBody ProductionService.RoutingInput body) {
        return service.saveRouting(auth.current(req), id, body);
    }

    // --- Plans ---

    @GetMapping("/plans")
    List<Map<String, Object>> plans(HttpServletRequest req,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueBefore,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return service.listPlans(auth.current(req), status, search, dueBefore, limit, offset);
    }

    @GetMapping("/plans/{id}")
    Map<String, Object> planDetail(HttpServletRequest req, @PathVariable long id) {
        return service.getPlan(auth.current(req), id);
    }

    @PostMapping("/plans")
    Map<String, Object> createPlan(HttpServletRequest req, @RequestBody ProductionService.PlanInput body) {
        return service.createPlan(auth.current(req), body);
    }

    @PostMapping("/plans/from-reference")
    Map<String, Object> createPlanFromReference(HttpServletRequest req,
            @RequestBody ProductionService.FromReferenceInput body) {
        return service.createPlanFromReference(auth.current(req), body);
    }

    @PostMapping("/plans/{id}/status")
    Map<String, Object> transitionStatus(HttpServletRequest req, @PathVariable long id,
            @RequestBody ProductionService.StatusInput body) {
        return service.transitionPlanStatus(auth.current(req), id, body);
    }

    // --- Schedule & Ops ---

    @GetMapping("/schedule")
    List<Map<String, Object>> schedule(HttpServletRequest req,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long workCenterId) {
        return service.getSchedule(auth.current(req), from, to, workCenterId);
    }

    @PostMapping("/schedule/auto")
    Map<String, Object> autoSchedule(HttpServletRequest req) {
        return service.autoSchedule(auth.current(req));
    }

    @PutMapping("/ops/{id}/schedule")
    Map<String, Object> scheduleOp(HttpServletRequest req, @PathVariable long id,
            @RequestBody ProductionService.ScheduleOpInput body) {
        return service.scheduleOp(auth.current(req), id, body);
    }

    @PostMapping("/ops/{id}/assign")
    Map<String, Object> assignOp(HttpServletRequest req, @PathVariable long id,
            @RequestBody ProductionService.AssignOpInput body) {
        return service.assignOp(auth.current(req), id, body);
    }

    @GetMapping("/ops")
    List<Map<String, Object>> ops(HttpServletRequest req,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long workCenterId,
            @RequestParam(required = false) String search) {
        return service.listOps(auth.current(req), status, workCenterId, search);
    }

    // --- Work Reports ---

    @PostMapping("/reports")
    Map<String, Object> submitReport(HttpServletRequest req, @RequestBody ProductionService.WorkReportInput body) {
        return service.submitReport(auth.current(req), body);
    }

    @GetMapping("/reports")
    List<Map<String, Object>> reports(HttpServletRequest req,
            @RequestParam(required = false) Long opId,
            @RequestParam(required = false) Long planId,
            @RequestParam(required = false) Long operatorId,
            @RequestParam(defaultValue = "50") int limit) {
        return service.listReports(auth.current(req), opId, planId, operatorId, limit);
    }

    // --- Downtime ---

    @GetMapping("/downtime")
    List<Map<String, Object>> downtime(HttpServletRequest req,
            @RequestParam(required = false) Long workCenterId,
            @RequestParam(required = false) Boolean openOnly) {
        return service.listDowntime(auth.current(req), workCenterId, openOnly);
    }

    @PostMapping("/downtime")
    Map<String, Object> createDowntime(HttpServletRequest req, @RequestBody ProductionService.DowntimeInput body) {
        return service.createDowntime(auth.current(req), body);
    }

    @PutMapping("/downtime/{id}/close")
    Map<String, Object> closeDowntime(HttpServletRequest req, @PathVariable long id,
            @RequestBody(required = false) ProductionService.CloseDowntimeInput body) {
        return service.closeDowntime(auth.current(req), id, body);
    }

    // --- Progress & KPI ---

    @GetMapping("/progress")
    Map<String, Object> progress(HttpServletRequest req) {
        Actor actor = auth.current(req);
        actor.require("production.read");
        String key = "peraon:cache:production:progress";
        return cache.get(key, MAP_TYPE).orElseGet(() -> {
            Map<String, Object> result = service.getProgress(actor);
            cache.set(key, result, CACHE_TTL);
            return result;
        });
    }

    @GetMapping("/kpi")
    Map<String, Object> kpi(HttpServletRequest req,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        Actor actor = auth.current(req);
        actor.require("production.read");
        String key = "peraon:cache:production:kpi:" + (from == null ? "" : from) + ":" + (to == null ? "" : to);
        return cache.get(key, MAP_TYPE).orElseGet(() -> {
            Map<String, Object> result = service.getKpi(actor, from, to);
            cache.set(key, result, CACHE_TTL);
            return result;
        });
    }
}
