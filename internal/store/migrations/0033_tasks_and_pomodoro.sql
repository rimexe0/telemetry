-- Goals, tasks, pomodoro sessions and earned distractions (owner decision
-- 2026-11-29, tasks-and-pomodoro.md). Everything here is history: rows are
-- added, a goal or task is archived by setting a time, a plan is replaced by
-- a newer row, and nothing is deleted. The old planning tables stay as they
-- were.

CREATE TABLE IF NOT EXISTS goals (
    id BIGSERIAL PRIMARY KEY,
    title TEXT NOT NULL,
    serves BIGINT[] NOT NULL DEFAULT '{}',
    position INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    archived_at TIMESTAMPTZ,
    CONSTRAINT goals_title_check CHECK (char_length(title) BETWEEN 1 AND 200)
);

CREATE TABLE IF NOT EXISTS work_tasks (
    id BIGSERIAL PRIMARY KEY,
    title TEXT NOT NULL,
    goal_id BIGINT REFERENCES goals (id),
    kind TEXT NOT NULL DEFAULT 'repeating',
    weekdays SMALLINT[] NOT NULL DEFAULT '{}',
    min_minutes INTEGER NOT NULL DEFAULT 0,
    max_minutes INTEGER NOT NULL DEFAULT 0,
    default_minutes INTEGER NOT NULL DEFAULT 0,
    level2_minutes INTEGER,
    level3_minutes INTEGER,
    notes TEXT NOT NULL DEFAULT '',
    position INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    archived_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    CONSTRAINT work_tasks_title_check CHECK (char_length(title) BETWEEN 1 AND 200),
    CONSTRAINT work_tasks_kind_check CHECK (kind IN ('one_off', 'repeating', 'progressing')),
    CONSTRAINT work_tasks_minutes_check CHECK (min_minutes >= 0 AND max_minutes >= 0 AND default_minutes >= 0
        AND min_minutes <= 1440 AND max_minutes <= 1440 AND default_minutes <= 1440)
);

-- What a task's work looks like, learned from the owner's answers in the
-- wind-down ("yes, this was for the task") or set by hand.
CREATE TABLE IF NOT EXISTS task_targets (
    id BIGSERIAL PRIMARY KEY,
    task_id BIGINT NOT NULL REFERENCES work_tasks (id),
    kind TEXT NOT NULL,
    value TEXT NOT NULL,
    session_id BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    removed_at TIMESTAMPTZ,
    CONSTRAINT task_targets_kind_check CHECK (kind IN ('app', 'site', 'thread', 'project'))
);

CREATE UNIQUE INDEX IF NOT EXISTS task_targets_unique ON task_targets (task_id, kind, value) WHERE removed_at IS NULL;

CREATE TABLE IF NOT EXISTS earn_plans (
    id BIGSERIAL PRIMARY KEY,
    day DATE NOT NULL,
    dead BOOLEAN NOT NULL DEFAULT false,
    items JSONB NOT NULL DEFAULT '[]',
    confirmed_at TIMESTAMPTZ,
    source TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS earn_plans_day_index ON earn_plans (day, id DESC);

CREATE TABLE IF NOT EXISTS pomodoros (
    id BIGSERIAL PRIMARY KEY,
    kind TEXT NOT NULL,
    task_id BIGINT REFERENCES work_tasks (id),
    day DATE NOT NULL,
    started_at TIMESTAMPTZ NOT NULL,
    minutes INTEGER NOT NULL,
    half BOOLEAN NOT NULL DEFAULT false,
    extended_at TIMESTAMPTZ,
    break_minutes INTEGER NOT NULL,
    long_break BOOLEAN NOT NULL DEFAULT false,
    ended_at TIMESTAMPTZ,
    end_reason TEXT NOT NULL DEFAULT '',
    urgent_at TIMESTAMPTZ,
    color_minutes DOUBLE PRECISION NOT NULL DEFAULT 0,
    gray_minutes DOUBLE PRECISION NOT NULL DEFAULT 0,
    grayscale BOOLEAN NOT NULL DEFAULT false,
    answer TEXT NOT NULL DEFAULT '',
    note TEXT NOT NULL DEFAULT '',
    answered_at TIMESTAMPTZ,
    insights JSONB,
    backdated_from TIMESTAMPTZ,
    source TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT pomodoros_kind_check CHECK (kind IN ('work', 'window', 'free')),
    CONSTRAINT pomodoros_answer_check CHECK (answer IN ('', 'yes', 'partly', 'no'))
);

CREATE INDEX IF NOT EXISTS pomodoros_day_index ON pomodoros (day, started_at);

CREATE TABLE IF NOT EXISTS earn_events (
    id BIGSERIAL PRIMARY KEY,
    day DATE NOT NULL,
    kind TEXT NOT NULL,
    ref TEXT NOT NULL DEFAULT '',
    at TIMESTAMPTZ NOT NULL DEFAULT now(),
    note TEXT NOT NULL DEFAULT '',
    source TEXT NOT NULL DEFAULT '',
    CONSTRAINT earn_events_kind_check CHECK (kind IN ('task_done', 'task_undone', 'recovery', 'urgent_break'))
);

CREATE INDEX IF NOT EXISTS earn_events_day_index ON earn_events (day, at);

-- Insights an agent wrote for a session, a day, a week or a month. The
-- newest per scope and key is shown; older ones stay.
CREATE TABLE IF NOT EXISTS review_insights (
    id BIGSERIAL PRIMARY KEY,
    scope TEXT NOT NULL,
    key TEXT NOT NULL,
    text TEXT NOT NULL,
    author TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT review_insights_scope_check CHECK (scope IN ('session', 'day', 'week', 'month')),
    CONSTRAINT review_insights_text_check CHECK (char_length(text) BETWEEN 1 AND 8000)
);

CREATE INDEX IF NOT EXISTS review_insights_key_index ON review_insights (scope, key, id DESC);

ALTER TABLE habits ADD COLUMN IF NOT EXISTS group_name TEXT NOT NULL DEFAULT '';
ALTER TABLE habits ADD COLUMN IF NOT EXISTS goal_id BIGINT REFERENCES goals (id);
ALTER TABLE habits ADD COLUMN IF NOT EXISTS task_id BIGINT REFERENCES work_tasks (id);

ALTER TABLE agent_changes DROP CONSTRAINT IF EXISTS agent_changes_kind_check;
ALTER TABLE agent_changes ADD CONSTRAINT agent_changes_kind_check
    CHECK (kind IN ('blocklist', 'labels', 'tasks', 'plan', 'follow_ups', 'rules', 'schedule', 'opening', 'habits',
        'goals', 'work_tasks', 'earn_plan'));
