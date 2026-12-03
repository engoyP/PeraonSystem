package com.peraon.platform.analytics;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.RedisCache;
import com.peraon.platform.identity.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AnalyticsController {
    private static final Duration CACHE_TTL = Duration.ofSeconds(45);
    private final AuthService auth;
    private final Metrics metrics;
    private final RedisCache cache;

    public AnalyticsController(AuthService auth, Metrics metrics, RedisCache cache) {
        this.auth = auth;
        this.metrics = metrics;
        this.cache = cache;
    }

    @GetMapping("/api/analytics")
    public Metrics.Report report(HttpServletRequest request,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String product, @RequestParam(required = false) String category) {
        Actor actor = auth.current(request);
        actor.require("analytics.read");
        actor.require("quality.read");
        String scopePart = "ALL".equals(actor.scope())
                ? "ALL"
                : actor.scope() + ":" + actor.departmentId() + ":" + actor.id();
        String key = "peraon:cache:analytics:" + scopePart
                + ":" + (from == null ? "" : from)
                + ":" + (to == null ? "" : to)
                + ":" + (product == null ? "" : product.strip())
                + ":" + (category == null ? "" : category.strip());
        return cache.get(key, Metrics.Report.class).orElseGet(() -> {
            Metrics.Report report = metrics.query(actor, from, to, product, category, null);
            cache.set(key, report, CACHE_TTL);
            return report;
        });
    }
}
