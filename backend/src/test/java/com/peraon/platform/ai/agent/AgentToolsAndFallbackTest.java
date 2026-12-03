package com.peraon.platform.ai.agent;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peraon.platform.ai.gateway.ModelGatewayService;
import com.peraon.platform.core.Actor;
import com.peraon.platform.production.ProductionService;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AgentToolsAndFallbackTest {

    @Test
    void toolPermissionEnforcementBlocksUnauthorizedActor() {
        AgentTools tools = new AgentTools(null, null, null, null, null, null);
        Actor minimalActor = new Actor(10L, "guest", "访客", 1L, Set.of("ai.use"), "NONE");
        ObjectMapper om = new ObjectMapper();

        var prodRes = tools.execute(minimalActor, "query_production", om.createObjectNode().put("action", "progress"));
        assertFalse(prodRes.ok());
        assertEquals(403, ((Map<?, ?>) prodRes.data()).get("status"));

        var qualRes = tools.execute(minimalActor, "query_quality", om.createObjectNode().put("action", "metrics"));
        assertFalse(qualRes.ok());
        assertEquals(403, ((Map<?, ?>) qualRes.data()).get("status"));

        var wfRes = tools.execute(minimalActor, "query_workforce", om.createObjectNode().put("action", "teams"));
        assertFalse(wfRes.ok());
        assertEquals(403, ((Map<?, ?>) wfRes.data()).get("status"));
    }

    @Test
    void deterministicFallbackWhenNoChatModelConfigured() {
        ModelGatewayService gateway = new ModelGatewayService(null, new ObjectMapper(), null, "", "", "", "", "") {
            @Override
            public boolean hasChatModel(String scene) {
                return false;
            }
        };

        ProductionService prod = new ProductionService(null, null, null) {
            @Override
            public Map<String, Object> getProgress(Actor actor) {
                return Map.of("summary", Map.of("totalPlans", 4));
            }
        };

        AgentTools tools = new AgentTools(prod, null, null, null, null, null);
        AgentService agent = new AgentService(gateway, tools, new ObjectMapper());
        Actor planner = new Actor(2L, "planner", "计划员", 1L, Set.of("ai.use", "production.read"), "ALL");

        AgentService.ChatResponse resp = agent.chat(planner, new AgentService.ChatRequest("查询当前生产进度", null, "agent", null, null));
        assertEquals("deterministic", resp.mode());
        assertEquals(1, resp.toolTraces().size());
        assertEquals("query_production", resp.toolTraces().getFirst().toolName());
        assertTrue(resp.toolTraces().getFirst().ok());
        assertTrue(resp.answer().contains("totalPlans"));
    }
}
