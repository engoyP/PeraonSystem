package com.peraon.platform.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class NotificationService {
    private static final Logger LOG = LoggerFactory.getLogger(NotificationService.class);

    private final NamedParameterJdbcTemplate jdbc;

    public NotificationService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void send(Long userId, String category, String title, String content, String link, String refType, Long refId) {
        if (userId == null || userId <= 0 || title == null || title.isBlank()) {
            return;
        }
        try {
            MapSqlParameterSource params = new MapSqlParameterSource()
                    .addValue("userId", userId)
                    .addValue("category", category == null ? "QUALITY" : category)
                    .addValue("title", title.length() > 200 ? title.substring(0, 200) : title)
                    .addValue("content", content)
                    .addValue("link", link)
                    .addValue("refType", refType)
                    .addValue("refId", refId);
            jdbc.update("""
                    INSERT INTO app_notification(user_id, category, title, content, link, ref_type, ref_id)
                    VALUES (:userId, :category, :title, :content, :link, :refType, :refId)
                    """, params);
        } catch (Exception e) {
            LOG.warn("Failed to insert notification for user {}: {}", userId, e.getMessage());
        }
    }

    public Map<String, Object> listForUser(Actor actor, int limit, boolean unreadOnly) {
        int safeLimit = Math.min(100, Math.max(1, limit));
        String where = unreadOnly ? "WHERE user_id = :uid AND read_at IS NULL " : "WHERE user_id = :uid ";
        List<Map<String, Object>> items = jdbc.queryForList("""
                SELECT id, category, title, content, link, ref_type, ref_id, read_at, created_at
                FROM app_notification
                """ + where + """
                 ORDER BY created_at DESC, id DESC
                LIMIT :limit
                """, Map.of("uid", actor.id(), "limit", safeLimit));
        Long unreadCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM app_notification WHERE user_id = :uid AND read_at IS NULL",
                Map.of("uid", actor.id()), Long.class);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("unreadCount", unreadCount == null ? 0L : unreadCount);
        res.put("items", items);
        return res;
    }

    public void markRead(Actor actor, long id) {
        jdbc.update("""
                UPDATE app_notification SET read_at = COALESCE(read_at, CURRENT_TIMESTAMP)
                WHERE id = :id AND user_id = :uid
                """, Map.of("id", id, "uid", actor.id()));
    }

    public int markAllRead(Actor actor) {
        return jdbc.update("""
                UPDATE app_notification SET read_at = CURRENT_TIMESTAMP
                WHERE user_id = :uid AND read_at IS NULL
                """, Map.of("uid", actor.id()));
    }
}
