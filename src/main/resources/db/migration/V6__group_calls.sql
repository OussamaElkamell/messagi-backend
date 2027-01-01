-- Group voice and video calls. Every participant's browser connects directly to every other one's
-- (a WebRTC mesh), so calls are kept small; the server keeps who is in, and relays signalling.

CREATE TABLE group_calls (
    id               uuid PRIMARY KEY,
    organization_id  uuid        NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    conversation_id  uuid        NOT NULL REFERENCES conversations (id) ON DELETE CASCADE,
    starter_id       uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind             varchar(16) NOT NULL CHECK (kind IN ('AUDIO', 'VIDEO')),
    outcome          varchar(16) CHECK (outcome IN ('COMPLETED', 'MISSED', 'DECLINED', 'CANCELED')),
    -- When a second person joined: talk time starts here.
    answered_at      timestamptz,
    ended_at         timestamptz,
    -- Grows with every change, so clients can ignore news that arrives late.
    revision         bigint      NOT NULL DEFAULT 0,
    created_at       timestamptz NOT NULL,
    updated_at       timestamptz NOT NULL,
    version          bigint      NOT NULL DEFAULT 0,
    CONSTRAINT ck_group_calls_ended CHECK ((ended_at IS NULL) = (outcome IS NULL))
);
-- At most one live call per group.
CREATE UNIQUE INDEX ux_group_calls_live ON group_calls (conversation_id) WHERE ended_at IS NULL;

CREATE TABLE group_call_members (
    id          uuid PRIMARY KEY,
    call_id     uuid        NOT NULL REFERENCES group_calls (id) ON DELETE CASCADE,
    user_id     uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    state       varchar(16) NOT NULL CHECK (state IN ('RINGING', 'JOINED', 'DECLINED', 'MISSED', 'LEFT')),
    -- The browser tab that is in the call: signalling goes to that tab only.
    device      varchar(64),
    joined_at   timestamptz,
    created_at  timestamptz NOT NULL,
    updated_at  timestamptz NOT NULL,
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT ux_group_call_members UNIQUE (call_id, user_id),
    CONSTRAINT ck_group_call_members_joined CHECK (state <> 'JOINED' OR (device IS NOT NULL AND joined_at IS NOT NULL))
);
CREATE INDEX ix_group_call_members_busy ON group_call_members (user_id) WHERE state IN ('RINGING', 'JOINED');
