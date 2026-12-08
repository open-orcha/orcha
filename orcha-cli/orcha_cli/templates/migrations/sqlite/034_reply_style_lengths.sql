-- Reply style, length choices (SQLite twin of 104_reply_style_lengths.sql): a conversation or a
-- task thread can also pick one_sentence, few_lines or expand. The project setting
-- (containers.reply_style) keeps its three values.
--
-- SQLite cannot change a CHECK constraint in place, and many tables point at tasks, so no table
-- is rebuilt. Each thread table gets a new column with the wider constraint, the stored
-- overrides are copied, the old column is dropped and the new one takes its name
-- (DROP COLUMN / RENAME COLUMN: SQLite 3.35+). Existing overrides are kept.

ALTER TABLE conversations ADD COLUMN reply_style_next TEXT
    CONSTRAINT conversations_reply_style_check
    CHECK (reply_style_next IN ('normal','caveman','asd_ste100','one_sentence','few_lines','expand'));
UPDATE conversations SET reply_style_next = reply_style WHERE reply_style IS NOT NULL;
ALTER TABLE conversations DROP COLUMN reply_style;
ALTER TABLE conversations RENAME COLUMN reply_style_next TO reply_style;

ALTER TABLE tasks ADD COLUMN reply_style_next TEXT
    CONSTRAINT tasks_reply_style_check
    CHECK (reply_style_next IN ('normal','caveman','asd_ste100','one_sentence','few_lines','expand'));
UPDATE tasks SET reply_style_next = reply_style WHERE reply_style IS NOT NULL;
ALTER TABLE tasks DROP COLUMN reply_style;
ALTER TABLE tasks RENAME COLUMN reply_style_next TO reply_style;

INSERT OR IGNORE INTO schema_migrations (version)
VALUES ('034_reply_style_lengths.sql'), ('104_reply_style_lengths.sql');
