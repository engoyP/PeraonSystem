package com.peraon.platform.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class RedisCacheTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void degradesGracefullyWhenRedisIsAbsent() {
        RedisCache cache = new RedisCache((StringRedisTemplate) null, json);

        assertEquals(Optional.empty(), cache.get("peraon:session:abc", Actor.class));
        assertDoesNotThrow(() -> cache.set("peraon:session:abc", Map.of("k", "v"), Duration.ofMinutes(5)));
        assertDoesNotThrow(() -> cache.delete("peraon:session:abc"));
        assertDoesNotThrow(() -> cache.deleteByPrefix("peraon:session:"));
        assertTrue(cache.allowRate("peraon:rate:login:1", 5, Duration.ofMinutes(1)));

        Map<String, Object> status = cache.ping();
        assertEquals(false, status.get("enabled"));
        assertEquals(false, status.get("connected"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void cachesAndRateLimitsWhenRedisIsAvailable() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);

        RedisCache cache = new RedisCache(redis, json);
        Actor actor = new Actor(1L, "admin", "管理员", null, Set.of("admin.enter"), "ALL");

        cache.set("peraon:session:hash1", actor, Duration.ofMinutes(15));
        verify(ops).set(eq("peraon:session:hash1"), any(String.class), eq(Duration.ofMinutes(15)));

        when(ops.get("peraon:session:hash1")).thenReturn(
                "{\"id\":1,\"username\":\"admin\",\"displayName\":\"管理员\",\"departmentId\":null,\"permissions\":[\"admin.enter\"],\"scope\":\"ALL\"}");
        Optional<Actor> cached = cache.get("peraon:session:hash1", Actor.class);
        assertTrue(cached.isPresent());
        assertEquals("admin", cached.get().username());
        assertTrue(cached.get().has("admin.enter"));

        when(ops.increment("peraon:rate:test")).thenReturn(1L, 2L, 3L);
        assertTrue(cache.allowRate("peraon:rate:test", 2, Duration.ofSeconds(60)));
        verify(redis).expire("peraon:rate:test", Duration.ofSeconds(60));
        assertTrue(cache.allowRate("peraon:rate:test", 2, Duration.ofSeconds(60)));
        assertFalse(cache.allowRate("peraon:rate:test", 2, Duration.ofSeconds(60)));
    }

    @Test
    void eventPublisherDegradesGracefullyWhenRabbitIsAbsent() {
        EventPublisher publisher = new EventPublisher((RabbitTemplate) null);

        assertFalse(publisher.publish("quality.ticket.created", Map.of("ticketId", 42L)));
        Map<String, Object> status = publisher.ping();
        assertEquals(false, status.get("enabled"));
        assertEquals(false, status.get("connected"));
    }
}
