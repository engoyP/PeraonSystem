package com.peraon.platform.production;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Seeds demo factory data (positions, employees, teams, skills, work centers, routings,
 * production plans, ops, roster, reports, downtime) ONLY when PLATFORM_DEMO_ENABLED=true.
 */
@Component
@Order(20)
class DemoFactorySeeder implements ApplicationRunner {
    private final JdbcTemplate db;
    private final boolean demoEnabled;

    DemoFactorySeeder(JdbcTemplate db, @Value("${platform.demo.enabled:false}") boolean demoEnabled) {
        this.db = db;
        this.demoEnabled = demoEnabled;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!demoEnabled) return;
        // Idempotent guard: skip if demo work centers already exist
        Integer existing = db.queryForObject("SELECT COUNT(*) FROM work_center WHERE code = 'WC-CNC-01'", Integer.class);
        if (existing != null && existing > 0) return;

        // 1. Positions
        db.update("""
            INSERT INTO position (code, name, department_id, sequence) VALUES
                ('POS-OP', 'CNC 操作员', (SELECT id FROM department WHERE code = 'PRODUCTION'), 'PRODUCTION'),
                ('POS-ASM', '装配技师', (SELECT id FROM department WHERE code = 'PRODUCTION'), 'PRODUCTION'),
                ('POS-TL', '生产班组长', (SELECT id FROM department WHERE code = 'PRODUCTION'), 'MANAGEMENT'),
                ('POS-PLAN', '生产计划员', (SELECT id FROM department WHERE code = 'PRODUCTION'), 'FUNCTIONAL'),
                ('POS-QC', '质量检验员', (SELECT id FROM department WHERE code = 'QUALITY'), 'TECHNICAL')
            ON CONFLICT (code) DO NOTHING
            """);

        // 2. Employees
        db.update("""
            INSERT INTO employee (emp_no, name, gender, department_id, position_id, grade, hire_date, employment_type, status, phone, id_last4, user_id)
            VALUES
                ('EMP001', '张伟', 'M', (SELECT id FROM department WHERE code = 'PRODUCTION'), (SELECT id FROM position WHERE code = 'POS-TL'), 'M1', '2022-03-01', 'FULL_TIME', 'ACTIVE', '13800138001', '1234', (SELECT id FROM app_user WHERE username = 'team-leader')),
                ('EMP002', '李娜', 'F', (SELECT id FROM department WHERE code = 'PRODUCTION'), (SELECT id FROM position WHERE code = 'POS-OP'), 'P2', '2023-05-15', 'FULL_TIME', 'ACTIVE', '13800138002', '5678', (SELECT id FROM app_user WHERE username = 'production')),
                ('EMP003', '王强', 'M', (SELECT id FROM department WHERE code = 'PRODUCTION'), (SELECT id FROM position WHERE code = 'POS-ASM'), 'P2', '2023-08-10', 'FULL_TIME', 'ACTIVE', '13800138003', '901X', NULL),
                ('EMP004', '赵敏', 'F', (SELECT id FROM department WHERE code = 'PRODUCTION'), (SELECT id FROM position WHERE code = 'POS-PLAN'), 'P3', '2021-11-01', 'FULL_TIME', 'ACTIVE', '13800138004', '4321', (SELECT id FROM app_user WHERE username = 'planner')),
                ('EMP005', '陈浩', 'M', (SELECT id FROM department WHERE code = 'QUALITY'), (SELECT id FROM position WHERE code = 'POS-QC'), 'T2', '2024-01-10', 'FULL_TIME', 'ACTIVE', '13800138005', '8765', (SELECT id FROM app_user WHERE username = 'quality'))
            ON CONFLICT (emp_no) DO NOTHING
            """);

        // 3. Teams & Members
        db.update("""
            INSERT INTO team (code, name, workshop, leader_id) VALUES
                ('TEAM-A', '机加一班', 'MACHINING', (SELECT id FROM employee WHERE emp_no = 'EMP001')),
                ('TEAM-B', '装配一班', 'ASSEMBLY', (SELECT id FROM employee WHERE emp_no = 'EMP003'))
            ON CONFLICT (code) DO NOTHING
            """);
        db.update("""
            INSERT INTO team_member (team_id, employee_id, position) VALUES
                ((SELECT id FROM team WHERE code = 'TEAM-A'), (SELECT id FROM employee WHERE emp_no = 'EMP001'), '班组长'),
                ((SELECT id FROM team WHERE code = 'TEAM-A'), (SELECT id FROM employee WHERE emp_no = 'EMP002'), 'CNC 主操'),
                ((SELECT id FROM team WHERE code = 'TEAM-B'), (SELECT id FROM employee WHERE emp_no = 'EMP003'), '装配组长')
            ON CONFLICT DO NOTHING
            """);

