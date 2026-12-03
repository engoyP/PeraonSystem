package com.peraon.platform.quality;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.HttpError;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class QualityAccess {
    private final NamedParameterJdbcTemplate jdbc;

    public QualityAccess(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String predicate(Actor actor, String alias, Map<String, Object> params) {
        actor.require("quality.read");
        if ("ALL".equals(actor.scope())) return "true";
        if (!"OWN".equals(actor.scope()) && !"DEPARTMENT".equals(actor.scope())) return "false";
        params.put("qualityScopeActor", actor.id());
        String own = alias + ".reporter_id=:qualityScopeActor OR " + alias + ".assignee_id=:qualityScopeActor"
                + " OR EXISTS (SELECT 1 FROM quality_measure scope_m WHERE scope_m.ticket_id=" + alias
                + ".id AND scope_m.responsible_id=:qualityScopeActor)";
        if ("DEPARTMENT".equals(actor.scope()) && actor.departmentId() != null) {
            params.put("qualityScopeDepartment", actor.departmentId());
            return "(" + own + " OR " + alias + ".department_id=:qualityScopeDepartment)";
        }
        return "(" + own + ")";
    }

    public void requireView(Actor actor, long id) {
        load(actor, id, false);
    }

    public void requireAssignee(Actor actor, long id) {
        actor.require("quality.process");
        Map<String, Object> ticket = load(actor, id, true);
        if (actor.id() != (Long) ticket.get("assignee_id")) throw HttpError.forbidden();
        if ("CLOSED".equals(ticket.get("status"))) throw HttpError.conflict("已结案的异常单不可编辑");
    }

    public void requireAttachmentWrite(Actor actor, long id) {
        Map<String, Object> ticket = load(actor, id, true);
        if ("CLOSED".equals(ticket.get("status"))) throw HttpError.conflict("已结案的异常单不可上传附件");
        if (!canAttach(actor, (long) ticket.get("assignee_id"), (long) ticket.get("reporter_id"), (String) ticket.get("kind"),
                (String) ticket.get("status"), Boolean.TRUE.equals(ticket.get("owns_measure")))) throw HttpError.forbidden();
    }

    static boolean canAttach(Actor actor, long assignee, long reporter, String kind, String status, boolean ownsMeasure) {
        if ("CLOSED".equals(status)) return false;
        if (actor.has("quality.process") && actor.id() == assignee) return true;
        String reportPermission = "COMPLAINT".equals(kind) ? "quality.report.complaint" : "quality.report.internal";
        if (actor.has(reportPermission) && actor.id() == reporter
                && ("WAITING_ACCEPTANCE".equals(status) || "SUPPLEMENT".equals(status))) return true;
        return "IMPROVEMENT".equals(status) && ownsMeasure;
    }

    private Map<String, Object> load(Actor actor, long id, boolean lock) {
        Map<String, Object> params = new HashMap<>(Map.of("id", id, "actorId", actor.id()));
        String scope = predicate(actor, "q", params);
        String sql = """
                SELECT q.reporter_id, q.assignee_id, q.status, q.kind, EXISTS (
                  SELECT 1 FROM quality_measure m WHERE m.ticket_id=q.id AND m.responsible_id=:actorId
                    AND m.status IN ('OPEN','REJECTED')) AS owns_measure
                FROM quality_ticket q WHERE q.id=:id AND
                """ + scope + (lock ? " FOR UPDATE OF q" : "");
        var records = jdbc.queryForList(sql, params);
        if (records.isEmpty()) throw HttpError.notFound();
        return records.getFirst();
    }
}
