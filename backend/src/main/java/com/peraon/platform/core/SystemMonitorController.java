package com.peraon.platform.core;

import com.peraon.platform.identity.AuthService;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/system")
public class SystemMonitorController {
    private final AuthService auth;
    private final RedisCache cache;
    private final EventPublisher events;
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;

    public SystemMonitorController(AuthService auth, RedisCache cache, EventPublisher events,
                                   JdbcTemplate jdbc, DataSource dataSource) {
        this.auth = auth;
        this.cache = cache;
        this.events = events;
        this.jdbc = jdbc;
        this.dataSource = dataSource;
    }

    @GetMapping("/metrics")
    public Map<String, Object> metrics(HttpServletRequest req) {
        Actor actor = auth.current(req);
        actor.require("admin.enter");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("timestamp", Instant.now().toString());
        result.put("jvm", jvmStats());
        result.put("database", databaseStats());
        result.put("redis", cache.ping());
        result.put("rabbitmq", rabbitStats());
        result.put("ai", aiStats());
        return result;
    }

    private Map<String, Object> jvmStats() {
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long usedMb = heap.getUsed() / (1024 * 1024);
        long maxMb = Math.max(1L, heap.getMax() / (1024 * 1024));
        int usagePct = (int) Math.min(100, Math.round(usedMb * 100.0 / maxMb));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("javaVersion", System.getProperty("java.version"));
        m.put("uptimeSeconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000L);
        m.put("heapUsedMb", usedMb);
        m.put("heapMaxMb", maxMb);
        m.put("heapUsagePct", usagePct);
        m.put("threadCount", ManagementFactory.getThreadMXBean().getThreadCount());
        m.put("processors", Runtime.getRuntime().availableProcessors());
        return m;
    }

    private Map<String, Object> databaseStats() {
        Map<String, Object> m = new LinkedHashMap<>();
        long start = System.nanoTime();
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            m.put("connected", true);
            m.put("latencyMs", Math.max(0L, (System.nanoTime() - start) / 1_000_000L));
        } catch (Exception e) {
            m.put("connected", false);
            m.put("latencyMs", -1L);
            m.put("error", e.getMessage());
            return m;
        }

        if (dataSource instanceof HikariDataSource hikari) {
            HikariPoolMXBean pool = hikari.getHikariPoolMXBean();
            if (pool != null) {
                m.put("poolActive", pool.getActiveConnections());
                m.put("poolIdle", pool.getIdleConnections());
                m.put("poolTotal", pool.getTotalConnections());
                m.put("poolMax", hikari.getMaximumPoolSize());
            }
        }

        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("employees", safeCount("SELECT COUNT(*) FROM employee"));
        counts.put("plans", safeCount("SELECT COUNT(*) FROM production_plan"));
        counts.put("tickets", safeCount("SELECT COUNT(*) FROM quality_ticket"));
        counts.put("kbChunks", safeCount("SELECT COUNT(*) FROM ai_kb_chunk"));
        counts.put("aiCalls", safeCount("SELECT COUNT(*) FROM ai_call_log"));
        m.put("tableCounts", counts);
        return m;
    }

    private long safeCount(String sql) {
        try {
            Long c = jdbc.queryForObject(sql, Long.class);
            return c == null ? 0L : c;
        } catch (Exception e) {
            return 0L;
        }
    }

    private Map<String, Object> rabbitStats() {
        Map<String, Object> m = new LinkedHashMap<>(events.ping());
        m.put("exchange", RabbitConfig.EXCHANGE);
        m.put("queues", List.of(
                RabbitConfig.QUEUE_QUALITY_NOTIFY,
                RabbitConfig.QUEUE_KB_INDEX
        ));
        return m;
    }

    private Map<String, Object> aiStats() {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            Map<String, Object> summary = jdbc.queryForMap("""
                SELECT COUNT(*) AS total_calls,
                       COALESCE(SUM(CASE WHEN status = 'OK' THEN 1 ELSE 0 END), 0) AS ok_calls,
                       COALESCE(ROUND(AVG(latency_ms)), 0) AS avg_latency_ms,
                       COALESCE(SUM(COALESCE(prompt_tokens, 0) + COALESCE(completion_tokens, 0)), 0) AS total_tokens
                FROM ai_call_log
                WHERE created_at >= NOW() - INTERVAL '7 days'
                """);
            long total = ((Number) summary.get("total_calls")).longValue();
            long ok = ((Number) summary.get("ok_calls")).longValue();
            m.put("calls7d", total);
            m.put("successRate7d", total == 0 ? 100.0 : Math.round(ok * 1000.0 / total) / 10.0);
            m.put("avgLatencyMs7d", ((Number) summary.get("avg_latency_ms")).longValue());
            m.put("totalTokens7d", ((Number) summary.get("total_tokens")).longValue());

            List<Map<String, Object>> daily = jdbc.queryForList("""
                SELECT TO_CHAR(created_at AT TIME ZONE 'Asia/Shanghai', 'MM-DD') AS day,
                       COUNT(*) AS calls,
                       COALESCE(SUM(CASE WHEN status <> 'OK' THEN 1 ELSE 0 END), 0) AS errors,
                       COALESCE(ROUND(AVG(latency_ms)), 0) AS avg_latency_ms
                FROM ai_call_log
                WHERE created_at >= NOW() - INTERVAL '7 days'
                GROUP BY 1
                ORDER BY 1
                """);
            m.put("dailyTrend", daily);

            Long activeRoutes = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM ai_route WHERE primary_model_id IS NOT NULL", Long.class);
            m.put("activeRoutes", activeRoutes == null ? 0L : activeRoutes);
        } catch (Exception e) {
            m.put("calls7d", 0L);
            m.put("successRate7d", 100.0);
            m.put("avgLatencyMs7d", 0L);
            m.put("totalTokens7d", 0L);
            m.put("dailyTrend", List.of());
            m.put("activeRoutes", 0L);
        }
        return m;
    }
}
