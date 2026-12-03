-- V9: AI 模型供应商多适配器支持（OPENAI_API / MCP / CLI）与预设模板

ALTER TABLE ai_provider
    ALTER COLUMN base_url SET DEFAULT '',
    ADD COLUMN IF NOT EXISTS adapter_type text NOT NULL DEFAULT 'OPENAI_API' CHECK (adapter_type IN ('OPENAI_API', 'MCP', 'CLI')),
    ADD COLUMN IF NOT EXISTS preset_code text,
    ADD COLUMN IF NOT EXISTS cli_command text,
    ADD COLUMN IF NOT EXISTS mcp_endpoint text,
    ADD COLUMN IF NOT EXISTS extra_config text;
