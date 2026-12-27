-- Paired phones: each phone that pairs with a self-hosted project gets its own key. The keys
-- live in device_tokens next to the cloud device tokens; `kind` keeps the two apart, so a
-- cloud token never opens a local project and a phone key never passes the cloud sign-in.

ALTER TABLE device_tokens ADD COLUMN kind TEXT NOT NULL DEFAULT 'cloud';
ALTER TABLE device_tokens ADD COLUMN platform TEXT;
CREATE INDEX device_tokens_phones ON device_tokens (container_id, kind) WHERE revoked_at IS NULL;

INSERT OR IGNORE INTO schema_migrations (version)
VALUES ('039_paired_phones.sql'), ('109_paired_phones.sql');
