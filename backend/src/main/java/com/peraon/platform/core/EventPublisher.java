package com.peraon.platform.core;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class EventPublisher {
    private static final Logger log = LoggerFactory.getLogger(EventPublisher.class);

    private final RabbitTemplate rabbit;

    @Autowired
    public EventPublisher(ObjectProvider<RabbitTemplate> rabbitProvider) {
        this(rabbitProvider == null ? null : rabbitProvider.getIfAvailable());
    }

    public EventPublisher(RabbitTemplate rabbit) {
        this.rabbit = rabbit;
    }

    public boolean publish(String routingKey, Map<String, Object> payload) {
        if (rabbit == null || routingKey == null || routingKey.isBlank()) {
            return false;
        }
        try {
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("event", routingKey);
            envelope.put("timestamp", Instant.now().toString());
            if (payload != null) {
                envelope.putAll(payload);
            }
            rabbit.convertAndSend(RabbitConfig.EXCHANGE, routingKey, envelope);
            return true;
        } catch (Exception e) {
            log.warn("RabbitMQ publish failed for routingKey={}: {}", routingKey, e.getMessage());
            return false;
        }
    }

    public Map<String, Object> ping() {
        Map<String, Object> result = new LinkedHashMap<>();
        if (rabbit == null) {
            result.put("enabled", false);
            result.put("connected", false);
            result.put("latencyMs", -1L);
            return result;
        }
        result.put("enabled", true);
        long start = System.nanoTime();
        try {
            Boolean open = rabbit.execute(channel -> channel != null && channel.isOpen());
            long latencyMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
            result.put("connected", Boolean.TRUE.equals(open));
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
