package com.peraon.platform.identity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Component
class BootstrapAccounts implements ApplicationRunner {
    private final JdbcTemplate db;
    private final String bootstrapUsername;
    private final String bootstrapPassword;
    private final boolean demoEnabled;
    private final String demoPassword;

    BootstrapAccounts(JdbcTemplate db, @Value("${platform.bootstrap.username:admin}") String bootstrapUsername,
                      @Value("${platform.bootstrap.password:}") String bootstrapPassword,
                      @Value("${platform.demo.enabled:false}") boolean demoEnabled,
                      @Value("${platform.demo.password:}") String demoPassword) {
        this.db = db;
        this.bootstrapUsername = bootstrapUsername;
        this.bootstrapPassword = bootstrapPassword;
        this.demoEnabled = demoEnabled;
        this.demoPassword = demoPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments arguments) {
        db.execute(IdentityAdmin.IDENTITY_LOCK);
        if (!bootstrapPassword.isBlank() && !IdentityAdmin.hasAdministrator(db)) {
            seed(IdentityAdmin.username(bootstrapUsername), "系统管理员", null, "system-admin", bootstrapPassword);
        }
        if (demoEnabled) {
            if (demoPassword.isBlank()) {
                throw new IllegalStateException("启用示例账号时必须设置 PLATFORM_DEMO_PASSWORD");
            }
            seed("sales", "销售示例账号", "SALES", "sales", demoPassword);
            seed("production", "生产示例账号", "PRODUCTION", "production", demoPassword);
            seed("quality", "品质示例账号", "QUALITY", "quality", demoPassword);
            seed("quality2", "品质示例账号 2", "QUALITY", "quality", demoPassword);
            seed("supervisor", "销售主管示例账号", "SALES", "supervisor", demoPassword);
            seed("document-admin", "资料管理员示例账号", "QUALITY", "document-admin", demoPassword);
            seed("planner", "计划员示例账号", "PRODUCTION", "planner", demoPassword);
            seed("team-leader", "班组长示例账号", "PRODUCTION", "team-leader", demoPassword);
            seed("hr-admin", "人事示例账号", "MANAGEMENT", "hr-admin", demoPassword);
        }
        db.update("DELETE FROM app_session WHERE expires_at <= now()");
    }

    private void seed(String username, String displayName, String department, String role, String password) {
        if (Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM app_user WHERE username = ?)",
            Boolean.class, username))) {
            return;
        }
        List<Long> created = db.query("""
            INSERT INTO app_user (username, display_name, password_hash, department_id)
            VALUES (?, ?, ?, (SELECT id FROM department WHERE code = ?))
            ON CONFLICT (username) DO NOTHING RETURNING id
            """, (rs, n) -> rs.getLong("id"), username, displayName, AuthService.hashPassword(password), department);
        if (!created.isEmpty()) {
            db.update("INSERT INTO user_role (user_id, role_id) SELECT ?, id FROM access_role WHERE code = ?",
                created.getFirst(), role);
        }
    }
}
