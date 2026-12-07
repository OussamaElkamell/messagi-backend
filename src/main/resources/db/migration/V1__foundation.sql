-- Phase 1 foundation: identity, sessions, organizations, membership, invitations, audit.
-- Conventions: UUID primary keys (UUIDv7, assigned by the application), timestamptz in UTC,
-- created_at/updated_at on mutable rows, optimistic-locking `version`, soft delete via deleted_at.

-- ---------------------------------------------------------------- users
CREATE TABLE users (
    id                uuid PRIMARY KEY,
    email             varchar(320) NOT NULL,
    password_hash     varchar(100) NOT NULL,
    display_name      varchar(80)  NOT NULL,
    avatar_url        varchar(1024),
    email_verified_at timestamptz,
    status            varchar(16)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    last_seen_at      timestamptz,
    created_at        timestamptz  NOT NULL,
    updated_at        timestamptz  NOT NULL,
    deleted_at        timestamptz,
    version           bigint       NOT NULL DEFAULT 0,
    CONSTRAINT ck_users_email_lowercase CHECK (email = lower(email))
);
-- Emails are stored lower-cased; uniqueness only among non-deleted accounts.
CREATE UNIQUE INDEX ux_users_email ON users (email) WHERE deleted_at IS NULL;

-- ---------------------------------------------------------------- refresh tokens (rotating, grouped in families = sessions)
CREATE TABLE refresh_tokens (
    id                 uuid PRIMARY KEY,
    user_id            uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    family_id          uuid        NOT NULL,
    token_hash         char(64)    NOT NULL,
    expires_at         timestamptz NOT NULL,
    session_started_at timestamptz NOT NULL,
    revoked_at         timestamptz,
    revoked_reason     varchar(32),
    replaced_by_id     uuid,
    user_agent         varchar(512),
    ip_address         varchar(64),
    created_at         timestamptz NOT NULL,
    updated_at         timestamptz NOT NULL,
    version            bigint      NOT NULL DEFAULT 0,
    CONSTRAINT ux_refresh_tokens_hash UNIQUE (token_hash)
);
CREATE INDEX ix_refresh_tokens_family ON refresh_tokens (family_id);
CREATE INDEX ix_refresh_tokens_user_active ON refresh_tokens (user_id) WHERE revoked_at IS NULL;

-- ---------------------------------------------------------------- single-use email tokens (verification, password reset)
CREATE TABLE user_tokens (
    id         uuid PRIMARY KEY,
    user_id    uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    purpose    varchar(32) NOT NULL CHECK (purpose IN ('EMAIL_VERIFICATION', 'PASSWORD_RESET')),
    token_hash char(64)    NOT NULL,
    expires_at timestamptz NOT NULL,
    used_at    timestamptz,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    version    bigint      NOT NULL DEFAULT 0,
    CONSTRAINT ux_user_tokens_hash UNIQUE (token_hash)
);
CREATE INDEX ix_user_tokens_open ON user_tokens (user_id, purpose) WHERE used_at IS NULL;

-- ---------------------------------------------------------------- organizations (tenants)
CREATE TABLE organizations (
    id         uuid PRIMARY KEY,
    name       varchar(120) NOT NULL,
    slug       varchar(64)  NOT NULL CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    plan       varchar(32)  NOT NULL DEFAULT 'FREE',
    created_at timestamptz  NOT NULL,
    updated_at timestamptz  NOT NULL,
    deleted_at timestamptz,
    version    bigint       NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX ux_organizations_slug ON organizations (slug) WHERE deleted_at IS NULL;

CREATE TABLE organization_members (
    id              uuid PRIMARY KEY,
    organization_id uuid        NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    user_id         uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    role            varchar(16) NOT NULL CHECK (role IN ('OWNER', 'ADMIN', 'SUPERVISOR', 'AGENT')),
    created_at      timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL,
    version         bigint      NOT NULL DEFAULT 0,
    CONSTRAINT ux_org_members_org_user UNIQUE (organization_id, user_id)
);
CREATE INDEX ix_org_members_user ON organization_members (user_id);
-- Exactly one owner per organization.
CREATE UNIQUE INDEX ux_org_members_single_owner ON organization_members (organization_id) WHERE role = 'OWNER';

CREATE TABLE organization_invitations (
    id                 uuid PRIMARY KEY,
    organization_id    uuid         NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    email              varchar(320) NOT NULL CHECK (email = lower(email)),
    role               varchar(16)  NOT NULL CHECK (role IN ('ADMIN', 'SUPERVISOR', 'AGENT')),
    token_hash         char(64)     NOT NULL,
    invited_by_user_id uuid         REFERENCES users (id) ON DELETE SET NULL,
    expires_at         timestamptz  NOT NULL,
    accepted_at        timestamptz,
    revoked_at         timestamptz,
    created_at         timestamptz  NOT NULL,
    updated_at         timestamptz  NOT NULL,
    version            bigint       NOT NULL DEFAULT 0,
    CONSTRAINT ux_invitations_hash UNIQUE (token_hash)
);
-- At most one open invitation per email per organization.
CREATE UNIQUE INDEX ux_invitations_open ON organization_invitations (organization_id, email)
    WHERE accepted_at IS NULL AND revoked_at IS NULL;

-- ---------------------------------------------------------------- audit log (append-only)
CREATE TABLE audit_logs (
    id              uuid PRIMARY KEY,
    organization_id uuid REFERENCES organizations (id) ON DELETE CASCADE,
    actor_user_id   uuid REFERENCES users (id) ON DELETE SET NULL,
    action          varchar(64) NOT NULL,
    target_type     varchar(32),
    target_id       uuid,
    metadata        jsonb       NOT NULL DEFAULT '{}'::jsonb,
    ip_address      varchar(64),
    user_agent      varchar(512),
    created_at      timestamptz NOT NULL
);
CREATE INDEX ix_audit_logs_org_time ON audit_logs (organization_id, created_at DESC, id DESC);
CREATE INDEX ix_audit_logs_actor_time ON audit_logs (actor_user_id, created_at DESC);
