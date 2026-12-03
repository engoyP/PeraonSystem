package com.peraon.platform.workforce;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.identity.AuthService;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.csv.DuplicateHeaderMode;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class EmployeeService {
    static final Set<String> SEQUENCES = Set.of("MANAGEMENT", "TECHNICAL", "PRODUCTION", "FUNCTIONAL");
    static final Set<String> GENDERS = Set.of("M", "F");
    static final Set<String> EMPLOYMENT_TYPES = Set.of("FULL_TIME", "PROBATION", "LABOR", "INTERN");
    static final Set<String> STATUSES = Set.of("ACTIVE", "RESIGNED", "LEAVE");

    private final NamedParameterJdbcTemplate jdbc;
    private final Audit audit;

    public EmployeeService(NamedParameterJdbcTemplate jdbc, Audit audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public record PositionInput(String code, String name, Long departmentId, String sequence, Boolean active) {}
    public record EmployeeInput(String empNo, String name, String gender, Long departmentId, Long positionId,
                                String grade, Long managerId, LocalDate hireDate, LocalDate regularDate,
                                String employmentType, String status, String phone, String idLast4,
                                String emergencyContact, String emergencyPhone, String note) {}
    public record TransferInput(Long departmentId, Long positionId, String grade, Long managerId,
                                LocalDate effectiveDate, String note) {}
    public record ResignInput(LocalDate resignedOn, String note) {}
    public record AccountInput(String username, String password, List<Long> roleIds) {}
    public record ImportError(long row, String message) {}
    public record ImportResult(int inserted, int updated, List<ImportError> errors) {}

    // --- Positions ---

    public List<Map<String, Object>> listPositions(Actor actor, Long departmentId, Boolean active) {
        requireHrOrWorkforceRead(actor);
        Map<String, Object> params = new HashMap<>();
        StringBuilder sql = new StringBuilder("""
            SELECT p.id, p.code, p.name, p.department_id, d.name AS department_name, p.sequence, p.active
            FROM position p
            LEFT JOIN department d ON d.id = p.department_id
            WHERE true
            """);
        if (departmentId != null) {
            sql.append(" AND p.department_id = :departmentId");
            params.put("departmentId", departmentId);
        }
        if (active != null) {
            sql.append(" AND p.active = :active");
            params.put("active", active);
        }
        sql.append(" ORDER BY p.code, p.id");
        return jdbc.query(sql.toString(), params, (rs, n) -> positionRow(rs));
    }

    @Transactional
    public Map<String, Object> savePosition(Actor actor, Long id, PositionInput input) {
        actor.require("hr.manage");
        String code = code(input.code(), "岗位编码");
        String name = required(input.name(), "岗位名称", 100);
        String sequence = choice(input.sequence(), SEQUENCES, "岗位序列", true);
        boolean active = !Boolean.FALSE.equals(input.active());
        boolean created = id == null;
        if (created) {
            id = jdbc.queryForObject("""
                INSERT INTO position (code, name, department_id, sequence, active)
                VALUES (:code, :name, :departmentId, :sequence, :active) RETURNING id
                """, new MapSqlParameterSource()
                .addValue("code", code).addValue("name", name)
                .addValue("departmentId", input.departmentId()).addValue("sequence", sequence)
                .addValue("active", active), Long.class);
        } else {
            int updated = jdbc.update("""
                UPDATE position SET name = :name, department_id = :departmentId, sequence = :sequence, active = :active
                WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("name", name).addValue("departmentId", input.departmentId())
                .addValue("sequence", sequence).addValue("active", active).addValue("id", id));
            if (updated == 0) throw HttpError.notFound();
        }
        audit.log(actor, created ? "position.create" : "position.update", "position", id.toString());
        return jdbc.query("""
            SELECT p.id, p.code, p.name, p.department_id, d.name AS department_name, p.sequence, p.active
            FROM position p LEFT JOIN department d ON d.id = p.department_id WHERE p.id = :id
            """, Map.of("id", id), (rs, n) -> positionRow(rs)).stream().findFirst().orElseThrow(HttpError::notFound);
    }

    // --- Employees ---

    public List<Map<String, Object>> listEmployees(Actor actor, Long departmentId, Long positionId, String status,
                                                   String employmentType, String search, int limit, int offset) {
        requireHrOrWorkforceRead(actor);
        boolean sensitive = actor.has("hr.read.sensitive");
        Map<String, Object> params = new HashMap<>();
        params.put("limit", Math.min(Math.max(limit, 1), 200));
        params.put("offset", Math.max(offset, 0));
        StringBuilder sql = new StringBuilder(EMPLOYEE_SELECT + " WHERE true");
        if (departmentId != null) {
            sql.append(" AND e.department_id = :departmentId");
            params.put("departmentId", departmentId);
        }
        if (positionId != null) {
            sql.append(" AND e.position_id = :positionId");
            params.put("positionId", positionId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND e.status = :status");
            params.put("status", choice(status, STATUSES, "员工状态", true));
        }
        if (employmentType != null && !employmentType.isBlank()) {
            sql.append(" AND e.employment_type = :employmentType");
            params.put("employmentType", choice(employmentType, EMPLOYMENT_TYPES, "用工类型", true));
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND strpos(lower(concat_ws(' ', e.emp_no, e.name, e.grade, d.name, p.name)), lower(:search)) > 0");
            params.put("search", search.strip());
        }
        sql.append(" ORDER BY e.emp_no, e.id LIMIT :limit OFFSET :offset");
        return jdbc.query(sql.toString(), params, (rs, n) -> employeeRow(rs, sensitive));
    }

    public Map<String, Object> getEmployee(Actor actor, long id) {
        requireHrOrWorkforceRead(actor);
        boolean sensitive = actor.has("hr.read.sensitive");
        Map<String, Object> row = jdbc.query(EMPLOYEE_SELECT + " WHERE e.id = :id",
            Map.of("id", id), (rs, n) -> employeeRow(rs, sensitive))
            .stream().findFirst().orElseThrow(HttpError::notFound);
        List<Map<String, Object>> changes = jdbc.query("""
            SELECT c.id, c.change_type, c.effective_date, c.detail, c.note, c.actor_id,
                   u.display_name AS actor_name, c.created_at
            FROM employee_change c
            LEFT JOIN app_user u ON u.id = c.actor_id
            WHERE c.employee_id = :id
            ORDER BY c.id DESC
            """, Map.of("id", id), (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("changeType", rs.getString("change_type"));
            m.put("effectiveDate", rs.getObject("effective_date", LocalDate.class));
            m.put("detail", rs.getString("detail"));
            m.put("note", rs.getString("note"));
            m.put("actorId", rs.getObject("actor_id", Long.class));
            m.put("actorName", rs.getString("actor_name"));
            m.put("createdAt", rs.getObject("created_at", OffsetDateTime.class));
            return m;
        });
        List<Map<String, Object>> skills = jdbc.query("""
            SELECT es.skill_id, s.code, s.name, s.category, s.cert_required, es.level, es.certified_at, es.expires_at
            FROM employee_skill es
            JOIN skill s ON s.id = es.skill_id
            WHERE es.employee_id = :id
            ORDER BY s.code
            """, Map.of("id", id), (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("skillId", rs.getLong("skill_id"));
            m.put("code", rs.getString("code"));
            m.put("name", rs.getString("name"));
            m.put("category", rs.getString("category"));
            m.put("certRequired", rs.getBoolean("cert_required"));
            m.put("level", rs.getInt("level"));
            m.put("certifiedAt", rs.getObject("certified_at", LocalDate.class));
            m.put("expiresAt", rs.getObject("expires_at", LocalDate.class));
            return m;
        });
        row.put("changes", changes);
        row.put("skills", skills);
        return row;
    }

    @Transactional
    public Map<String, Object> createEmployee(Actor actor, EmployeeInput input) {
        actor.require("hr.manage");
        String empNo = code(input.empNo(), "工号");
        String name = required(input.name(), "姓名", 100);
        String gender = choice(input.gender(), GENDERS, "性别", false);
        String empType = choice(input.employmentType() == null ? "FULL_TIME" : input.employmentType(),
            EMPLOYMENT_TYPES, "用工类型", true);
        LocalDate hireDate = input.hireDate() == null ? LocalDate.now() : input.hireDate();
        String idLast4 = normalizeIdLast4(input.idLast4());
        Long id = jdbc.queryForObject("""
            INSERT INTO employee (emp_no, name, gender, department_id, position_id, grade, manager_id,
                hire_date, regular_date, employment_type, status, phone, id_last4, emergency_contact, emergency_phone)
            VALUES (:empNo, :name, :gender, :departmentId, :positionId, :grade, :managerId,
                :hireDate, :regularDate, :employmentType, 'ACTIVE', :phone, :idLast4, :emergencyContact, :emergencyPhone)
            RETURNING id
            """, new MapSqlParameterSource()
            .addValue("empNo", empNo).addValue("name", name).addValue("gender", gender)
            .addValue("departmentId", input.departmentId()).addValue("positionId", input.positionId())
            .addValue("grade", optional(input.grade(), 40)).addValue("managerId", input.managerId())
            .addValue("hireDate", hireDate).addValue("regularDate", input.regularDate())
            .addValue("employmentType", empType).addValue("phone", optional(input.phone(), 30))
            .addValue("idLast4", idLast4)
            .addValue("emergencyContact", optional(input.emergencyContact(), 80))
            .addValue("emergencyPhone", optional(input.emergencyPhone(), 30)), Long.class);
        logChange(id, "ONBOARD", hireDate, "入职：" + empNo + " " + name, input.note(), actor.id());
        audit.log(actor, "employee.onboard", "employee", id.toString());
        return getEmployee(actor, id);
    }

    @Transactional
    public Map<String, Object> updateEmployee(Actor actor, long id, EmployeeInput input) {
        actor.require("hr.manage");
        if (!existsEmployee(id)) throw HttpError.notFound();
        String name = required(input.name(), "姓名", 100);
        String gender = choice(input.gender(), GENDERS, "性别", false);
        String empType = choice(input.employmentType() == null ? "FULL_TIME" : input.employmentType(),
            EMPLOYMENT_TYPES, "用工类型", true);
        String status = choice(input.status() == null ? "ACTIVE" : input.status(), STATUSES, "员工状态", true);
        String idLast4 = normalizeIdLast4(input.idLast4());
        jdbc.update("""
            UPDATE employee SET name = :name, gender = :gender, department_id = :departmentId,
                position_id = :positionId, grade = :grade, manager_id = :managerId,
                hire_date = COALESCE(:hireDate, hire_date), regular_date = :regularDate,
                employment_type = :employmentType, status = :status,
                phone = :phone, id_last4 = :idLast4,
                emergency_contact = :emergencyContact, emergency_phone = :emergencyPhone,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :id
            """, new MapSqlParameterSource()
            .addValue("id", id).addValue("name", name).addValue("gender", gender)
            .addValue("departmentId", input.departmentId()).addValue("positionId", input.positionId())
            .addValue("grade", optional(input.grade(), 40)).addValue("managerId", input.managerId())
            .addValue("hireDate", input.hireDate()).addValue("regularDate", input.regularDate())
            .addValue("employmentType", empType).addValue("status", status)
            .addValue("phone", optional(input.phone(), 30)).addValue("idLast4", idLast4)
            .addValue("emergencyContact", optional(input.emergencyContact(), 80))
            .addValue("emergencyPhone", optional(input.emergencyPhone(), 30)));
        logChange(id, "UPDATE", LocalDate.now(), "更新档案信息", input.note(), actor.id());
        audit.log(actor, "employee.update", "employee", Long.toString(id));
        return getEmployee(actor, id);
    }

    @Transactional
    public Map<String, Object> transferEmployee(Actor actor, long id, TransferInput input) {
        actor.require("hr.manage");
        if (!existsEmployee(id)) throw HttpError.notFound();
        LocalDate effective = input.effectiveDate() == null ? LocalDate.now() : input.effectiveDate();
        jdbc.update("""
            UPDATE employee SET department_id = COALESCE(:departmentId, department_id),
                position_id = COALESCE(:positionId, position_id),
                grade = COALESCE(:grade, grade),
                manager_id = COALESCE(:managerId, manager_id),
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :id
            """, new MapSqlParameterSource()
            .addValue("id", id).addValue("departmentId", input.departmentId())
            .addValue("positionId", input.positionId())
            .addValue("grade", optional(input.grade(), 40))
            .addValue("managerId", input.managerId()));
        String detail = "调岗/调动：部门=" + input.departmentId() + ", 岗位=" + input.positionId()
            + (input.grade() != null ? ", 职级=" + input.grade() : "");
        logChange(id, "TRANSFER", effective, detail, input.note(), actor.id());
        audit.log(actor, "employee.transfer", "employee", Long.toString(id));
        return getEmployee(actor, id);
    }

    @Transactional
    public Map<String, Object> resignEmployee(Actor actor, long id, ResignInput input) {
        actor.require("hr.manage");
        LocalDate resignedOn = input != null && input.resignedOn() != null ? input.resignedOn() : LocalDate.now();
        List<Long> userIds = jdbc.queryForList("SELECT user_id FROM employee WHERE id = :id", Map.of("id", id), Long.class);
        if (userIds.isEmpty()) throw HttpError.notFound();
        jdbc.update("""
            UPDATE employee SET status = 'RESIGNED', resigned_on = :resignedOn, updated_at = CURRENT_TIMESTAMP
            WHERE id = :id
            """, Map.of("id", id, "resignedOn", resignedOn));
        Long userId = userIds.getFirst();
        if (userId != null) {
            jdbc.update("UPDATE app_user SET active = false WHERE id = :userId", Map.of("userId", userId));
            jdbc.update("DELETE FROM app_session WHERE user_id = :userId", Map.of("userId", userId));
        }
        logChange(id, "RESIGN", resignedOn, "办理离职", input == null ? null : input.note(), actor.id());
        audit.log(actor, "employee.resign", "employee", Long.toString(id));
        return getEmployee(actor, id);
    }

    @Transactional
    public Map<String, Object> createAccount(Actor actor, long id, AccountInput input) {
        actor.require("hr.manage");
        List<Map<String, Object>> found = jdbc.queryForList(
            "SELECT id, name, department_id, user_id, status FROM employee WHERE id = :id", Map.of("id", id));
        if (found.isEmpty()) throw HttpError.notFound();
        Map<String, Object> emp = found.getFirst();
        if (emp.get("user_id") != null) {
            throw HttpError.conflict("该员工已关联登录账号");
        }
        if ("RESIGNED".equals(emp.get("status"))) {
            throw HttpError.bad("离职员工不能开通登录账号");
        }
        String username = required(input.username(), "用户名", 64).toLowerCase(Locale.ROOT);
        if (!username.matches("[a-z0-9][a-z0-9._-]{0,63}")) {
            throw HttpError.bad("用户名只能包含英文字母、数字、点、下划线或连字符");
        }
        String passwordHash = AuthService.hashPassword(input.password());
        Long userId = jdbc.queryForObject("""
            INSERT INTO app_user (username, display_name, password_hash, department_id, active)
            VALUES (:username, :displayName, :passwordHash, :departmentId, true) RETURNING id
            """, new MapSqlParameterSource()
            .addValue("username", username)
            .addValue("displayName", emp.get("name"))
            .addValue("passwordHash", passwordHash)
            .addValue("departmentId", emp.get("department_id")), Long.class);
        List<Long> roleIds = input.roleIds() == null ? List.of() : input.roleIds().stream().distinct().toList();
        for (Long roleId : roleIds) {
            jdbc.update("INSERT INTO user_role (user_id, role_id) VALUES (:userId, :roleId) ON CONFLICT DO NOTHING",
                Map.of("userId", userId, "roleId", roleId));
        }
        jdbc.update("UPDATE employee SET user_id = :userId, updated_at = CURRENT_TIMESTAMP WHERE id = :id",
            Map.of("userId", userId, "id", id));
        logChange(id, "ACCOUNT", LocalDate.now(), "开通登录账号：" + username, null, actor.id());
        audit.log(actor, "employee.account", "employee", Long.toString(id));
        return getEmployee(actor, id);
    }

    @Transactional
    public ImportResult importCsv(Actor actor, MultipartFile file) {
        actor.require("hr.manage");
        if (file == null || file.isEmpty()) throw HttpError.bad("请选择有内容的 CSV 文件");
        if (file.getSize() > 5_000_000) throw HttpError.bad("CSV 文件最大为 5 MB");
        var format = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setIgnoreEmptyLines(true)
            .setDuplicateHeaderMode(DuplicateHeaderMode.DISALLOW).get();
        var utf8 = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        List<ImportError> errors = new ArrayList<>();
        int inserted = 0;
        int updated = 0;
        try (var reader = new BufferedReader(new InputStreamReader(file.getInputStream(), utf8))) {
            reader.mark(1);
            if (reader.read() != '\uFEFF') reader.reset();
            try (CSVParser parser = format.parse(reader)) {
                if (!parser.getHeaderMap().keySet().containsAll(Set.of("empNo", "name"))) {
                    throw HttpError.bad("CSV 必须包含 empNo,name 列");
                }
                for (CSVRecord record : parser) {
                    long rowNum = record.getRecordNumber() + 1;
                    try {
                        String empNo = code(cell(record, "empNo"), "工号");
                        String name = required(cell(record, "name"), "姓名", 100);
                        String gender = choice(cell(record, "gender"), GENDERS, "性别", false);
                        Long deptId = resolveByCode("department", cell(record, "departmentCode"));
                        Long posId = resolveByCode("position", cell(record, "positionCode"));
                        String grade = optional(cell(record, "grade"), 40);
                        String hireStr = cell(record, "hireDate");
                        LocalDate hireDate = (hireStr == null || hireStr.isBlank()) ? LocalDate.now() : LocalDate.parse(hireStr.strip());
                        String empType = choice(cell(record, "employmentType") == null ? "FULL_TIME" : cell(record, "employmentType"),
                            EMPLOYMENT_TYPES, "用工类型", true);
                        String phone = optional(cell(record, "phone"), 30);
                        String idLast4 = normalizeIdLast4(cell(record, "idLast4"));

                        List<Long> existing = jdbc.queryForList("SELECT id FROM employee WHERE emp_no = :empNo",
                            Map.of("empNo", empNo), Long.class);
                        if (existing.isEmpty()) {
                            Long id = jdbc.queryForObject("""
                                INSERT INTO employee (emp_no, name, gender, department_id, position_id, grade,
                                    hire_date, employment_type, status, phone, id_last4)
                                VALUES (:empNo, :name, :gender, :deptId, :posId, :grade,
                                    :hireDate, :empType, 'ACTIVE', :phone, :idLast4) RETURNING id
                                """, new MapSqlParameterSource()
                                .addValue("empNo", empNo).addValue("name", name).addValue("gender", gender)
                                .addValue("deptId", deptId).addValue("posId", posId).addValue("grade", grade)
                                .addValue("hireDate", hireDate).addValue("empType", empType)
                                .addValue("phone", phone).addValue("idLast4", idLast4), Long.class);
                            logChange(id, "IMPORT", hireDate, "CSV 导入入职", null, actor.id());
                            inserted++;
                        } else {
                            Long id = existing.getFirst();
                            jdbc.update("""
                                UPDATE employee SET name = :name, gender = COALESCE(:gender, gender),
                                    department_id = COALESCE(:deptId, department_id),
                                    position_id = COALESCE(:posId, position_id),
                                    grade = COALESCE(:grade, grade),
                                    employment_type = :empType,
                                    phone = COALESCE(:phone, phone),
                                    id_last4 = COALESCE(:idLast4, id_last4),
                                    updated_at = CURRENT_TIMESTAMP
                                WHERE id = :id
                                """, new MapSqlParameterSource()
                                .addValue("id", id).addValue("name", name).addValue("gender", gender)
                                .addValue("deptId", deptId).addValue("posId", posId).addValue("grade", grade)
                                .addValue("empType", empType).addValue("phone", phone).addValue("idLast4", idLast4));
                            logChange(id, "IMPORT", LocalDate.now(), "CSV 导入更新", null, actor.id());
                            updated++;
                        }
                    } catch (Exception ex) {
                        errors.add(new ImportError(rowNum, ex.getMessage()));
                    }
                }
            }
        } catch (HttpError ex) {
            throw ex;
        } catch (IOException | UncheckedIOException | IllegalArgumentException ex) {
            throw HttpError.bad("无法解析 CSV，请检查 UTF-8 编码、表头和引号");
        }
        audit.log(actor, "employee.import", "employee", inserted + "/" + updated + "/" + errors.size());
        return new ImportResult(inserted, updated, errors);
    }

    public byte[] exportCsv(Actor actor, Long departmentId, String status) {
        actor.require("hr.read");
        List<Map<String, Object>> rows = listEmployees(actor, departmentId, null, status, null, null, 200, 0);
        StringWriter out = new StringWriter();
        try (CSVPrinter printer = new CSVPrinter(out, CSVFormat.DEFAULT.builder()
            .setHeader("empNo", "name", "gender", "department", "position", "grade", "hireDate",
                "employmentType", "status", "phone", "idLast4").get())) {
            for (Map<String, Object> r : rows) {
                printer.printRecord(r.get("empNo"), r.get("name"), r.get("gender"), r.get("departmentName"),
                    r.get("positionName"), r.get("grade"), r.get("hireDate"), r.get("employmentType"),
                    r.get("status"), r.get("phone"), r.get("idLast4"));
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return ("\uFEFF" + out).getBytes(StandardCharsets.UTF_8);
    }

    // --- Masking & Helpers ---

    public static String maskPhone(String phone, boolean sensitive) {
        if (phone == null || phone.isBlank()) return null;
        if (sensitive) return phone;
        String digits = phone.strip();
        if (digits.length() < 7) return "***";
        return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 4);
    }

    public static String maskIdLast4(String idLast4, boolean sensitive) {
        if (idLast4 == null || idLast4.isBlank()) return null;
        return sensitive ? idLast4 : "****";
    }

    static void requireHrOrWorkforceRead(Actor actor) {
        if (!actor.has("hr.read") && !actor.has("workforce.read")) {
            throw HttpError.forbidden();
        }
    }

    private boolean existsEmployee(long id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM employee WHERE id = :id)",
            Map.of("id", id), Boolean.class));
    }

    private Long resolveByCode(String table, String code) {
        if (code == null || code.isBlank()) return null;
        List<Long> ids = jdbc.queryForList("SELECT id FROM " + table + " WHERE code = :code",
            Map.of("code", code.strip().toUpperCase(Locale.ROOT)), Long.class);
        if (ids.isEmpty()) throw HttpError.bad("找不到编码为 " + code + " 的记录");
        return ids.getFirst();
    }

    private void logChange(long employeeId, String changeType, LocalDate effectiveDate, String detail, String note, long actorId) {
        jdbc.update("""
            INSERT INTO employee_change (employee_id, change_type, effective_date, detail, note, actor_id)
            VALUES (:employeeId, :changeType, :effectiveDate, :detail, :note, :actorId)
            """, new MapSqlParameterSource()
            .addValue("employeeId", employeeId).addValue("changeType", changeType)
            .addValue("effectiveDate", effectiveDate).addValue("detail", detail)
            .addValue("note", optional(note, 300)).addValue("actorId", actorId));
    }

    private static final String EMPLOYEE_SELECT = """
        SELECT e.*, d.name AS department_name, p.code AS position_code, p.name AS position_name,
               m.name AS manager_name, u.username AS username
        FROM employee e
        LEFT JOIN department d ON d.id = e.department_id
        LEFT JOIN position p ON p.id = e.position_id
        LEFT JOIN employee m ON m.id = e.manager_id
        LEFT JOIN app_user u ON u.id = e.user_id
        """;

    private static Map<String, Object> positionRow(ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("code", rs.getString("code"));
        m.put("name", rs.getString("name"));
        m.put("departmentId", rs.getObject("department_id", Long.class));
        m.put("departmentName", rs.getString("department_name"));
        m.put("sequence", rs.getString("sequence"));
        m.put("active", rs.getBoolean("active"));
        return m;
    }

    private static Map<String, Object> employeeRow(ResultSet rs, boolean sensitive) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("empNo", rs.getString("emp_no"));
        m.put("name", rs.getString("name"));
        m.put("gender", rs.getString("gender"));
        m.put("departmentId", rs.getObject("department_id", Long.class));
        m.put("departmentName", rs.getString("department_name"));
        m.put("positionId", rs.getObject("position_id", Long.class));
        m.put("positionCode", rs.getString("position_code"));
        m.put("positionName", rs.getString("position_name"));
        m.put("grade", rs.getString("grade"));
        m.put("managerId", rs.getObject("manager_id", Long.class));
        m.put("managerName", rs.getString("manager_name"));
        m.put("hireDate", rs.getObject("hire_date", LocalDate.class));
        m.put("regularDate", rs.getObject("regular_date", LocalDate.class));
        m.put("employmentType", rs.getString("employment_type"));
        m.put("status", rs.getString("status"));
        m.put("phone", maskPhone(rs.getString("phone"), sensitive));
        m.put("idLast4", maskIdLast4(rs.getString("id_last4"), sensitive));
        m.put("emergencyContact", rs.getString("emergency_contact"));
        m.put("emergencyPhone", maskPhone(rs.getString("emergency_phone"), sensitive));
        m.put("userId", rs.getObject("user_id", Long.class));
        m.put("username", rs.getString("username"));
        m.put("resignedOn", rs.getObject("resigned_on", LocalDate.class));
        return m;
    }

    private static String normalizeIdLast4(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.strip().toUpperCase(Locale.ROOT);
        if (!s.matches("^[0-9]{3}[0-9X]$")) {
            throw HttpError.bad("身份证后 4 位格式不正确");
        }
        return s;
    }

    private static String cell(CSVRecord record, String col) {
        if (!record.isMapped(col) || !record.isSet(col)) return null;
        String v = record.get(col);
        return v == null || v.isBlank() ? null : v.strip();
    }

    static String code(String raw, String label) {
        String v = required(raw, label, 64).toUpperCase(Locale.ROOT);
        if (!v.matches("[A-Z0-9][A-Z0-9_-]{0,63}")) {
            throw HttpError.bad(label + "只能包含英文字母、数字、下划线或连字符");
        }
        return v;
    }

    static String required(String raw, String label, int max) {
        if (raw == null || raw.isBlank() || raw.strip().length() > max) {
            throw HttpError.bad(label + "不能为空且最多 " + max + " 字符");
        }
        return raw.strip();
    }

    static String optional(String raw, int max) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.strip();
        if (s.length() > max) throw HttpError.bad("字段长度不能超过 " + max + " 字符");
        return s;
    }

    static String choice(String raw, Set<String> allowed, String label, boolean required) {
        if (raw == null || raw.isBlank()) {
            if (required) throw HttpError.bad(label + "不能为空");
            return null;
        }
        String v = raw.strip().toUpperCase(Locale.ROOT);
        if (!allowed.contains(v)) throw HttpError.bad(label + "无效：" + raw);
        return v;
    }
}
