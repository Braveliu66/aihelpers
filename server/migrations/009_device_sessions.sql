-- 各采集进程启动时都会检查迁移，已升级的库无需再次独占账号和会话表。
DO $$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_attribute WHERE attrelid='app_account'::regclass
                   AND attname='school_subject' AND NOT attisdropped) THEN
        -- 首次教务直登不要求普通密码，也不占用采集器的浏览器配置或绑定关系。
        ALTER TABLE app_account ALTER COLUMN password_hash DROP NOT NULL,
            ADD COLUMN school_subject bytea;
        CREATE UNIQUE INDEX account_school_subject ON app_account(school_subject);
    END IF;
    IF NOT EXISTS (SELECT FROM pg_attribute WHERE attrelid='app_session'::regclass
                   AND attname='refresh_digest' AND NOT attisdropped) THEN
        -- 同一设备的两份凭证一起轮换。旧客户端的短票据仍按原期限失效。
        ALTER TABLE app_session ADD COLUMN refresh_digest bytea,
            ADD COLUMN device_until timestamptz,
            ADD COLUMN school_login boolean NOT NULL DEFAULT false;
        CREATE UNIQUE INDEX session_refresh ON app_session(refresh_digest);
        CREATE INDEX session_device_expiry ON app_session(coalesce(device_until,expires_at));
    END IF;
END $$;
