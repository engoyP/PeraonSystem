CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE private_file (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    storage_key uuid NOT NULL UNIQUE,
    filename text NOT NULL,
    content_type text NOT NULL,
    size_bytes bigint NOT NULL CHECK (size_bytes > 0),
    uploaded_by bigint NOT NULL REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE controlled_document (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code text NOT NULL UNIQUE,
    title text NOT NULL,
    category text NOT NULL,
    department_id bigint REFERENCES department(id),
    created_by bigint NOT NULL REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE document_version (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    document_id bigint NOT NULL REFERENCES controlled_document(id),
    version integer NOT NULL CHECK (version > 0),
    file_id bigint NOT NULL UNIQUE REFERENCES private_file(id),
    state text NOT NULL DEFAULT 'DRAFT' CHECK (state IN ('DRAFT','PUBLISHED','ARCHIVED','WITHDRAWN')),
    index_state text NOT NULL DEFAULT 'PENDING' CHECK (index_state IN ('PENDING','INDEXING','READY','FAILED','SKIPPED')),
    index_error text,
    index_started_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz,
    published_by bigint REFERENCES app_user(id),
    UNIQUE (document_id, version)
);
CREATE UNIQUE INDEX one_published_document_version ON document_version(document_id) WHERE state = 'PUBLISHED';
CREATE INDEX document_index_queue ON document_version(id) WHERE state = 'PUBLISHED' AND index_state IN ('PENDING','INDEXING');

CREATE TABLE quality_ticket_document (
    ticket_id bigint NOT NULL REFERENCES quality_ticket(id),
    document_version_id bigint NOT NULL REFERENCES document_version(id),
    linked_by bigint NOT NULL REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(ticket_id, document_version_id)
);

CREATE TABLE quality_ticket_file (
    ticket_id bigint NOT NULL REFERENCES quality_ticket(id),
    file_id bigint NOT NULL UNIQUE REFERENCES private_file(id),
    PRIMARY KEY(ticket_id, file_id)
);

CREATE TABLE document_chunk (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    version_id bigint NOT NULL REFERENCES document_version(id),
    position integer NOT NULL,
    page integer,
    body text NOT NULL,
    embedding vector,
    embedding_model text,
    UNIQUE (version_id, position),
    CHECK ((embedding IS NULL) = (embedding_model IS NULL))
);
CREATE INDEX document_chunk_search ON document_chunk USING gin (body gin_trgm_ops);