        // 4. Skills & Employee Skills (one cert expiring in 15 days for demo)
        db.update("""
            INSERT INTO skill (code, name, category, cert_required) VALUES
                ('CNC_OP', '数控车床操作', '加工', true),
                ('WELDING', '精密焊接', '装配', true),
                ('FINAL_QC', '终检与尺寸测量', '品质', false)
            ON CONFLICT (code) DO NOTHING
            """);
        LocalDate today = LocalDate.now();
        db.update("""
            INSERT INTO employee_skill (employee_id, skill_id, level, certified_at, expires_at) VALUES
                ((SELECT id FROM employee WHERE emp_no = 'EMP001'), (SELECT id FROM skill WHERE code = 'CNC_OP'), 4, ?, ?),
                ((SELECT id FROM employee WHERE emp_no = 'EMP002'), (SELECT id FROM skill WHERE code = 'CNC_OP'), 3, ?, ?),
                ((SELECT id FROM employee WHERE emp_no = 'EMP003'), (SELECT id FROM skill WHERE code = 'WELDING'), 3, ?, ?),
                ((SELECT id FROM employee WHERE emp_no = 'EMP005'), (SELECT id FROM skill WHERE code = 'FINAL_QC'), 4, ?, NULL)
            ON CONFLICT DO NOTHING
            """,
            today.minusMonths(10), today.plusMonths(14),
            today.minusMonths(11), today.plusDays(15),
            today.minusMonths(6), today.plusMonths(18),
            today.minusMonths(8));

        // 5. Work Centers
        db.update("""
            INSERT INTO work_center (code, name, workshop, capacity_per_hour, hours_per_day) VALUES
                ('WC-CNC-01', '数控加工中心 1 号线', 'MACHINING', 12, 8),
                ('WC-ASM-01', '精密装配 1 号线', 'ASSEMBLY', 20, 8),
                ('WC-QC-01', '成品终检工位', 'ASSEMBLY', 30, 8)
            ON CONFLICT (code) DO NOTHING
            """);

        // 6. Roster (current week)
        db.update("""
            INSERT INTO roster (work_date, team_id, shift_code, work_center_id, note) VALUES
                (?, (SELECT id FROM team WHERE code = 'TEAM-A'), 'DAY', (SELECT id FROM work_center WHERE code = 'WC-CNC-01'), '演示排班'),
                (?, (SELECT id FROM team WHERE code = 'TEAM-B'), 'DAY', (SELECT id FROM work_center WHERE code = 'WC-ASM-01'), '演示排班')
            ON CONFLICT DO NOTHING
            """, today, today);

        // 7. Routing & Steps
        db.update("""
            INSERT INTO routing (product_code, name, version) VALUES
                ('PRD-1001', '精密阀体标准工艺', 'V1')
            ON CONFLICT (product_code, version) DO NOTHING
            """);
        db.update("""
            INSERT INTO routing_step (routing_id, seq, operation, work_center_id, std_minutes, required_skill) VALUES
                ((SELECT id FROM routing WHERE product_code = 'PRD-1001' AND version = 'V1'), 10, 'CNC 粗精加工', (SELECT id FROM work_center WHERE code = 'WC-CNC-01'), 12.0, 'CNC_OP'),
                ((SELECT id FROM routing WHERE product_code = 'PRD-1001' AND version = 'V1'), 20, '阀芯精密装配', (SELECT id FROM work_center WHERE code = 'WC-ASM-01'), 8.0, 'WELDING'),
                ((SELECT id FROM routing WHERE product_code = 'PRD-1001' AND version = 'V1'), 30, '气密性与尺寸终检', (SELECT id FROM work_center WHERE code = 'WC-QC-01'), 4.0, 'FINAL_QC')
            ON CONFLICT DO NOTHING
            """);

