-- 只有通过学生端核验后签发的平台会话才绑定个人课表。
ALTER TABLE app_session ADD COLUMN IF NOT EXISTS school_owner bigint REFERENCES school_identity ON DELETE SET NULL;
ALTER TABLE app_session ADD COLUMN IF NOT EXISTS school_device bytea;
CREATE TABLE academic.school_lane (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 subject bytea NOT NULL,
 priority smallint NOT NULL,
 queued_at timestamptz NOT NULL DEFAULT now(),
 expires timestamptz NOT NULL DEFAULT now()+interval '45 seconds',
 active boolean NOT NULL DEFAULT false,
 requested timestamptz,
 running boolean NOT NULL DEFAULT false
);
CREATE UNIQUE INDEX school_one_operation ON academic.school_lane(running) WHERE running;
CREATE UNIQUE INDEX school_one_identity ON academic.school_lane(subject) WHERE active;
CREATE TABLE academic.school_health (
 school text PRIMARY KEY CHECK(school='hitwh'),
 failures integer NOT NULL DEFAULT 0,
 paused_until timestamptz,
 reason text
);
INSERT INTO academic.school_health(school) VALUES ('hitwh');
