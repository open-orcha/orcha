-- A post on a task thread can say that it asks a person something ("Blocked" in the task list).
-- true: the task waits for a person's answer; false: the agent takes its question back; NULL: neither.
ALTER TABLE task_messages ADD COLUMN asks_person BOOLEAN;
