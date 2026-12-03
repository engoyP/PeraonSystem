package com.peraon.platform.core;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class Audit {
    private final JdbcTemplate db;

    public Audit(JdbcTemplate db) {
        this.db = db;
    }

    public void log(Actor actor, String action, String entity, String entityId) {
        db.update("""
            INSERT INTO audit_entry (actor_id, actor_name, action, entity, entity_id)
            VALUES (?, ?, ?, ?, ?)
            """, actor.id(), actor.displayName(), action, entity, entityId);
    }
}
