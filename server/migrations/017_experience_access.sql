-- 仅由本地管理员按账号 ID 写入。仅供经验分享使用，不改变学校身份或学院。
CREATE TABLE experience.temporary_access (
    account_id bigint PRIMARY KEY REFERENCES app_account ON DELETE CASCADE,
    school text NOT NULL CHECK (school='hitwh'),
    granted_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL CHECK (
        expires_at > granted_at AND expires_at <= granted_at + interval '100 hours'
    )
);

ALTER VIEW experience.people RENAME TO verified_people;
CREATE VIEW experience.people AS
SELECT v.account, coalesce(v.school,t.school) AS school, v.college
FROM experience.verified_people v
JOIN app_account a ON a.id=v.account
LEFT JOIN experience.temporary_access t ON t.account_id=v.account
    AND t.granted_at <= now() AND t.expires_at > now()
    AND a.password_hash IS NOT NULL AND a.school_subject IS NULL AND NOT a.disabled
    AND NOT EXISTS(SELECT FROM school_identity i WHERE i.account_id=v.account);
