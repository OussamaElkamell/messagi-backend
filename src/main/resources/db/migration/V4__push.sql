-- Web Push: notifications that reach a phone or computer while Messagi is closed.

-- The server's VAPID key pair, created by the application on first use. One row: replacing it
-- would silently invalidate every subscription below.
CREATE TABLE push_keys (
    id          smallint PRIMARY KEY CHECK (id = 1),
    public_key  varchar(100) NOT NULL,
    private_key varchar(100) NOT NULL,
    created_at  timestamptz  NOT NULL
);

-- One browser or installed app that asked for notifications. It belongs to the sign-in session it
-- was made in (refresh_tokens.family_id) and receives nothing once that session has ended.
CREATE TABLE push_subscriptions (
    id         uuid PRIMARY KEY,
    user_id    uuid          NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    session_id uuid          NOT NULL,
    endpoint   varchar(1024) NOT NULL,
    p256dh     varchar(100)  NOT NULL,
    auth       varchar(32)   NOT NULL,
    created_at timestamptz   NOT NULL,
    updated_at timestamptz   NOT NULL,
    CONSTRAINT ux_push_subscriptions_endpoint UNIQUE (endpoint)
);
CREATE INDEX ix_push_subscriptions_user ON push_subscriptions (user_id);
