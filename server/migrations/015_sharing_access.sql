-- 由开发库管理员按账号 ID 写入。有效期仅限好物分享，与集市分别计算。
CREATE TABLE sharing.temporary_access (
    account_id bigint PRIMARY KEY REFERENCES app_account ON DELETE CASCADE,
    school text NOT NULL CHECK (school='hitwh'),
    granted_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL CHECK (expires_at>granted_at)
);
