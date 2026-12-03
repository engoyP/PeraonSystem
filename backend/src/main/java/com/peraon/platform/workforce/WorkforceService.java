package com.peraon.platform.workforce;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.HttpError;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkforceService {
    private final NamedParameterJdbcTemplate jdbc;
    private final Audit audit;

    public WorkforceService(NamedParameterJdbcTemplate jdbc, Audit audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public record TeamInput(String code, String name, String workshop, Long leaderId, Boolean active) {}
    public record TeamMemberInput(long employeeId, String position) {}
    public record RosterInput(LocalDate workDate, long teamId, String shiftCode, Long workCenterId, String note) {}
    public record CopyWeekInput(LocalDate sourceWeekStart, LocalDate targetWeekStart) {}
    public record SkillInput(String code, String name, String category, Boolean certRequired) {}
    public record EmployeeSkillInput(long skillId, int level, LocalDate certifiedAt, LocalDate expiresAt) {}

    public record RosterConflict(String type, LocalDate workDate, String shiftCode, Long teamId, Long employeeId,
                                 Long workCenterId, String requiredSkill, String message) {}

    // --- Teams ---

    public List<Map<String, Object>> listTeams(Actor actor) {
        actor.require("workforce.read");
        List<Map<String, Object>> teams = jdbc.query("""
            SELECT t.id, t.code, t.name, t.workshop, t.leader_id, l.name AS leader_name, t.active
            FROM team t
            LEFT JOIN employee l ON l.id = t.leader_id
            ORDER BY t.code, t.id
            """, Map.of(), (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("code", rs.getString("code"));
            m.put("name", rs.getString("name"));
            m.put("workshop", rs.getString("workshop"));
            m.put("leaderId", rs.getObject("leader_id", Long.class));
            m.put("leaderName", rs.getString("leader_name"));
            m.put("active", rs.getBoolean("active"));
            m.put("members", new ArrayList<Map<String, Object>>());
            return m;
        });
        Map<Long, List<Map<String, Object>>> byTeam = new HashMap<>();
        for (Map<String, Object> t : teams) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> members = (List<Map<String, Object>>) t.get("members");
            byTeam.put((Long) t.get("id"), members);
        }
        jdbc.query("""
            SELECT tm.team_id, tm.employee_id, tm.position, e.emp_no, e.name, e.status
            FROM team_member tm
            JOIN employee e ON e.id = tm.employee_id
            ORDER BY e.emp_no
            """, Map.of(), rs -> {
            List<Map<String, Object>> list = byTeam.get(rs.getLong("team_id"));
            if (list != null) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("employeeId", rs.getLong("employee_id"));
                m.put("empNo", rs.getString("emp_no"));
                m.put("name", rs.getString("name"));
                m.put("position", rs.getString("position"));
                m.put("status", rs.getString("status"));
                list.add(m);
            }
        });
        return teams;
    }

    @Transactional
    public Map<String, Object> saveTeam(Actor actor, Long id, TeamInput input) {
        actor.require("workforce.manage");
        String code = EmployeeService.code(input.code(), "班组编码");
        String name = EmployeeService.required(input.name(), "班组名称", 100);
        String workshop = EmployeeService.optional(input.workshop(), 64);
        boolean active = !Boolean.FALSE.equals(input.active());
        boolean created = id == null;
        if (created) {
            id = jdbc.queryForObject("""
                INSERT INTO team (code, name, workshop, leader_id, active)
                VALUES (:code, :name, :workshop, :leaderId, :active) RETURNING id
                """, new MapSqlParameterSource()
                .addValue("code", code).addValue("name", name).addValue("workshop", workshop)
                .addValue("leaderId", input.leaderId()).addValue("active", active), Long.class);
        } else {
            int updated = jdbc.update("""
                UPDATE team SET name = :name, workshop = :workshop, leader_id = :leaderId, active = :active
                WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("name", name).addValue("workshop", workshop)
                .addValue("leaderId", input.leaderId()).addValue("active", active).addValue("id", id));
            if (updated == 0) throw HttpError.notFound();
        }
        audit.log(actor, created ? "team.create" : "team.update", "team", id.toString());
        long finalId = id;
        return listTeams(actor).stream().filter(t -> finalId == (Long) t.get("id")).findFirst().orElseThrow(HttpError::notFound);
    }

    @Transactional
    public Map<String, Object> setTeamMembers(Actor actor, long teamId, List<TeamMemberInput> members) {
        actor.require("workforce.manage");
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM team WHERE id = :id)",
            Map.of("id", teamId), Boolean.class))) {
            throw HttpError.notFound();
        }
        jdbc.update("DELETE FROM team_member WHERE team_id = :teamId", Map.of("teamId", teamId));
        if (members != null) {
            for (TeamMemberInput m : members) {
                jdbc.update("""
                    INSERT INTO team_member (team_id, employee_id, position)
                    VALUES (:teamId, :employeeId, :position) ON CONFLICT DO NOTHING
                    """, new MapSqlParameterSource()
                    .addValue("teamId", teamId).addValue("employeeId", m.employeeId())
                    .addValue("position", EmployeeService.optional(m.position(), 80)));
            }
        }
        audit.log(actor, "team.members", "team", Long.toString(teamId));
        return listTeams(actor).stream().filter(t -> teamId == (Long) t.get("id")).findFirst().orElseThrow(HttpError::notFound);
    }

    // --- Shifts ---

    public List<Map<String, Object>> listShifts(Actor actor) {
        actor.require("workforce.read");
        return jdbc.query("SELECT code, name, start_time, end_time FROM shift_def ORDER BY start_time", Map.of(), (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", rs.getString("code"));
            m.put("name", rs.getString("name"));
            m.put("startTime", rs.getObject("start_time", LocalTime.class));
            m.put("endTime", rs.getObject("end_time", LocalTime.class));
            return m;
        });
    }

    // --- Roster & Conflict Detection ---

    public Map<String, Object> getRoster(Actor actor, LocalDate from, LocalDate to, Long teamId, Long workCenterId) {
        actor.require("workforce.read");
        LocalDate start = from == null ? LocalDate.now().withDayOfMonth(1) : from;
        LocalDate end = to == null ? start.plusDays(6) : to;
        Map<String, Object> params = new HashMap<>();
        params.put("start", start);
        params.put("end", end);
        StringBuilder sql = new StringBuilder("""
            SELECT r.id, r.work_date, r.team_id, t.code AS team_code, t.name AS team_name,
                   r.shift_code, s.name AS shift_name, r.work_center_id, wc.code AS work_center_code,
                   wc.name AS work_center_name, r.note
            FROM roster r
            JOIN team t ON t.id = r.team_id
            JOIN shift_def s ON s.code = r.shift_code
            LEFT JOIN work_center wc ON wc.id = r.work_center_id
            WHERE r.work_date BETWEEN :start AND :end
            """);
        if (teamId != null) {
            sql.append(" AND r.team_id = :teamId");
            params.put("teamId", teamId);
        }
        if (workCenterId != null) {
            sql.append(" AND r.work_center_id = :workCenterId");
            params.put("workCenterId", workCenterId);
        }
        sql.append(" ORDER BY r.work_date, r.shift_code, t.code");
        List<Map<String, Object>> entries = jdbc.query(sql.toString(), params, (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("workDate", rs.getObject("work_date", LocalDate.class));
            m.put("teamId", rs.getLong("team_id"));
            m.put("teamCode", rs.getString("team_code"));
            m.put("teamName", rs.getString("team_name"));
            m.put("shiftCode", rs.getString("shift_code"));
            m.put("shiftName", rs.getString("shift_name"));
            m.put("workCenterId", rs.getObject("work_center_id", Long.class));
            m.put("workCenterCode", rs.getString("work_center_code"));
            m.put("workCenterName", rs.getString("work_center_name"));
            m.put("note", rs.getString("note"));
            return m;
        });

        List<RosterConflict> conflicts = detectRosterConflicts(entries, start);
        return Map.of("from", start, "to", end, "entries", entries, "conflicts", conflicts);
    }

    private List<RosterConflict> detectRosterConflicts(List<Map<String, Object>> entries, LocalDate referenceDate) {
        if (entries.isEmpty()) return List.of();
        Map<Long, Set<Long>> teamMembers = new HashMap<>();
        jdbc.query("SELECT team_id, employee_id FROM team_member", Map.of(), rs -> {
            teamMembers.computeIfAbsent(rs.getLong("team_id"), k -> new HashSet<>()).add(rs.getLong("employee_id"));
        });
        Map<Long, Set<String>> employeeSkills = new HashMap<>();
        jdbc.query("""
            SELECT es.employee_id, s.code
            FROM employee_skill es
            JOIN skill s ON s.id = es.skill_id
            WHERE es.level >= 1 AND (es.expires_at IS NULL OR es.expires_at >= :refDate)
            """, Map.of("refDate", referenceDate), rs -> {
            employeeSkills.computeIfAbsent(rs.getLong("employee_id"), k -> new HashSet<>()).add(rs.getString("code"));
        });
        Map<Long, Set<String>> wcRequiredSkills = new HashMap<>();
        jdbc.query("""
            SELECT DISTINCT work_center_id, required_skill
            FROM routing_step
            WHERE required_skill IS NOT NULL
            """, Map.of(), rs -> {
            wcRequiredSkills.computeIfAbsent(rs.getLong("work_center_id"), k -> new HashSet<>())
                .add(rs.getString("required_skill"));
        });
        return evaluateRosterConflicts(entries, teamMembers, employeeSkills, wcRequiredSkills);
    }

    public static List<RosterConflict> evaluateRosterConflicts(
            List<Map<String, Object>> entries,
            Map<Long, Set<Long>> teamMembers,
            Map<Long, Set<String>> employeeSkills,
            Map<Long, Set<String>> workCenterRequiredSkills) {
        List<RosterConflict> conflicts = new ArrayList<>();
        // 1. Double booking: same employee in multiple teams on same date & shift
        Map<String, Map<Long, Long>> booked = new HashMap<>();
        for (Map<String, Object> e : entries) {
            LocalDate date = (LocalDate) e.get("workDate");
            String shift = (String) e.get("shiftCode");
            Long teamId = (Long) e.get("teamId");
            String key = date + "|" + shift;
            Map<Long, Long> empToTeam = booked.computeIfAbsent(key, k -> new HashMap<>());
            for (Long empId : teamMembers.getOrDefault(teamId, Set.of())) {
                Long prevTeam = empToTeam.putIfAbsent(empId, teamId);
                if (prevTeam != null && !prevTeam.equals(teamId)) {
                    conflicts.add(new RosterConflict("DOUBLE_BOOKING", date, shift, teamId, empId,
                        (Long) e.get("workCenterId"), null,
                        "员工 #" + empId + " 在 " + date + " " + shift + " 班次重复排班（班组 #" + prevTeam + " 与 #" + teamId + "）"));
                }
            }
            // 2. Missing skill: team assigned to work center lacking required skill
            Long wcId = (Long) e.get("workCenterId");
            if (wcId != null) {
                Set<String> required = workCenterRequiredSkills.getOrDefault(wcId, Set.of());
                if (!required.isEmpty()) {
                    Set<String> teamSkillSet = new HashSet<>();
                    for (Long empId : teamMembers.getOrDefault(teamId, Set.of())) {
                        teamSkillSet.addAll(employeeSkills.getOrDefault(empId, Set.of()));
                    }
                    for (String req : required) {
                        if (!teamSkillSet.contains(req)) {
                            conflicts.add(new RosterConflict("MISSING_SKILL", date, shift, teamId, null, wcId, req,
                                "班组 #" + teamId + " 在产线 #" + wcId + " 缺少必需技能 " + req));
                        }
                    }
                }
            }
        }
        return conflicts;
    }

    @Transactional
    public Map<String, Object> saveRoster(Actor actor, RosterInput input) {
        actor.require("workforce.manage");
        if (input.workDate() == null || input.shiftCode() == null || input.shiftCode().isBlank()) {
            throw HttpError.bad("日期和班次不能为空");
        }
        Long id = jdbc.queryForObject("""
            INSERT INTO roster (work_date, team_id, shift_code, work_center_id, note)
            VALUES (:workDate, :teamId, :shiftCode, :workCenterId, :note)
            ON CONFLICT (work_date, team_id, shift_code)
            DO UPDATE SET work_center_id = EXCLUDED.work_center_id, note = EXCLUDED.note
            RETURNING id
            """, new MapSqlParameterSource()
            .addValue("workDate", input.workDate()).addValue("teamId", input.teamId())
            .addValue("shiftCode", input.shiftCode().strip().toUpperCase())
            .addValue("workCenterId", input.workCenterId())
            .addValue("note", EmployeeService.optional(input.note(), 200)), Long.class);
        audit.log(actor, "roster.save", "roster", id.toString());
        return Map.of("id", id, "workDate", input.workDate(), "teamId", input.teamId(),
            "shiftCode", input.shiftCode().strip().toUpperCase());
    }

    @Transactional
    public void deleteRoster(Actor actor, long id) {
        actor.require("workforce.manage");
        int deleted = jdbc.update("DELETE FROM roster WHERE id = :id", Map.of("id", id));
        if (deleted == 0) throw HttpError.notFound();
        audit.log(actor, "roster.delete", "roster", Long.toString(id));
    }

    @Transactional
    public Map<String, Object> copyWeek(Actor actor, CopyWeekInput input) {
        actor.require("workforce.manage");
        if (input.sourceWeekStart() == null || input.targetWeekStart() == null) {
            throw HttpError.bad("源周起始日和目标周起始日不能为空");
        }
        long dayOffset = java.time.temporal.ChronoUnit.DAYS.between(input.sourceWeekStart(), input.targetWeekStart());
        int copied = jdbc.update("""
            INSERT INTO roster (work_date, team_id, shift_code, work_center_id, note)
            SELECT work_date + (:offset * INTERVAL '1 day'), team_id, shift_code, work_center_id, note
            FROM roster
            WHERE work_date BETWEEN :srcStart AND :srcEnd
            ON CONFLICT (work_date, team_id, shift_code)
            DO UPDATE SET work_center_id = EXCLUDED.work_center_id, note = EXCLUDED.note
            """, new MapSqlParameterSource()
            .addValue("offset", dayOffset)
            .addValue("srcStart", input.sourceWeekStart())
            .addValue("srcEnd", input.sourceWeekStart().plusDays(6)));
        audit.log(actor, "roster.copy_week", "roster", input.sourceWeekStart() + "->" + input.targetWeekStart());
        return Map.of("copied", copied, "targetWeekStart", input.targetWeekStart());
    }

    // --- Skills & Matrix ---

    public List<Map<String, Object>> listSkills(Actor actor) {
        actor.require("workforce.read");
        return jdbc.query("SELECT id, code, name, category, cert_required FROM skill ORDER BY code, id", Map.of(), (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("code", rs.getString("code"));
            m.put("name", rs.getString("name"));
            m.put("category", rs.getString("category"));
            m.put("certRequired", rs.getBoolean("cert_required"));
            return m;
        });
    }

    @Transactional
    public Map<String, Object> createSkill(Actor actor, SkillInput input) {
        actor.require("workforce.manage");
        String code = EmployeeService.code(input.code(), "技能编码");
        String name = EmployeeService.required(input.name(), "技能名称", 100);
        Long id = jdbc.queryForObject("""
            INSERT INTO skill (code, name, category, cert_required)
            VALUES (:code, :name, :category, :certRequired) RETURNING id
            """, new MapSqlParameterSource()
            .addValue("code", code).addValue("name", name)
            .addValue("category", EmployeeService.optional(input.category(), 64))
            .addValue("certRequired", Boolean.TRUE.equals(input.certRequired())), Long.class);
        audit.log(actor, "skill.create", "skill", id.toString());
        return Map.of("id", id, "code", code, "name", name,
            "category", input.category() == null ? "" : input.category(),
            "certRequired", Boolean.TRUE.equals(input.certRequired()));
    }

    @Transactional
    public Map<String, Object> upsertEmployeeSkill(Actor actor, long employeeId, EmployeeSkillInput input) {
        actor.require("workforce.manage");
        if (input.level() < 0 || input.level() > 4) {
            throw HttpError.bad("技能等级必须在 0 到 4 之间");
        }
        jdbc.update("""
            INSERT INTO employee_skill (employee_id, skill_id, level, certified_at, expires_at)
            VALUES (:employeeId, :skillId, :level, :certifiedAt, :expiresAt)
            ON CONFLICT (employee_id, skill_id)
            DO UPDATE SET level = EXCLUDED.level, certified_at = EXCLUDED.certified_at, expires_at = EXCLUDED.expires_at
            """, new MapSqlParameterSource()
            .addValue("employeeId", employeeId).addValue("skillId", input.skillId())
            .addValue("level", input.level()).addValue("certifiedAt", input.certifiedAt())
            .addValue("expiresAt", input.expiresAt()));
        audit.log(actor, "employee_skill.upsert", "employee", employeeId + ":" + input.skillId());
        return Map.of("employeeId", employeeId, "skillId", input.skillId(), "level", input.level());
    }

    public Map<String, Object> getSkillMatrix(Actor actor, Long departmentId, Long teamId, int expiringDays) {
        actor.require("workforce.read");
        int days = Math.min(Math.max(expiringDays, 1), 365);
        List<Map<String, Object>> skills = listSkills(actor);
        Map<String, Object> params = new HashMap<>();
        StringBuilder empSql = new StringBuilder("""
            SELECT e.id, e.emp_no, e.name, e.department_id, d.name AS department_name
            FROM employee e
            LEFT JOIN department d ON d.id = e.department_id
            WHERE e.status = 'ACTIVE'
            """);
        if (departmentId != null) {
            empSql.append(" AND e.department_id = :departmentId");
            params.put("departmentId", departmentId);
        }
        if (teamId != null) {
            empSql.append(" AND EXISTS (SELECT 1 FROM team_member tm WHERE tm.team_id = :teamId AND tm.employee_id = e.id)");
            params.put("teamId", teamId);
        }
        empSql.append(" ORDER BY e.emp_no");
        List<Map<String, Object>> employees = jdbc.query(empSql.toString(), params, (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("empNo", rs.getString("emp_no"));
            m.put("name", rs.getString("name"));
            m.put("departmentId", rs.getObject("department_id", Long.class));
            m.put("departmentName", rs.getString("department_name"));
            return m;
        });

        LocalDate today = LocalDate.now();
        LocalDate threshold = today.plusDays(days);
        List<Map<String, Object>> cells = new ArrayList<>();
        List<Map<String, Object>> expiringCerts = new ArrayList<>();
        jdbc.query("""
            SELECT es.employee_id, e.emp_no, e.name AS employee_name, es.skill_id, s.code AS skill_code,
                   s.name AS skill_name, es.level, es.certified_at, es.expires_at
            FROM employee_skill es
            JOIN employee e ON e.id = es.employee_id AND e.status = 'ACTIVE'
            JOIN skill s ON s.id = es.skill_id
            ORDER BY es.employee_id, es.skill_id
            """, Map.of(), rs -> {
            LocalDate expiresAt = rs.getObject("expires_at", LocalDate.class);
            Map<String, Object> cell = new LinkedHashMap<>();
            cell.put("employeeId", rs.getLong("employee_id"));
            cell.put("skillId", rs.getLong("skill_id"));
            cell.put("skillCode", rs.getString("skill_code"));
            cell.put("level", rs.getInt("level"));
            cell.put("certifiedAt", rs.getObject("certified_at", LocalDate.class));
            cell.put("expiresAt", expiresAt);
            cells.add(cell);
            if (expiresAt != null && !expiresAt.isAfter(threshold)) {
                Map<String, Object> exp = new LinkedHashMap<>();
                exp.put("employeeId", rs.getLong("employee_id"));
                exp.put("empNo", rs.getString("emp_no"));
                exp.put("employeeName", rs.getString("employee_name"));
                exp.put("skillCode", rs.getString("skill_code"));
                exp.put("skillName", rs.getString("skill_name"));
                exp.put("expiresAt", expiresAt);
                exp.put("expired", expiresAt.isBefore(today));
                expiringCerts.add(exp);
            }
        });
        return Map.of("skills", skills, "employees", employees, "cells", cells, "expiringCerts", expiringCerts);
    }

    /**
     * Used by production op assignment to verify required_skill qualification.
     */
    public boolean hasValidSkill(long employeeId, String skillCode, LocalDate onDate) {
        if (skillCode == null || skillCode.isBlank()) return true;
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(
                SELECT 1 FROM employee_skill es
                JOIN skill s ON s.id = es.skill_id
                WHERE es.employee_id = :employeeId AND s.code = :skillCode
                  AND es.level >= 1 AND (es.expires_at IS NULL OR es.expires_at >= :onDate)
            )
            """, Map.of("employeeId", employeeId, "skillCode", skillCode, "onDate", onDate), Boolean.class));
    }

    public boolean teamHasValidSkill(long teamId, String skillCode, LocalDate onDate) {
        if (skillCode == null || skillCode.isBlank()) return true;
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(
                SELECT 1 FROM team_member tm
                JOIN employee_skill es ON es.employee_id = tm.employee_id
                JOIN skill s ON s.id = es.skill_id
                WHERE tm.team_id = :teamId AND s.code = :skillCode
                  AND es.level >= 1 AND (es.expires_at IS NULL OR es.expires_at >= :onDate)
            )
            """, Map.of("teamId", teamId, "skillCode", skillCode, "onDate", onDate), Boolean.class));
    }

    // --- Read-only Performance Summary ---

    public Map<String, Object> performanceSummary(Actor actor, LocalDate from, LocalDate to, String groupBy, Long teamId) {
        actor.require("workforce.read");
        LocalDate start = from == null ? LocalDate.now().withDayOfMonth(1) : from;
        LocalDate end = to == null ? LocalDate.now() : to;
        boolean byTeam = "TEAM".equalsIgnoreCase(groupBy);
        Map<String, Object> params = new HashMap<>();
        params.put("start", start.atStartOfDay().atOffset(java.time.ZoneOffset.ofHours(8)));
        params.put("end", end.plusDays(1).atStartOfDay().atOffset(java.time.ZoneOffset.ofHours(8)));
        if (teamId != null) params.put("teamId", teamId);

        String sql = byTeam ? """
            SELECT t.id AS subject_id, t.code AS subject_code, t.name AS subject_name,
                   COUNT(r.id) AS report_count,
                   COALESCE(SUM(r.good_qty), 0) AS good_qty,
                   COALESCE(SUM(r.scrap_qty), 0) AS scrap_qty,
                   COALESCE(SUM(r.rework_qty), 0) AS rework_qty,
                   COALESCE(SUM(EXTRACT(EPOCH FROM (r.end_at - r.start_at)) / 60.0), 0) AS actual_minutes,
                   COALESCE(SUM(r.good_qty * op.std_minutes), 0) AS std_minutes
            FROM work_report r
            JOIN work_order_op op ON op.id = r.op_id
            JOIN team t ON t.id = op.team_id
            WHERE r.end_at >= :start AND r.end_at < :end
            """ + (teamId != null ? " AND t.id = :teamId" : "") + """
            GROUP BY t.id, t.code, t.name
            ORDER BY good_qty DESC
            """ : """
            SELECT e.id AS subject_id, e.emp_no AS subject_code, e.name AS subject_name,
                   COUNT(r.id) AS report_count,
                   COALESCE(SUM(r.good_qty), 0) AS good_qty,
                   COALESCE(SUM(r.scrap_qty), 0) AS scrap_qty,
                   COALESCE(SUM(r.rework_qty), 0) AS rework_qty,
                   COALESCE(SUM(EXTRACT(EPOCH FROM (r.end_at - r.start_at)) / 60.0), 0) AS actual_minutes,
                   COALESCE(SUM(r.good_qty * op.std_minutes), 0) AS std_minutes
            FROM work_report r
            JOIN work_order_op op ON op.id = r.op_id
            JOIN employee e ON e.id = r.operator_id
            WHERE r.end_at >= :start AND r.end_at < :end
            """ + (teamId != null ? " AND EXISTS (SELECT 1 FROM team_member tm WHERE tm.team_id = :teamId AND tm.employee_id = e.id)" : "") + """
            GROUP BY e.id, e.emp_no, e.name
            ORDER BY good_qty DESC
            """;

        List<Map<String, Object>> items = jdbc.query(sql, params, (rs, n) -> {
            long good = rs.getLong("good_qty");
            long scrap = rs.getLong("scrap_qty");
            long rework = rs.getLong("rework_qty");
            long total = good + scrap + rework;
            BigDecimal actualMin = rs.getBigDecimal("actual_minutes").setScale(1, RoundingMode.HALF_UP);
            BigDecimal stdMin = rs.getBigDecimal("std_minutes").setScale(1, RoundingMode.HALF_UP);
            double yieldRate = total == 0 ? 1.0 : BigDecimal.valueOf(good)
                .divide(BigDecimal.valueOf(total), 4, RoundingMode.HALF_UP).doubleValue();
            double utilRate = actualMin.compareTo(BigDecimal.ZERO) == 0 ? 0.0 : stdMin
                .divide(actualMin, 4, RoundingMode.HALF_UP).doubleValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("subjectId", rs.getLong("subject_id"));
            m.put("subjectCode", rs.getString("subject_code"));
            m.put("subjectName", rs.getString("subject_name"));
            m.put("reportCount", rs.getLong("report_count"));
            m.put("goodQty", good);
            m.put("scrapQty", scrap);
            m.put("reworkQty", rework);
            m.put("totalQty", total);
            m.put("yieldRate", yieldRate);
            m.put("actualMinutes", actualMin);
            m.put("stdMinutes", stdMin);
            m.put("utilizationRate", utilRate);
            return m;
        });
        return Map.of("from", start, "to", end, "groupBy", byTeam ? "TEAM" : "EMPLOYEE", "items", items);
    }
}
