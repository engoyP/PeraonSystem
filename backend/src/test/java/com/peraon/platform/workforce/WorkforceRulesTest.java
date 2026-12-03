package com.peraon.platform.workforce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class WorkforceRulesTest {

    @Test
    void masksSensitivePhoneAndIdLast4WithoutPermission() {
        assertEquals("138****8001", EmployeeService.maskPhone("13800138001", false));
        assertEquals("13800138001", EmployeeService.maskPhone("13800138001", true));
        assertNull(EmployeeService.maskPhone(null, false));

        assertEquals("****", EmployeeService.maskIdLast4("123X", false));
        assertEquals("123X", EmployeeService.maskIdLast4("123X", true));
        assertNull(EmployeeService.maskIdLast4("", false));
    }

    @Test
    void detectsDoubleBookingAndMissingSkillConflicts() {
        LocalDate day = LocalDate.of(2026, 11, 26);
        List<Map<String, Object>> entries = List.of(
            Map.of("workDate", day, "shiftCode", "DAY", "teamId", 1L, "workCenterId", 10L),
            Map.of("workDate", day, "shiftCode", "DAY", "teamId", 2L, "workCenterId", 20L)
        );
        // Employee 100 is in both Team 1 and Team 2 -> DOUBLE_BOOKING
        Map<Long, Set<Long>> teamMembers = Map.of(
            1L, Set.of(100L, 101L),
            2L, Set.of(100L)
        );
        // Employee 100 only has CNC_OP; WorkCenter 20 requires WELDING -> MISSING_SKILL
        Map<Long, Set<String>> employeeSkills = Map.of(
            100L, Set.of("CNC_OP"),
            101L, Set.of("CNC_OP")
        );
        Map<Long, Set<String>> wcRequired = Map.of(
            10L, Set.of("CNC_OP"),
            20L, Set.of("WELDING")
        );

        List<WorkforceService.RosterConflict> conflicts = WorkforceService.evaluateRosterConflicts(
            entries, teamMembers, employeeSkills, wcRequired);

        assertTrue(conflicts.stream().anyMatch(c -> "DOUBLE_BOOKING".equals(c.type()) && Long.valueOf(100L).equals(c.employeeId())));
        assertTrue(conflicts.stream().anyMatch(c -> "MISSING_SKILL".equals(c.type()) && "WELDING".equals(c.requiredSkill())));
    }
}
