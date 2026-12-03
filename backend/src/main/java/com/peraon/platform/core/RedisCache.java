package com.peraon.platform.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class RedisCache {
    private static final Logger log = LoggerFactory.getLogger(RedisCache.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    @Autowired
    public RedisCache(ObjectProvider<StringRedisTemplate> redisProvider, ObjectMapper json) {
        this(redisProvider == null ? null : redisProvider.getIfAvailable(), json);
    }

    public RedisCache(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    public <T> Optional<T> get(String key, Class<T> type) {
        if (redis == null || key == null) {
            return Optional.empty();
        }
        try {
            String raw = redis.opsForValue().get(key);
            if (raw == null) {
                return Optional.empty();
            }
            return Optional.of(json.readValue(raw, type));
        } catch (Exception e) {
            log.warn("Redis get failed for key={}: {}", key, e.getMessage());
            return Optional.empty();
        }
    }

    public <T> Optional<T> get(String key, TypeReference<T> typeRef) {
        if (redis == null || key == null) {
            return Optional.empty();
        }
        try {
            String raw = redis.opsForValue().get(key);
            if (raw == null) {
                return Optional.empty();
            }
            return Optional.of(json.readValue(raw, typeRef));
        } catch (Exception e) {
            log.warn("Redis get failed for key={}: {}", key, e.getMessage());
            return Optional.empty();
        }
    }

    public void set(String key, Object value, Duration ttl) {
        if (redis == null || key == null || value == null) {
            return;
        }
        try {
            String serialized = json.writeValueAsString(value);
            if (ttl != null && !ttl.isZero() && !ttl.isNegative()) {
                redis.opsForValue().set(key, serialized, ttl);
            } else {
                redis.opsForValue().set(key, serialized);
            }
        } catch (Exception e) {
            log.warn("Redis set failed for key={}: {}", key, e.getMessage());
        }
    }

    public void delete(String key) {
        if (redis == null || key == null) {
            return;
        }
        try {
            redis.delete(key);
        } catch (Exception e) {
            log.warn("Redis delete failed for key={}: {}", key, e.getMessage());
        }
    }

    public void deleteByPrefix(String prefix) {
        if (redis == null || prefix == null || prefix.isEmpty()) {
            return;
        }
        try {
            ScanOptions options = ScanOptions.scanOptions().match(prefix + "*").count(200).build();
            List<String> keys = new ArrayList<>();
            try (Cursor<String> cursor = redis.scan(options)) {
                while (cursor.hasNext()) {
                    keys.add(cursor.next());
                }
            }
            if (!keys.isEmpty()) {
                redis.delete(keys);
            }
        } catch (Exception e) {
            log.warn("Redis deleteByPrefix failed for prefix={}: {}", prefix, e.getMessage());
        }
    }

    public boolean allowRate(String key, int maxRequests, Duration window) {
        if (redis == null || key == null || maxRequests <= 0) {
            return true;
        }
        try {
            Long count = redis.opsForValue().increment(key);
            if (count == null) {
                return true;
            }
            if (count == 1L && window != null && !window.isZero() && !window.isNegative()) {
                redis.expire(key, window);
            }
            return count <= maxRequests;
        } catch (Exception e) {
            log.warn("Redis allowRate failed for key={}: {}", key, e.getMessage());
            return true;
        }
    }

    public Map<String, Object> ping() {
        Map<String, Object> result = new LinkedHashMap<>();
        if (redis == null) {
            result.put("enabled", false);
            result.put("connected", false);
            result.put("latencyMs", -1L);
            return result;
        }
        result.put("enabled", true);
        long start = System.nanoTime();
        try {
            String pong = redis.execute((RedisConnection connection) -> connection.ping());
            long latencyMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
            result.put("connected", "PONG".equalsIgnoreCase(pong));
            result.put("latencyMs", latencyMs);
        } catch (Exception e) {
            long latencyMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
            result.put("connected", false);
            result.put("latencyMs", latencyMs);
            result.put("error", e.getMessage());
        }
        return result;
    }
}
