-- A post on a task thread can say that it asks a person something ("Blocked" in the task list).
-- true: the task waits for a person's answer; false: the agent takes its question back; NULL: neither.
ALTER TABLE task_messages ADD COLUMN asks_person BOOLEAN;

-- The task list reads each task's question and open request: without these every row scans both tables.
CREATE INDEX IF NOT EXISTS idx_task_messages_task ON task_messages (task_id, created_at);
CREATE INDEX IF NOT EXISTS idx_requests_originating_task ON requests (originating_task_id);

INSERT OR IGNORE INTO schema_migrations (version)
VALUES ('037_task_message_asks_person.sql'), ('107_task_message_asks_person.sql');