        // 8. Production Plans & Ops
        db.update("""
            INSERT INTO production_plan (plan_no, product_code, product_name, order_code, routing_id, qty, good_qty, due_date, priority, status, note)
            VALUES
                ('PP-DEMO-001', 'PRD-1001', '精密阀体 A1', 'SO-2026-001', (SELECT id FROM routing WHERE product_code = 'PRD-1001' AND version = 'V1'), 100, 40, ?, 1, 'IN_PROGRESS', '演示在制计划'),
                ('PP-DEMO-002', 'PRD-1001', '精密阀体 A1', 'SO-2026-002', (SELECT id FROM routing WHERE product_code = 'PRD-1001' AND version = 'V1'), 60, 0, ?, 2, 'RELEASED', '演示待排产计划')
            ON CONFLICT (plan_no) DO NOTHING
            """, today.plusDays(3), today.plusDays(5));

        OffsetDateTime start = today.atTime(8, 0).atOffset(ProductionService.SHANGHAI);
        db.update("""
            INSERT INTO work_order_op (plan_id, step_seq, operation, work_center_id, team_id, assignee_id, required_skill, std_minutes, planned_qty, planned_start, planned_end, status, good_qty, scrap_qty)
            VALUES
                ((SELECT id FROM production_plan WHERE plan_no = 'PP-DEMO-001'), 10, 'CNC 粗精加工', (SELECT id FROM work_center WHERE code = 'WC-CNC-01'), (SELECT id FROM team WHERE code = 'TEAM-A'), (SELECT id FROM employee WHERE emp_no = 'EMP002'), 'CNC_OP', 12.0, 100, ?, ?, 'RUNNING', 60, 2),
                ((SELECT id FROM production_plan WHERE plan_no = 'PP-DEMO-001'), 20, '阀芯精密装配', (SELECT id FROM work_center WHERE code = 'WC-ASM-01'), (SELECT id FROM team WHERE code = 'TEAM-B'), (SELECT id FROM employee WHERE emp_no = 'EMP003'), 'WELDING', 8.0, 100, ?, ?, 'RUNNING', 40, 0),
                ((SELECT id FROM production_plan WHERE plan_no = 'PP-DEMO-001'), 30, '气密性与尺寸终检', (SELECT id FROM work_center WHERE code = 'WC-QC-01'), NULL, (SELECT id FROM employee WHERE emp_no = 'EMP005'), 'FINAL_QC', 4.0, 100, ?, ?, 'PENDING', 0, 0),
                ((SELECT id FROM production_plan WHERE plan_no = 'PP-DEMO-002'), 10, 'CNC 粗精加工', (SELECT id FROM work_center WHERE code = 'WC-CNC-01'), NULL, NULL, 'CNC_OP', 12.0, 60, NULL, NULL, 'PENDING', 0, 0)
            ON CONFLICT (plan_id, step_seq) DO NOTHING
            """,
            start, start.plusHours(4),
            start.plusHours(4), start.plusHours(7),
            start.plusHours(7), start.plusHours(9));

        // 9. Sample Work Report & Downtime Event
        List<Long> op1 = db.queryForList("""
            SELECT o.id FROM work_order_op o JOIN production_plan p ON p.id = o.plan_id
            WHERE p.plan_no = 'PP-DEMO-001' AND o.step_seq = 10
            """, Long.class);
        if (!op1.isEmpty()) {
            db.update("""
                INSERT INTO work_report (op_id, operator_id, good_qty, scrap_qty, rework_qty, start_at, end_at, note)
                VALUES (?, (SELECT id FROM employee WHERE emp_no = 'EMP002'), 60, 2, 1, ?, ?, '演示首班报工')
                """, op1.getFirst(), start, start.plusHours(3));
        }
        db.update("""
            INSERT INTO downtime_event (work_center_id, plan_id, reason_code, start_at, end_at, note)
            VALUES ((SELECT id FROM work_center WHERE code = 'WC-CNC-01'),
                    (SELECT id FROM production_plan WHERE plan_no = 'PP-DEMO-001'),
                    'CHANGEOVER', ?, ?, '演示换模停线')
            """, start.minusHours(1), start.minusMinutes(35));
    }
}
