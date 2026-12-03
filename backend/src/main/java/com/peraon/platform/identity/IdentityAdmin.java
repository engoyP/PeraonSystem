package com.peraon.platform.identity;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.HttpError;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

@Service
public class IdentityAdmin {
    static final String IDENTITY_LOCK = "SELECT pg_advisory_xact_lock(492011630001)";
    static final List<String> PERMISSIONS = List.of(
        "quality.read", "quality.report.complaint", "quality.report.internal", "quality.process", "quality.export",
        "quality.case.publish", "analytics.read", "docs.read", "docs.read.all-departments", "admin.enter", "admin.identity", "admin.dictionary",
        "admin.import", "admin.documents", "admin.knowledge", "admin.audit",
        "hr.read", "hr.read.sensitive", "hr.manage", "workforce.read", "workforce.manage",
        "production.read", "production.plan", "production.report",
        "ai.manage", "kb.manage", "ai.use");
    private static final Set<String> DICTIONARY_KINDS = Set.of("category", "severity", "workshop");
    private static final Set<String> SCOPES = Set.of("NONE", "OWN", "DEPARTMENT", "ALL");

    private static final String USER_SELECT = """
        SELECT u.id, u.username, u.display_name, u.department_id, u.active,
               ARRAY(SELECT ur.role_id FROM user_role ur WHERE ur.user_id = u.id ORDER BY ur.role_id) AS roles
        FROM app_user u
        """;
    private static final String ROLE_SELECT = """
        SELECT r.id, r.code, r.name, r.data_scope,
               ARRAY(SELECT p.permission FROM role_permission p WHERE p.role_id = r.id ORDER BY p.permission) AS permissions
        FROM access_role r
        """;
    private static final RowMapper<UserView> USER_MAPPER = (rs, n) -> new UserView(rs.getLong("id"),
        rs.getString("username"), rs.getString("display_name"), rs.getObject("department_id", Long.class),
        rs.getBoolean("active"), List.of((Long[]) rs.getArray("roles").getArray()));
    private static final RowMapper<RoleView> ROLE_MAPPER = (rs, n) -> new RoleView(rs.getLong("id"),
        rs.getString("code"), rs.getString("name"), rs.getString("data_scope"),
        Arrays.asList((String[]) rs.getArray("permissions").getArray()));
    private static final RowMapper<Department> DEPARTMENT_MAPPER = (rs, n) -> new Department(rs.getLong("id"),
        rs.getString("code"), rs.getString("name"), rs.getBoolean("active"));
    private static final RowMapper<DictionaryEntry> DICTIONARY_MAPPER = (rs, n) -> new DictionaryEntry(rs.getLong("id"),
        rs.getString("kind"), rs.getString("code"), rs.getString("label"), rs.getBoolean("active"));

    private final JdbcTemplate db;
    private final Audit audit;

    public IdentityAdmin(JdbcTemplate db, Audit audit) {
        this.db = db;
        this.audit = audit;
    }

    List<UserView> users() {
        return db.query(USER_SELECT + "ORDER BY u.username", USER_MAPPER);
    }

    @Transactional
    public UserView saveUser(Actor actor, Long id, UserInput input) {
        lockIdentityChanges();
        String username = username(input.username());
        String name = required(input.displayName(), "姓名", 100);
        boolean active = !Boolean.FALSE.equals(input.active());
        List<Long> roleIds = input.roleIds() == null ? List.of() : input.roleIds().stream().distinct().toList();
        if (roleIds.size() > 30 || roleIds.stream().anyMatch(roleId -> roleId == null || roleId <= 0)) {
            throw HttpError.bad("角色列表无效");
        }
        UserView before = id == null ? null : user(id);
        if (input.departmentId() != null && (before == null || !Objects.equals(before.departmentId(), input.departmentId()))) {
            Department department = department(input.departmentId());
            if (!department.active()) {
                throw HttpError.bad("请选择启用的部门");
            }
        }
        String passwordHash = id == null || (input.password() != null && !input.password().isEmpty())
            ? AuthService.hashPassword(input.password()) : null;
        boolean newUser = id == null;
        if (newUser) {
            id = db.queryForObject("""
                INSERT INTO app_user (username, display_name, password_hash, department_id, active)
                VALUES (?, ?, ?, ?, ?) RETURNING id
                """, Long.class, username, name, passwordHash, input.departmentId(), active);
        } else {
            db.update("""
                UPDATE app_user SET username = ?, display_name = ?, department_id = ?, active = ?,
                                    password_hash = COALESCE(?, password_hash) WHERE id = ?
                """, username, name, input.departmentId(), active, passwordHash, id);
            if (passwordHash != null || !active) {
                db.update("DELETE FROM app_session WHERE user_id = ?", id);
            }
            db.update("DELETE FROM user_role WHERE user_id = ?", id);
        }
        for (Long roleId : roleIds) {
            db.update("INSERT INTO user_role (user_id, role_id) VALUES (?, ?)", id, role(roleId).id());
        }
        requireActiveIdentityAdmin();
        audit.log(actor, newUser ? "user.create" : "user.update", "user", id.toString());
        return user(id);
    }

