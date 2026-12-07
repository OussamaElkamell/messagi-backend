-- Phase 3: one-to-one voice and video calls.
-- A call belongs to a DIRECT conversation. Media flows browser to browser (WebRTC); the server
-- only keeps the call's state, relays signalling over the WebSocket, and writes the outcome
-- into the conversation as a system message ("Missed voice call", "Video call · 4:12").

CREATE TABLE calls (
    id               uuid PRIMARY KEY,
    organization_id  uuid        NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    conversation_id  uuid        NOT NULL REFERENCES conversations (id) ON DELETE CASCADE,
    caller_id        uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    callee_id        uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind             varchar(16) NOT NULL CHECK (kind IN ('AUDIO', 'VIDEO')),
    status           varchar(16) NOT NULL CHECK (status IN ('RINGING', 'ACTIVE', 'ENDED')),
    outcome          varchar(16) CHECK (outcome IN ('COMPLETED', 'MISSED', 'DECLINED', 'CANCELED', 'FAILED')),
    -- The browser tab on each side that owns the call: signalling goes to that tab only.
    caller_device    varchar(64) NOT NULL,
    callee_device    varchar(64),
    answered_at      timestamptz,
    ended_at         timestamptz,
    ended_by         uuid        REFERENCES users (id) ON DELETE SET NULL,
    created_at       timestamptz NOT NULL,
    updated_at       timestamptz NOT NULL,
    version          bigint      NOT NULL DEFAULT 0,
    CONSTRAINT ck_calls_parties CHECK (caller_id <> callee_id),
    CONSTRAINT ck_calls_outcome CHECK ((status = 'ENDED') = (outcome IS NOT NULL AND ended_at IS NOT NULL)),
    CONSTRAINT ck_calls_answered CHECK (status <> 'ACTIVE' OR (answered_at IS NOT NULL AND callee_device IS NOT NULL))
);
-- At most one live call per conversation.
CREATE UNIQUE INDEX ux_calls_live_conversation ON calls (conversation_id) WHERE status <> 'ENDED';
CREATE INDEX ix_calls_live_caller ON calls (caller_id) WHERE status <> 'ENDED';
CREATE INDEX ix_calls_live_callee ON calls (callee_id) WHERE status <> 'ENDED';
CREATE INDEX ix_calls_live_status ON calls (status, created_at) WHERE status <> 'ENDED';
