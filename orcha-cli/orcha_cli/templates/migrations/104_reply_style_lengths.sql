-- Reply style, length choices (reply_style.py): a conversation or a task thread can also pick
-- one_sentence, few_lines or expand. The project setting (containers.reply_style) keeps its
-- three values, so only the two thread constraints are replaced. No row changes.

ALTER TABLE conversations DROP CONSTRAINT IF EXISTS conversations_reply_style_check;
ALTER TABLE conversations ADD CONSTRAINT conversations_reply_style_check
    CHECK (reply_style IN ('normal','caveman','asd_ste100','one_sentence','few_lines','expand'));
ALTER TABLE tasks DROP CONSTRAINT IF EXISTS tasks_reply_style_check;
ALTER TABLE tasks ADD CONSTRAINT tasks_reply_style_check
    CHECK (reply_style IN ('normal','caveman','asd_ste100','one_sentence','few_lines','expand'));
