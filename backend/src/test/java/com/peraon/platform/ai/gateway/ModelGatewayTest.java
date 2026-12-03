package com.peraon.platform.ai.gateway;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelGatewayTest {

    @Test
    void apiKeyCipherEncryptDecryptAndMask() {
        ApiKeyCipher cipher = new ApiKeyCipher("unit-test-secret");
        String raw = "sk-proj-1234567890abcdef";
        String enc = cipher.encrypt(raw);
        assertNotNull(enc);
        assertTrue(enc.startsWith("enc:v1:"));
        assertNotEquals(raw, enc);
        assertEquals(raw, cipher.decrypt(enc));
        assertEquals("sk-p****cdef", ApiKeyCipher.mask(raw));
        assertEquals("****", ApiKeyCipher.mask("short"));
        assertEquals("", ApiKeyCipher.mask(""));
    }

    @Test
    void fallbackSwitchesWhenPrimaryFails() {
        var primary = new ModelGatewayService.ResolvedModel(1L, 1L, "gpt-primary", "chat",
            "OPENAI_API", "https://example.com/v1", "k1", null, null, null, 0, BigDecimal.ZERO, BigDecimal.ZERO);
        var fallback = new ModelGatewayService.ResolvedModel(2L, 2L, "gpt-fallback", "chat",
            "OPENAI_API", "https://backup.com/v1", "k2", null, null, null, 0, BigDecimal.ZERO, BigDecimal.ZERO);

        ModelGatewayService.ChatResult res = ModelGatewayService.executeWithFallback(primary, fallback, model -> {
            if ("gpt-primary".equals(model.modelName())) {
                throw new ModelGatewayService.GatewayException("503 unavailable");
            }
            return new ModelGatewayService.ChatResult("ok from backup", List.of(),
                model.modelId(), model.modelName(), 10, 5, false);
        });

        assertTrue(res.fallbackUsed());
        assertEquals("gpt-fallback", res.modelName());
        assertEquals("ok from backup", res.content());
    }

    @Test
    void costCalculationUsesPer1kPricing() {
        BigDecimal cost = ModelGatewayService.calculateCost(
            1500, 500, new BigDecimal("0.002000"), new BigDecimal("0.006000"));
        assertEquals(0, new BigDecimal("0.006000").compareTo(cost));
    }

    @Test
    void builtInPresetsCoverAllAdapters() {
        var presets = ModelGatewayService.builtInPresets();
        assertEquals(9, presets.size());
        assertTrue(presets.stream().anyMatch(p -> "deepseek".equals(p.get("code")) && "OPENAI_API".equals(p.get("adapterType"))));
        assertTrue(presets.stream().anyMatch(p -> "mcp".equals(p.get("code")) && "MCP".equals(p.get("adapterType"))));
        assertTrue(presets.stream().anyMatch(p -> "codex_cli".equals(p.get("code")) && "CLI".equals(p.get("adapterType"))));
        assertTrue(presets.stream().anyMatch(p -> "claude_cli".equals(p.get("code")) && "CLI".equals(p.get("adapterType"))));
    }

    @Test
    void commandArgsAndPromptFormatting() {
        assertEquals(List.of("codex", "exec", "{prompt}"), ModelGatewayService.parseCommandArgs("codex exec \"{prompt}\""));
        assertEquals(List.of("claude", "-p"), ModelGatewayService.parseCommandArgs("claude -p"));
        String prompt = ModelGatewayService.formatMessagesAsPrompt(List.of(
            java.util.Map.of("role", "system", "content", "sys"),
            java.util.Map.of("role", "user", "content", "hello")
        ));
        assertTrue(prompt.contains("[system]\nsys"));
        assertTrue(prompt.contains("[user]\nhello"));
    }
}
