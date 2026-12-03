package com.peraon.platform.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.HttpError;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class QualityAccessTest {
    private final QualityAccess access = new QualityAccess(null);

    @Test
    void administratorRequiresSeparateBusinessPermission() {
        Actor admin = actor(1, null, "NONE", "admin.enter", "admin.identity");
        HttpError error = assertThrows(HttpError.class, () -> access.predicate(admin, "q", new HashMap<>()));
        assertEquals(HttpStatus.FORBIDDEN, error.status());
    }

    @Test
    void departmentScopeAlsoPreservesPersonallyAssignedWork() {
        var params = new HashMap<String, Object>();
        Actor supervisor = actor(42, 7L, "DEPARTMENT", "quality.read");
        String sql = access.predicate(supervisor, "q", params);
        assertEquals(Map.of("qualityScopeActor", 42L, "qualityScopeDepartment", 7L), params);
        assertTrue(sql.contains("q.reporter_id=:qualityScopeActor"));
        assertTrue(sql.contains("q.assignee_id=:qualityScopeActor"));
        assertTrue(sql.contains("scope_m.responsible_id=:qualityScopeActor"));
        assertTrue(sql.contains("q.department_id=:qualityScopeDepartment"));
    }

    @Test
    void attachmentRightsFollowStageAndTicketRelationship() {
        Actor sales = actor(10, 7L, "OWN", "quality.read", "quality.report.complaint");
        Actor processor = actor(20, 8L, "ALL", "quality.read", "quality.process");
        Actor colleague = actor(30, 7L, "DEPARTMENT", "quality.read", "quality.report.complaint");
        assertTrue(QualityAccess.canAttach(sales, 20, 10, "COMPLAINT", "WAITING_ACCEPTANCE", false));
        assertFalse(QualityAccess.canAttach(sales, 20, 10, "COMPLAINT", "CONFIRMATION", false));
        assertTrue(QualityAccess.canAttach(sales, 20, 10, "COMPLAINT", "SUPPLEMENT", false));
        assertTrue(QualityAccess.canAttach(sales, 20, 10, "COMPLAINT", "IMPROVEMENT", true));
        assertTrue(QualityAccess.canAttach(processor, 20, 10, "COMPLAINT", "IMPROVEMENT", false));
        assertFalse(QualityAccess.canAttach(processor, 20, 10, "COMPLAINT", "CLOSED", true));
        assertFalse(QualityAccess.canAttach(colleague, 20, 10, "COMPLAINT", "SUPPLEMENT", false));
    }

    private static Actor actor(long id, Long department, String scope, String... permissions) {
        return new Actor(id, "test", "Test", department, Set.of(permissions), scope);
    }
}
