-- AIHOT 与校区、学期无关，仅缓存最新一期，需明确启用。
CREATE TABLE IF NOT EXISTS ai_daily_source (
    singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),
    enabled boolean NOT NULL DEFAULT false,
    issue_date date,
    report jsonb,
    etag text,
    checked_at timestamptz,
    next_check timestamptz NOT NULL DEFAULT '-infinity',
    last_error text,
    CHECK ((report IS NULL) = (issue_date IS NULL))
);
INSERT INTO ai_daily_source DEFAULT VALUES ON CONFLICT DO NOTHING;
