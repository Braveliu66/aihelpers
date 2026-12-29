-- 反馈只在本机管理后台展示。账号用于去重和限流，不复制个人资料。
CREATE TABLE management.feedback (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    account bigint NOT NULL REFERENCES app_account ON DELETE CASCADE,
    request_id uuid NOT NULL,
    category text NOT NULL CHECK (category IN ('bug','suggestion','other')),
    content text NOT NULL CHECK (length(content) BETWEEN 1 AND 1000),
    platform text NOT NULL CHECK (platform = 'harmony'),
    version text NOT NULL CHECK (length(version) BETWEEN 1 AND 32),
    created timestamptz NOT NULL DEFAULT now(),
    UNIQUE(account, request_id)
);
CREATE INDEX ON management.feedback(account, created);
CREATE INDEX ON management.feedback(created DESC, id DESC);
