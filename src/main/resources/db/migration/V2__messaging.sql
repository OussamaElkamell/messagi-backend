-- Phase 2: conversations, participants, messages, attachments, user blocks.
-- Every conversation belongs to exactly one organization (tenant). Messages carry a per-conversation
-- sequence number (`seq`) assigned under a row lock on the conversation: it orders history, drives
-- cursor pagination, and makes unread counts and read/delivered receipts simple integer comparisons.

-- ---------------------------------------------------------------- user blocks (global, user to user)
CREATE TABLE user_blocks (
    blocker_id uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    blocked_id uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL,
    PRIMARY KEY (blocker_id, blocked_id),
    CONSTRAINT ck_user_blocks_not_self CHECK (blocker_id <> blocked_id)
);
CREATE INDEX ix_user_blocks_blocked ON user_blocks (blocked_id);

-- ---------------------------------------------------------------- conversations
CREATE TABLE conversations (
    id               uuid PRIMARY KEY,
    organization_id  uuid         NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    type             varchar(16)  NOT NULL CHECK (type IN ('DIRECT', 'GROUP')),
    title            varchar(120),
    -- "<smaller user id>:<larger user id>" for DIRECT conversations: one per pair and organization.
    direct_key       varchar(80),
    created_by       uuid         REFERENCES users (id) ON DELETE SET NULL,
    last_seq         bigint       NOT NULL DEFAULT 0,
    last_activity_at timestamptz  NOT NULL,
    created_at       timestamptz  NOT NULL,
    updated_at       timestamptz  NOT NULL,
    deleted_at       timestamptz,
    version          bigint       NOT NULL DEFAULT 0,
    CONSTRAINT ck_conversations_direct_key CHECK ((type = 'DIRECT') = (direct_key IS NOT NULL)),
    CONSTRAINT ck_conversations_group_title CHECK (type = 'DIRECT' OR title IS NOT NULL)
);
CREATE UNIQUE INDEX ux_conversations_direct ON conversations (organization_id, direct_key)
    WHERE direct_key IS NOT NULL AND deleted_at IS NULL;
CREATE INDEX ix_conversations_org_activity ON conversations (organization_id, last_activity_at DESC, id DESC);

CREATE TABLE conversation_participants (
    id                 uuid PRIMARY KEY,
    conversation_id    uuid        NOT NULL REFERENCES conversations (id) ON DELETE CASCADE,
    user_id            uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    role               varchar(16) NOT NULL CHECK (role IN ('ADMIN', 'MEMBER')),
    joined_at          timestamptz NOT NULL,
    left_at            timestamptz,
    last_read_seq      bigint      NOT NULL DEFAULT 0,
    last_delivered_seq bigint      NOT NULL DEFAULT 0,
    archived_at        timestamptz,
    muted              boolean     NOT NULL DEFAULT false,
    created_at         timestamptz NOT NULL,
    updated_at         timestamptz NOT NULL,
    version            bigint      NOT NULL DEFAULT 0,
    CONSTRAINT ux_conversation_participants UNIQUE (conversation_id, user_id),
    CONSTRAINT ck_participants_read_le_delivered CHECK (last_read_seq <= last_delivered_seq)
);
-- "My conversations" lookups.
CREATE INDEX ix_participants_user_active ON conversation_participants (user_id, conversation_id) WHERE left_at IS NULL;

-- ---------------------------------------------------------------- messages
CREATE TABLE messages (
    id                uuid PRIMARY KEY,
    conversation_id   uuid        NOT NULL REFERENCES conversations (id) ON DELETE CASCADE,
    organization_id   uuid        NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    seq               bigint      NOT NULL,
    sender_user_id    uuid        REFERENCES users (id) ON DELETE SET NULL,
    kind              varchar(16) NOT NULL CHECK (kind IN ('USER', 'SYSTEM')),
    body              text CHECK (char_length(body) <= 4000),
    system_event      varchar(32),
    system_data       jsonb,
    reply_to_id       uuid        REFERENCES messages (id) ON DELETE SET NULL,
    -- Client-generated id that makes sending idempotent across retries.
    client_message_id varchar(64),
    edited_at         timestamptz,
    deleted_at        timestamptz,
    created_at        timestamptz NOT NULL,
    updated_at        timestamptz NOT NULL,
    version           bigint      NOT NULL DEFAULT 0,
    CONSTRAINT ux_messages_conversation_seq UNIQUE (conversation_id, seq),
    CONSTRAINT ck_messages_system CHECK ((kind = 'SYSTEM') = (system_event IS NOT NULL))
);
CREATE UNIQUE INDEX ux_messages_client_id ON messages (sender_user_id, client_message_id)
    WHERE client_message_id IS NOT NULL;

-- ---------------------------------------------------------------- attachments (bytes live in object storage)
CREATE TABLE message_attachments (
    id               uuid PRIMARY KEY,
    organization_id  uuid         NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    conversation_id  uuid         NOT NULL REFERENCES conversations (id) ON DELETE CASCADE,
    message_id       uuid         REFERENCES messages (id) ON DELETE CASCADE,
    uploader_user_id uuid         REFERENCES users (id) ON DELETE SET NULL,
    object_key       varchar(512) NOT NULL,
    file_name        varchar(255) NOT NULL,
    content_type     varchar(127) NOT NULL,
    size_bytes       bigint       NOT NULL CHECK (size_bytes > 0),
    kind             varchar(16)  NOT NULL CHECK (kind IN ('IMAGE', 'VIDEO', 'AUDIO', 'DOCUMENT')),
    width            integer CHECK (width > 0),
    height           integer CHECK (height > 0),
    status           varchar(16)  NOT NULL CHECK (status IN ('PENDING', 'READY')),
    created_at       timestamptz  NOT NULL,
    updated_at       timestamptz  NOT NULL,
    version          bigint       NOT NULL DEFAULT 0,
    CONSTRAINT ux_message_attachments_key UNIQUE (object_key)
);
CREATE INDEX ix_attachments_message ON message_attachments (message_id) WHERE message_id IS NOT NULL;
-- Shared media/files of a conversation, newest first.
CREATE INDEX ix_attachments_conversation ON message_attachments (conversation_id, kind, created_at DESC)
    WHERE message_id IS NOT NULL;
-- Cleanup of abandoned uploads.
CREATE INDEX ix_attachments_unclaimed ON message_attachments (created_at) WHERE message_id IS NULL;
