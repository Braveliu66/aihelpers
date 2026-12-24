CREATE TABLE IF NOT EXISTS school_identity (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 school text NOT NULL CHECK(school='hitwh'),
 student text NOT NULL,
 profile_id uuid NOT NULL UNIQUE,
 account_id bigint UNIQUE REFERENCES app_account ON DELETE CASCADE,
 active boolean NOT NULL DEFAULT true,
 background_until timestamptz,
 exam_daily_until date, score_daily_until date,
 UNIQUE(school,student)
);
CREATE TABLE IF NOT EXISTS school_job (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 owner bigint REFERENCES school_identity ON DELETE CASCADE NOT NULL,
 section text NOT NULL CHECK(section IN ('profile','schedule','exams','gpa','scores','progress','cet','innovation')),
 scope text NOT NULL,
 state text NOT NULL DEFAULT 'queued' CHECK(state IN ('queued','running','partial','done','failed','verification','cancelled')),
 reason text, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS school_active_job ON school_job(owner,section,scope)
 WHERE state IN ('queued','running','partial') AND reason IS NULL;
DROP INDEX IF EXISTS school_single_job;
CREATE TABLE IF NOT EXISTS school_record (
 owner bigint REFERENCES school_identity ON DELETE CASCADE NOT NULL,
 section text NOT NULL, scope text NOT NULL, item text NOT NULL,
 data jsonb NOT NULL, revision integer NOT NULL DEFAULT 1,
 checked_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(owner,section,scope,item)
);
CREATE TABLE IF NOT EXISTS school_history (
 owner bigint REFERENCES school_identity ON DELETE CASCADE NOT NULL,
 section text NOT NULL, scope text NOT NULL, item text NOT NULL,
 data jsonb NOT NULL, revision integer NOT NULL, replaced_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(owner,section,scope,item,revision)
);
CREATE TABLE IF NOT EXISTS school_room_batch (
 school text PRIMARY KEY, checked_at timestamptz NOT NULL, term text NOT NULL,
 first_week integer NOT NULL, last_week integer NOT NULL, rooms jsonb NOT NULL
);
CREATE TABLE IF NOT EXISTS school_room_run (
 school text NOT NULL, run_date date NOT NULL, state text NOT NULL, PRIMARY KEY(school,run_date)
);
CREATE TABLE IF NOT EXISTS school_term (
 owner bigint PRIMARY KEY REFERENCES school_identity ON DELETE CASCADE,
 current_term text NOT NULL, previous_term text, checked_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE school_identity ADD COLUMN IF NOT EXISTS cet_release date;
ALTER TABLE school_job ADD COLUMN IF NOT EXISTS periodic boolean NOT NULL DEFAULT false;
