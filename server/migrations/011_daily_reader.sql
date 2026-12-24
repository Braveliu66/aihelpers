-- 退订只更新偏好，收藏独立保存，不关联学期或学校身份。
CREATE TABLE IF NOT EXISTS ai_daily_reader (
    account_id bigint PRIMARY KEY REFERENCES app_account ON DELETE CASCADE,
    subscribed boolean NOT NULL DEFAULT false,
    read_date date
);

CREATE TABLE IF NOT EXISTS ai_daily_favorite (
    account_id bigint NOT NULL REFERENCES app_account ON DELETE CASCADE,
    item_id text NOT NULL,
    issue_date date NOT NULL,
    title text NOT NULL,
    source text NOT NULL,
    url text NOT NULL,
    original text NOT NULL,
    withdrawn boolean NOT NULL DEFAULT false,
    saved_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (account_id, item_id)
);
CREATE INDEX IF NOT EXISTS ai_daily_favorite_issue ON ai_daily_favorite(issue_date);