    List<RoleView> roles() {
        return db.query(ROLE_SELECT + "ORDER BY r.id", ROLE_MAPPER);
    }

    @Transactional
    public RoleView saveRole(Actor actor, Long id, RoleInput input) {
        lockIdentityChanges();
        String code = required(input.code(), "角色编码", 64).toLowerCase(Locale.ROOT);
        if (!code.matches("[a-z0-9][a-z0-9_-]{0,63}")) {
            throw HttpError.bad("角色编码只能包含英文字母、数字、下划线或连字符");
        }
        String name = required(input.name(), "角色名称", 100);
        String scope = required(input.scope(), "数据范围", 30).toUpperCase(Locale.ROOT);
        if (!SCOPES.contains(scope)) {
            throw HttpError.bad("数据范围无效");
        }
        List<String> grants = input.permissions() == null ? List.of() : input.permissions().stream().distinct().toList();
        if (grants.stream().anyMatch(grant -> grant == null || !PERMISSIONS.contains(grant))) {
            throw HttpError.bad("权限列表包含无效权限");
        }
        boolean hasDataScope = !scope.equals("NONE");
        if (grants.contains("quality.read") != hasDataScope) {
            throw HttpError.bad("可查看异常单的角色必须选择数据范围，其他角色使用无数据范围");
        }
        if (!hasDataScope && grants.stream().anyMatch(grant -> grant.startsWith("quality.") || grant.equals("analytics.read"))) {
            throw HttpError.bad("启用品质操作或数据分析权限时，请同时启用异常单查看权限");
        }
        if (!grants.contains("admin.enter") && grants.stream().anyMatch(grant -> grant.startsWith("admin."))) {
            throw HttpError.bad("启用管理功能权限时，请同时允许进入管理员端");
        }
        boolean newRole = id == null;
        if (newRole) {
            id = db.queryForObject("INSERT INTO access_role (code, name, data_scope) VALUES (?, ?, ?) RETURNING id",
                Long.class, code, name, scope);
        } else {
            if (!role(id).code().equals(code)) {
                throw HttpError.bad("已保存的角色编码不可更改");
            }
            db.update("UPDATE access_role SET name = ?, data_scope = ? WHERE id = ?", name, scope, id);
            db.update("DELETE FROM role_permission WHERE role_id = ?", id);
        }
        for (String grant : grants) {
            db.update("INSERT INTO role_permission (role_id, permission) VALUES (?, ?)", id, grant);
        }
        requireActiveIdentityAdmin();
        audit.log(actor, newRole ? "role.create" : "role.update", "role", id.toString());
        return role(id);
    }

    List<Department> departments() {
        return db.query("SELECT * FROM department ORDER BY id", DEPARTMENT_MAPPER);
    }

    @Transactional
    public Department saveDepartment(Actor actor, Long id, DepartmentInput input) {
        String code = identifier(input.code(), "部门编码");
        String name = required(input.name(), "部门名称", 100);
        boolean active = !Boolean.FALSE.equals(input.active());
        boolean created = id == null;
        if (created) {
            id = db.queryForObject("INSERT INTO department (code, name, active) VALUES (?, ?, ?) RETURNING id",
                Long.class, code, name, active);
        } else {
            if (!department(id).code().equals(code)) {
                throw HttpError.bad("已保存的部门编码不可更改");
            }
            db.update("UPDATE department SET name = ?, active = ? WHERE id = ?", name, active, id);
        }
        audit.log(actor, created ? "department.create" : "department.update", "department", id.toString());
        return department(id);
    }

    List<DictionaryEntry> dictionary(String kind, boolean includeDisabled) {
        if (kind == null || kind.isBlank()) {
            return db.query("SELECT * FROM dictionary_entry WHERE (? OR active) ORDER BY kind, id", DICTIONARY_MAPPER,
                includeDisabled);
        }
        validateKind(kind);
        return db.query("SELECT * FROM dictionary_entry WHERE kind = ? AND (? OR active) ORDER BY id", DICTIONARY_MAPPER,
            kind, includeDisabled);
    }

