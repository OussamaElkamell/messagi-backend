-- Phase 5: reactions, forwarding, pins, voice messages, message search, notification preferences.

-- One reaction per person and message: reacting again replaces it.
CREATE TABLE message_reactions (
    message_id uuid        NOT NULL REFERENCES messages (id) ON DELETE CASCADE,
    user_id    uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    emoji      varchar(32) NOT NULL,
    created_at timestamptz NOT NULL,
    PRIMARY KEY (message_id, user_id)
);

ALTER TABLE messages
    ADD COLUMN forwarded boolean NOT NULL DEFAULT false,
    ADD COLUMN pinned_at timestamptz,
    ADD COLUMN pinned_by uuid REFERENCES users (id) ON DELETE SET NULL;
CREATE INDEX ix_messages_pinned ON messages (conversation_id, pinned_at DESC) WHERE pinned_at IS NOT NULL;

-- A voice message is an audio file recorded in the app: its length, and its shape as digits 0-9.
ALTER TABLE message_attachments
    ADD COLUMN duration_ms integer CHECK (duration_ms > 0),
    ADD COLUMN waveform varchar(64),
    ADD CONSTRAINT ck_attachments_voice CHECK ((duration_ms IS NULL) = (waveform IS NULL));

-- Search finds any part of a word, in any language: trigrams rather than a language's dictionary.
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX ix_messages_body_trgm ON messages USING gin (body gin_trgm_ops) WHERE deleted_at IS NULL;
CREATE INDEX ix_attachments_name_trgm ON message_attachments USING gin (file_name gin_trgm_ops) WHERE message_id IS NOT NULL;

-- What a person wants on their devices. No row = everything on.
CREATE TABLE notification_preferences (
    user_id         uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    direct_messages boolean     NOT NULL,
    group_messages  boolean     NOT NULL,
    calls           boolean     NOT NULL,
    show_preview    boolean     NOT NULL,
    updated_at      timestamptz NOT NULL
);
