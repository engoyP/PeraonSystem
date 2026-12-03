-- V8: AI 中台（模型网关、知识库、权限）

CREATE TABLE ai_provider (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name text NOT NULL UNIQUE,
    base_url text NOT NULL,
    api_key_encrypted text,
    enabled boolean NOT NULL DEFAULT true,
    daily_token_limit integer NOT NULL DEFAULT 0 CHECK (daily_token_limit >= 0),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE ai_model (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    provider_id bigint NOT NULL REFERENCES ai_provider(id) ON DELETE CASCADE,
    model_name text NOT NULL,
    model_type text NOT NULL CHECK (model_type IN ('chat', 'embedding')),
    context_length integer NOT NULL DEFAULT 8192 CHECK (context_length > 0),
    input_price_per_1k numeric(12, 6) NOT NULL DEFAULT 0 CHECK (input_price_per_1k >= 0),
    output_price_per_1k numeric(12, 6) NOT NULL DEFAULT 0 CHECK (output_price_per_1k >= 0),
    enabled boolean NOT NULL DEFAULT true,
    UNIQUE (provider_id, model_name)
);

CREATE TABLE ai_route (
    scene text PRIMARY KEY CHECK (scene IN ('qa', 'agent', 'report', 'embedding')),
    primary_model_id bigint REFERENCES ai_model(id) ON DELETE SET NULL,
    fallback_model_id bigint REFERENCES ai_model(id) ON DELETE SET NULL,
    system_prompt text,
    prompt_version integer NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT now()
);

INSERT INTO ai_route (scene, system_prompt, prompt_version) VALUES
    ('qa', '你是制造管理平台的知识问答助手。仅基于检索到的资料和系统数据回答，引用时标注来源编号 [1][2]。无依据时明确说明。用简明中文回答。', 1),
    ('agent', '你是制造管理平台的业务智能体。通过调用业务工具查询生产、品质、人员和知识库数据，严格遵守当前用户权限，不得编造数据或执行写操作。引用知识库内容时标注 [1][2]。用简明中文回答。', 1),
    ('report', '你是制造管理平台的报表助手。基于系统实时数据生成结构化 Markdown 日报或周报，突出关键指标、异常风险与待办事项。', 1),
    ('embedding', NULL, 1)
ON CONFLICT (scene) DO NOTHING;

CREATE TABLE ai_call_log (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    scene text NOT NULL,
    model_id bigint REFERENCES ai_model(id) ON DELETE SET NULL,
    model_name text,
    user_id bigint REFERENCES app_user(id) ON DELETE SET NULL,
    department_id bigint REFERENCES department(id) ON DELETE SET NULL,
    prompt_tokens integer NOT NULL DEFAULT 0,
    completion_tokens integer NOT NULL DEFAULT 0,
    total_tokens integer NOT NULL DEFAULT 0,
    latency_ms integer NOT NULL DEFAULT 0,
    status text NOT NULL,
    cost_cny numeric(12, 6) NOT NULL DEFAULT 0,
    error_message text,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ai_call_log_created_idx ON ai_call_log(created_at DESC);
CREATE INDEX ai_call_log_scene_idx ON ai_call_log(scene, created_at DESC);
CREATE INDEX ai_call_log_user_idx ON ai_call_log(user_id, created_at DESC);

CREATE TABLE kb_collection (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code text NOT NULL UNIQUE,
    name text NOT NULL,
    description text,
    department_id bigint REFERENCES department(id),
    shared_all boolean NOT NULL DEFAULT true,
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now()
);

INSERT INTO kb_collection (code, name, description, shared_all, active) VALUES
    ('DEFAULT', '企业通用知识库', '受控资料与工艺 SOP 知识库', true, true),
    ('QUALITY_CASES', '品质异常案例库', '已结案并发布的品质异常案例', true, true)
ON CONFLICT (code) DO NOTHING;

CREATE TABLE kb_chunk (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    collection_id bigint NOT NULL REFERENCES kb_collection(id) ON DELETE CASCADE,
    document_version_id bigint REFERENCES document_version(id) ON DELETE CASCADE,
    source_type text NOT NULL CHECK (source_type IN ('DOCUMENT', 'QUALITY_CASE', 'MANUAL')),
    source_id bigint,
    title text NOT NULL,
    heading_path text,
    page_no integer,
    chunk_index integer NOT NULL DEFAULT 0,
    content text NOT NULL,
    embedding vector(1536),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX kb_chunk_collection_idx ON kb_chunk(collection_id);
CREATE INDEX kb_chunk_doc_version_idx ON kb_chunk(document_version_id);
CREATE INDEX kb_chunk_source_idx ON kb_chunk(source_type, source_id);
CREATE INDEX kb_chunk_fts_idx ON kb_chunk USING gin (to_tsvector('simple', content));
CREATE INDEX kb_chunk_embedding_hnsw ON kb_chunk USING hnsw (embedding vector_cosine_ops);

-- AI 权限配置
INSERT INTO role_permission (role_id, permission)
SELECT r.id, p.permission
FROM (VALUES
    ('system-admin', 'ai.manage'),
    ('system-admin', 'kb.manage'),
    ('document-admin', 'kb.manage')
) AS p(code, permission)
JOIN access_role r ON r.code = p.code
ON CONFLICT DO NOTHING;

INSERT INTO role_permission (role_id, permission)
SELECT r.id, 'ai.use'
FROM access_role r
ON CONFLICT DO NOTHING;
