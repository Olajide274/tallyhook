-- This migration adds tenant-scoped webhook endpoints, deliveries, and an append-only attempt log.
CREATE TABLE webhook_endpoints (
    id UUID NOT NULL,
    tenant_id TEXT NOT NULL,
    url TEXT NOT NULL CHECK (char_length(url) <= 2048),
    description TEXT NOT NULL DEFAULT '' CHECK (char_length(description) <= 500),
    event_types TEXT[] NOT NULL DEFAULT '{}',
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    secret_ciphertext TEXT NOT NULL,
    secret_key_id TEXT NOT NULL,
    previous_secret_ciphertext TEXT,
    previous_secret_key_id TEXT,
    previous_secret_expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT webhook_endpoints_previous_secret_all_or_none CHECK (
        (previous_secret_ciphertext IS NULL
            AND previous_secret_key_id IS NULL
            AND previous_secret_expires_at IS NULL)
        OR (previous_secret_ciphertext IS NOT NULL
            AND previous_secret_key_id IS NOT NULL
            AND previous_secret_expires_at IS NOT NULL)
    )
);

CREATE INDEX webhook_endpoints_by_tenant_enabled
    ON webhook_endpoints (tenant_id, enabled);

CREATE TABLE webhook_deliveries (
    id UUID NOT NULL,
    tenant_id TEXT NOT NULL,
    endpoint_id UUID NOT NULL,
    event_id UUID NOT NULL,
    event_type TEXT NOT NULL,
    payload JSONB NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'IN_PROGRESS', 'SUCCEEDED', 'DEAD')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    claimed_until TIMESTAMPTZ,
    last_status_code INTEGER,
    last_error TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    delivered_at TIMESTAMPTZ,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT webhook_deliveries_one_per_endpoint_event UNIQUE (tenant_id, endpoint_id, event_id),
    FOREIGN KEY (tenant_id, endpoint_id) REFERENCES webhook_endpoints (tenant_id, id)
);

CREATE INDEX webhook_deliveries_due
    ON webhook_deliveries (next_attempt_at)
    WHERE status = 'PENDING';

CREATE INDEX webhook_deliveries_in_progress
    ON webhook_deliveries (claimed_until)
    WHERE status = 'IN_PROGRESS';

CREATE INDEX webhook_deliveries_by_endpoint_created
    ON webhook_deliveries (tenant_id, endpoint_id, created_at DESC);

CREATE TABLE webhook_delivery_attempts (
    id BIGSERIAL PRIMARY KEY,
    tenant_id TEXT NOT NULL,
    delivery_id UUID NOT NULL,
    attempt_number INTEGER NOT NULL CHECK (attempt_number > 0),
    started_at TIMESTAMPTZ NOT NULL,
    duration_ms INTEGER NOT NULL CHECK (duration_ms >= 0),
    status_code INTEGER,
    outcome TEXT NOT NULL CHECK (
        outcome IN ('SUCCESS', 'HTTP_ERROR', 'TIMEOUT', 'CONNECTION_ERROR', 'BLOCKED_BY_POLICY')
    ),
    error_summary TEXT,
    response_snippet TEXT CHECK (response_snippet IS NULL OR char_length(response_snippet) <= 512),
    FOREIGN KEY (tenant_id, delivery_id) REFERENCES webhook_deliveries (tenant_id, id)
);

CREATE INDEX webhook_attempts_by_delivery
    ON webhook_delivery_attempts (tenant_id, delivery_id, attempt_number);

CREATE FUNCTION protect_webhook_attempt() RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'webhook delivery attempts are append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER webhook_attempts_append_only
    BEFORE UPDATE OR DELETE ON webhook_delivery_attempts
    FOR EACH ROW EXECUTE FUNCTION protect_webhook_attempt();
