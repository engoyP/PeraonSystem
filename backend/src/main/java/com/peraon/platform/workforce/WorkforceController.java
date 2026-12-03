package com.peraon.platform.workforce;

import com.peraon.platform.identity.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/workforce")
class WorkforceController {
    private final AuthService auth;
    private final EmployeeService employees;
    private final WorkforceService workforce;

    WorkforceController(AuthService auth, EmployeeService employees, WorkforceService workforce) {
        this.auth = auth;
        this.employees = employees;
        this.workforce = workforce;
    }

    // --- Positions ---

    @GetMapping("/positions")
    List<Map<String, Object>> positions(HttpServletRequest req,
            @RequestParam(required = false) Long departmentId,
            @RequestParam(required = false) Boolean active) {
        return employees.listPositions(auth.current(req), departmentId, active);
    }

    @PostMapping("/positions")
    Map<String, Object> createPosition(HttpServletRequest req, @RequestBody EmployeeService.PositionInput body) {
        return employees.savePosition(auth.current(req), null, body);
    }

    @PutMapping("/positions/{id}")
    Map<String, Object> updatePosition(HttpServletRequest req, @PathVariable long id,
            @RequestBody EmployeeService.PositionInput body) {
        return employees.savePosition(auth.current(req), id, body);
    }

    // --- Employees ---

    @GetMapping("/employees")
    List<Map<String, Object>> listEmployees(HttpServletRequest req,
            @RequestParam(required = false) Long departmentId,
            @RequestParam(required = false) Long positionId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String employmentType,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return employees.listEmployees(auth.current(req), departmentId, positionId, status, employmentType, search, limit, offset);
    }

    @GetMapping("/employees/{id}")
    Map<String, Object> getEmployee(HttpServletRequest req, @PathVariable long id) {
        return employees.getEmployee(auth.current(req), id);
    }

    @PostMapping("/employees")
    Map<String, Object> createEmployee(HttpServletRequest req, @RequestBody EmployeeService.EmployeeInput body) {
        return employees.createEmployee(auth.current(req), body);
    }

    @PutMapping("/employees/{id}")
    Map<String, Object> updateEmployee(HttpServletRequest req, @PathVariable long id,
            @RequestBody EmployeeService.EmployeeInput body) {
        return employees.updateEmployee(auth.current(req), id, body);
    }

    @PostMapping("/employees/{id}/transfer")
    Map<String, Object> transferEmployee(HttpServletRequest req, @PathVariable long id,
            @RequestBody EmployeeService.TransferInput body) {
        return employees.transferEmployee(auth.current(req), id, body);
    }

    @PostMapping("/employees/{id}/resign")
    Map<String, Object> resignEmployee(HttpServletRequest req, @PathVariable long id,
            @RequestBody(required = false) EmployeeService.ResignInput body) {
        return employees.resignEmployee(auth.current(req), id, body);
    }

    @PostMapping("/employees/{id}/account")
    Map<String, Object> createAccount(HttpServletRequest req, @PathVariable long id,
            @RequestBody EmployeeService.AccountInput body) {
        return employees.createAccount(auth.current(req), id, body);
    }

    @PostMapping("/employees/import")
    EmployeeService.ImportResult importEmployees(HttpServletRequest req, @RequestParam("file") MultipartFile file) {
        return employees.importCsv(auth.current(req), file);
    }

    @GetMapping("/employees/export.csv")
    ResponseEntity<byte[]> exportEmployees(HttpServletRequest req,
            @RequestParam(required = false) Long departmentId,
            @RequestParam(required = false) String status) {
        byte[] csv = employees.exportCsv(auth.current(req), departmentId, status);
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("text/csv; charset=utf-8"))
            .header("Content-Disposition", ContentDisposition.attachment().filename("employees.csv").build().toString())
            .body(csv);
    }

    // --- Teams & Shifts ---

    @GetMapping("/teams")
    List<Map<String, Object>> teams(HttpServletRequest req) {
        return workforce.listTeams(auth.current(req));
    }

    @PostMapping("/teams")
    Map<String, Object> createTeam(HttpServletRequest req, @RequestBody WorkforceService.TeamInput body) {
        return workforce.saveTeam(auth.current(req), null, body);
    }

    @PutMapping("/teams/{id}")
    Map<String, Object> updateTeam(HttpServletRequest req, @PathVariable long id,
            @RequestBody WorkforceService.TeamInput body) {
        return workforce.saveTeam(auth.current(req), id, body);
    }

    @PutMapping("/teams/{id}/members")
    Map<String, Object> setTeamMembers(HttpServletRequest req, @PathVariable long id,
            @RequestBody List<WorkforceService.TeamMemberInput> body) {
        return workforce.setTeamMembers(auth.current(req), id, body);
    }

    @GetMapping("/shifts")
    List<Map<String, Object>> shifts(HttpServletRequest req) {
        return workforce.listShifts(auth.current(req));
    }

    // --- Roster ---

    @GetMapping("/roster")
    Map<String, Object> roster(HttpServletRequest req,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long teamId,
            @RequestParam(required = false) Long workCenterId) {
        return workforce.getRoster(auth.current(req), from, to, teamId, workCenterId);
    }

    @PostMapping("/roster")
    Map<String, Object> saveRoster(HttpServletRequest req, @RequestBody WorkforceService.RosterInput body) {
        return workforce.saveRoster(auth.current(req), body);
    }

    @DeleteMapping("/roster/{id}")
    void deleteRoster(HttpServletRequest req, @PathVariable long id) {
        workforce.deleteRoster(auth.current(req), id);
    }

    @PostMapping("/roster/copy-week")
    Map<String, Object> copyWeek(HttpServletRequest req, @RequestBody WorkforceService.CopyWeekInput body) {
        return workforce.copyWeek(auth.current(req), body);
    }

    // --- Skills & Matrix ---

    @GetMapping("/skills")
    List<Map<String, Object>> skills(HttpServletRequest req) {
        return workforce.listSkills(auth.current(req));
    }

    @PostMapping("/skills")
    Map<String, Object> createSkill(HttpServletRequest req, @RequestBody WorkforceService.SkillInput body) {
        return workforce.createSkill(auth.current(req), body);
    }

    @GetMapping("/skill-matrix")
    Map<String, Object> skillMatrix(HttpServletRequest req,
            @RequestParam(required = false) Long departmentId,
            @RequestParam(required = false) Long teamId,
            @RequestParam(defaultValue = "30") int expiringDays) {
        return workforce.getSkillMatrix(auth.current(req), departmentId, teamId, expiringDays);
    }

    @PutMapping("/employees/{id}/skills")
    Map<String, Object> upsertEmployeeSkill(HttpServletRequest req, @PathVariable long id,
            @RequestBody WorkforceService.EmployeeSkillInput body) {
        return workforce.upsertEmployeeSkill(auth.current(req), id, body);
    }

    // --- Performance ---

    @GetMapping("/performance")
    Map<String, Object> performance(HttpServletRequest req,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "EMPLOYEE") String groupBy,
            @RequestParam(required = false) Long teamId) {
        return workforce.performanceSummary(auth.current(req), from, to, groupBy, teamId);
    }
}
