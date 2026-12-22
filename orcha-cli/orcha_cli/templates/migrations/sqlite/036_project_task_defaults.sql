-- Project settings for new tasks: Autonomy and Send to QA (SQLite twin of
-- 106_project_task_defaults.sql).
--
-- container_task_defaults holds one row per project that changed them; no row means both are OFF,
-- so every existing project starts OFF, also one whose retired containers.autonomy_level is 'full'.
-- Autonomy ON needs Send to QA ON; the CHECK says so too.
--
-- A task that took the project's values carries autonomy_source='project'. Everything below applies
-- to those tasks only: the helper tree, the QA hold, the person's own words (task_intents), the
-- changes to the definition of done and the actions a person allowed.

CREATE TABLE container_task_defaults (
    container_id UUID PRIMARY KEY NOT NULL REFERENCES containers(id) ON DELETE CASCADE,
    autonomy TEXT NOT NULL DEFAULT 'off',
    send_to_qa TEXT NOT NULL DEFAULT 'off',
    max_failed_qa_rounds INTEGER NOT NULL DEFAULT 3,
    revision INTEGER NOT NULL DEFAULT 1,
    updated_at TIMESTAMPTZ,
    updated_by_agent_id UUID REFERENCES agents(id) ON DELETE SET NULL,
    CONSTRAINT container_task_defaults_autonomy_check CHECK (autonomy IN ('off','on')),
    CONSTRAINT container_task_defaults_send_to_qa_check CHECK (send_to_qa IN ('off','on')),
    CONSTRAINT container_task_defaults_pair_check CHECK (autonomy = 'off' OR send_to_qa = 'on'),
    CONSTRAINT container_task_defaults_rounds_check CHECK (max_failed_qa_rounds BETWEEN 1 AND 10)
);

ALTER TABLE tasks ADD COLUMN autonomy_source TEXT;
ALTER TABLE tasks ADD COLUMN qa_hold JSONB;
ALTER TABLE tasks ADD COLUMN helper_parent_task_id UUID REFERENCES tasks(id) ON DELETE SET NULL;
ALTER TABLE tasks ADD COLUMN helper_level INTEGER NOT NULL DEFAULT 0;
ALTER TABLE tasks ADD COLUMN helper_count INTEGER NOT NULL DEFAULT 0;
CREATE INDEX tasks_helper_parent ON tasks (helper_parent_task_id);

CREATE TABLE task_intents (
    id UUID PRIMARY KEY NOT NULL,
    task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
    kind TEXT NOT NULL,
    author_id UUID REFERENCES agents(id) ON DELETE SET NULL,
    body TEXT NOT NULL,
    source_message_id UUID,
    source_turn_id UUID,
    source_request_id UUID,
    inherited_from_id UUID,
    created_at TIMESTAMPTZ NOT NULL,
    handled_at TIMESTAMPTZ,
    handled_by_agent_id UUID REFERENCES agents(id) ON DELETE SET NULL,
    handled_note TEXT,
    CONSTRAINT task_intents_kind_check CHECK (kind IN ('prompt','message'))
);
CREATE INDEX task_intents_task ON task_intents (task_id, created_at);

CREATE TABLE task_dod_changes (
    id UUID PRIMARY KEY NOT NULL,
    task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
    intent_id UUID NOT NULL REFERENCES task_intents(id) ON DELETE CASCADE,
    before_text TEXT NOT NULL,
    after_text TEXT NOT NULL,
    reason TEXT NOT NULL,
    changed_by_agent_id UUID REFERENCES agents(id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX task_dod_changes_task ON task_dod_changes (task_id, created_at);

CREATE TABLE task_action_permissions (
    id UUID PRIMARY KEY NOT NULL,
    task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
    action TEXT NOT NULL,
    detail TEXT NOT NULL,
    intent_id UUID NOT NULL REFERENCES task_intents(id) ON DELETE CASCADE,
    granted_by_agent_id UUID REFERENCES agents(id) ON DELETE SET NULL,
    recorded_by_agent_id UUID REFERENCES agents(id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT task_action_permissions_action_check
        CHECK (action IN ('merge','publish','deploy','destructive'))
);
CREATE INDEX task_action_permissions_task ON task_action_permissions (task_id, created_at);

-- How long the author expects this QA run to take, and the extensions it used:
-- {minutes, why, extensions, extended_at}. NULL on every other request.
ALTER TABLE qa_requests ADD COLUMN time_plan JSONB;

-- QA of work without a screen: a verdict with the output that shows it, and no device session.
CREATE TABLE qa_output_verdicts (
    id UUID PRIMARY KEY NOT NULL,
    request_id UUID NOT NULL REFERENCES qa_requests(id) ON DELETE CASCADE,
    line_index INTEGER NOT NULL,
    verdict TEXT NOT NULL,
    command TEXT,
    output TEXT NOT NULL,
    agent_id UUID REFERENCES agents(id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT qa_output_verdicts_verdict_check
        CHECK (verdict IN ('pass','fail','blocked','inconclusive'))
);
CREATE INDEX qa_output_verdicts_request ON qa_output_verdicts (request_id, line_index, created_at);

INSERT OR IGNORE INTO schema_migrations (version)
VALUES ('036_project_task_defaults.sql'), ('106_project_task_defaults.sql');