    @Transactional
    public DictionaryEntry saveDictionary(Actor actor, Long id, DictionaryInput input) {
        String kind = validateKind(input.kind());
        String code = identifier(input.code(), "字典编码");
        String label = required(input.label(), "名称", 100);
        boolean active = !Boolean.FALSE.equals(input.active());
        boolean created = id == null;
        if (created) {
            id = db.queryForObject("""
                INSERT INTO dictionary_entry (kind, code, label, active) VALUES (?, ?, ?, ?) RETURNING id
                """, Long.class, kind, code, label, active);
        } else {
            DictionaryEntry current = dictionaryEntry(id);
            if (!current.kind().equals(kind) || !current.code().equals(code)) {
                throw HttpError.bad("已保存的字典类型和编码不可更改");
            }
            db.update("UPDATE dictionary_entry SET label = ?, active = ? WHERE id = ?", label, active, id);
        }
        audit.log(actor, created ? "dictionary.create" : "dictionary.update", "dictionary", id.toString());
        return dictionaryEntry(id);
    }

    List<AuditEntry> audit(Long before, int limit) {
        if (limit < 1 || limit > 200 || (before != null && before <= 0)) {
            throw HttpError.bad("日志分页参数无效");
        }
        return db.query("SELECT * FROM audit_entry WHERE id < ? ORDER BY id DESC LIMIT ?", (rs, n) -> new AuditEntry(
            rs.getLong("id"), rs.getLong("actor_id"), rs.getString("actor_name"), rs.getString("action"),
            rs.getString("entity"), rs.getString("entity_id"), rs.getObject("created_at", OffsetDateTime.class)),
            before == null ? Long.MAX_VALUE : before, limit);
    }

    private UserView user(long id) {
        return one(USER_SELECT + "WHERE u.id = ?", USER_MAPPER, id);
    }

    private RoleView role(long id) {
        return one(ROLE_SELECT + "WHERE r.id = ?", ROLE_MAPPER, id);
    }

    private Department department(long id) {
        return one("SELECT * FROM department WHERE id = ?", DEPARTMENT_MAPPER, id);
    }

    private DictionaryEntry dictionaryEntry(long id) {
        return one("SELECT * FROM dictionary_entry WHERE id = ?", DICTIONARY_MAPPER, id);
    }

    private <T> T one(String sql, RowMapper<T> mapper, long id) {
        return db.query(sql, mapper, id).stream().findFirst().orElseThrow(HttpError::notFound);
    }

    private void lockIdentityChanges() {
        // Serialize grants so concurrent removals cannot remove the last identity administrator.
        db.execute(IDENTITY_LOCK);
    }

    private void requireActiveIdentityAdmin() {
        if (!hasAdministrator(db)) {
            throw HttpError.conflict("至少需要保留一个可登录的系统管理员");
        }
    }

    static boolean hasAdministrator(JdbcTemplate db) {
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM app_user u JOIN user_role ur ON ur.user_id = u.id
                JOIN role_permission p ON p.role_id = ur.role_id
                WHERE u.active AND p.permission IN ('admin.identity', 'admin.enter')
                GROUP BY u.id HAVING count(DISTINCT p.permission) = 2)
            """, Boolean.class));
    }

    static String username(String input) {
        String normalized = required(input, "用户名", 64).toLowerCase(Locale.ROOT);
        if (!normalized.matches("[a-z0-9][a-z0-9._-]{0,63}")) {
            throw HttpError.bad("用户名只能包含英文字母、数字、点、下划线或连字符");
        }
        return normalized;
    }

    private static String identifier(String input, String label) {
        String value = required(input, label, 64).toUpperCase(Locale.ROOT);
        if (!value.matches("[A-Z0-9][A-Z0-9_-]{0,63}")) {
            throw HttpError.bad(label + "只能包含英文字母、数字、下划线或连字符");
        }
        return value;
    }

    private static String required(String input, String label, int limit) {
        if (input == null || input.isBlank() || input.strip().length() > limit) {
            throw HttpError.bad(label + "不能为空且最多 " + limit + " 字符");
        }
        return input.strip();
    }

    private static String validateKind(String kind) {
        if (kind == null || !DICTIONARY_KINDS.contains(kind)) {
            throw HttpError.bad("字典类型无效");
        }
        return kind;
    }

    record UserView(long id, String username, String displayName, Long departmentId, boolean active, List<Long> roleIds) {}
    record UserInput(String username, String password, String displayName, Long departmentId, Boolean active,
                     List<Long> roleIds) {}
    record RoleView(long id, String code, String name, String scope, List<String> permissions) {}
    record RoleInput(String code, String name, String scope, List<String> permissions) {}
    record Department(long id, String code, String name, boolean active) {}
    record DepartmentInput(String code, String name, Boolean active) {}
    record DictionaryEntry(long id, String kind, String code, String label, boolean active) {}
    record DictionaryInput(String kind, String code, String label, Boolean active) {}
    record AuditEntry(long id, long actorId, String actorName, String action, String entity, String entityId,
                      OffsetDateTime createdAt) {}
}
