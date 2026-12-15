CREATE TABLE IF NOT EXISTS mailbox_accounts (
    id TEXT PRIMARY KEY, username TEXT UNIQUE NOT NULL, name TEXT NOT NULL,
    role TEXT NOT NULL, password_hash TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS mailbox_sessions (
    token_hash TEXT PRIMARY KEY, account_id TEXT NOT NULL REFERENCES mailbox_accounts(id),
    device TEXT NOT NULL, expires BIGINT NOT NULL
);
CREATE TABLE IF NOT EXISTS mailbox_links (
    id TEXT PRIMARY KEY, blind_id TEXT NOT NULL REFERENCES mailbox_accounts(id),
    guardian_id TEXT NOT NULL REFERENCES mailbox_accounts(id), state TEXT NOT NULL,
    invite_hash TEXT UNIQUE, invite_expires BIGINT NOT NULL,
    share_location INTEGER NOT NULL, share_snapshot INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS mailbox_links_accounts ON mailbox_links(blind_id, guardian_id, state);
CREATE TABLE IF NOT EXISTS mailbox_sequence (id INTEGER PRIMARY KEY, value BIGINT NOT NULL);
INSERT INTO mailbox_sequence(id, value) VALUES(1, 0) ON CONFLICT(id) DO NOTHING;
CREATE TABLE IF NOT EXISTS mailbox_radio_key (id INTEGER PRIMARY KEY, private_key TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS mailbox_messages (
    id TEXT NOT NULL, link_id TEXT NOT NULL REFERENCES mailbox_links(id), sequence BIGINT UNIQUE NOT NULL,
    kind TEXT NOT NULL, body TEXT NOT NULL, sent_at BIGINT NOT NULL, accepted_at BIGINT NOT NULL,
    expires_at BIGINT NOT NULL, location TEXT, snapshot TEXT, received_at BIGINT, acknowledged_at BIGINT,
    PRIMARY KEY(id, link_id)
);
CREATE INDEX IF NOT EXISTS mailbox_messages_link_sequence ON mailbox_messages(link_id, sequence);
