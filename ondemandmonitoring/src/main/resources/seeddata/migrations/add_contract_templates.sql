CREATE TABLE IF NOT EXISTS contract_templates (
    id uuid PRIMARY KEY,
    version_number integer GENERATED ALWAYS AS IDENTITY UNIQUE,
    name varchar(255) NOT NULL CHECK (btrim(name) <> ''),
    description varchar(1000),
    change_note varchar(1000),
    status varchar(12) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','ACTIVE','ARCHIVED')),
    original_file_name varchar(255) NOT NULL,
    s3_bucket varchar(255) NOT NULL,
    s3_key text NOT NULL UNIQUE,
    content_type varchar(128) NOT NULL,
    file_size bigint NOT NULL CHECK (file_size BETWEEN 1 AND 10485760),
    checksum_sha256 char(64) NOT NULL,
    created_by varchar(255) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_by varchar(255) NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    activated_by varchar(255),
    activated_at timestamptz,
    archived_by varchar(255),
    archived_at timestamptz,
    version bigint NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_contract_templates_one_active
    ON contract_templates (status) WHERE status='ACTIVE';

CREATE TABLE IF NOT EXISTS contract_template_events (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    template_id uuid NOT NULL REFERENCES contract_templates(id),
    actor_id varchar(255) NOT NULL,
    action varchar(32) NOT NULL,
    order_id varchar(255),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
