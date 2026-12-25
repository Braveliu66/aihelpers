-- 仅保存发布时收件人和回执，不复制个人学籍、聊天、考试或成绩。
CREATE TABLE management.notice (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    actor text NOT NULL, title text NOT NULL, body text NOT NULL,
    audience jsonb NOT NULL,
    created timestamptz NOT NULL DEFAULT now(),
    withdrawn timestamptz
);
CREATE TABLE management.notice_recipient (
    notice uuid REFERENCES management.notice ON DELETE CASCADE,
    account bigint REFERENCES app_account ON DELETE CASCADE,
    delivered timestamptz, opened timestamptz, deleted boolean NOT NULL DEFAULT false,
    favorite boolean NOT NULL DEFAULT false,
    PRIMARY KEY (notice,account)
);
CREATE INDEX notice_inbox ON management.notice_recipient(account,notice);
CREATE TABLE management.notice_opt_out (
    account bigint PRIMARY KEY REFERENCES app_account ON DELETE CASCADE
);
-- 仅接受稳定去标识键。删除为不可逆标识，阻止其他设备的旧请求恢复消息。
CREATE TABLE management.message_state (
    account bigint REFERENCES app_account ON DELETE CASCADE,
    key text CHECK(key ~ '^[0-9a-f]{64}$'),
    opened boolean NOT NULL DEFAULT false, deleted boolean NOT NULL DEFAULT false,
    favorite boolean NOT NULL DEFAULT false, updated timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(account,key)
);
-- 已核验在读身份及当前目录，未提供的字段不能命中指定筛选条件。
CREATE VIEW management.notice_students AS
SELECT s.account, 'hitwh'::text school,
       coalesce(nullif(v.college,''),d.college) college,
       coalesce(nullif(v.grade,''),d.current_grade,d.reported_grade) grade,
       CASE WHEN nullif(v.college,'') IS NULL OR v.college=d.college THEN d.major END major
FROM academic.verification_subject s
JOIN academic.enrollment_verification v USING(account,subject)
LEFT JOIN academic.student_directory d ON d.owner=s.owner
WHERE v.enrolled AND v.checked_at<=now() AND v.valid_until>now()
  AND NOT EXISTS(SELECT FROM management.notice_opt_out o WHERE o.account=s.account);
-- 与预览、发布共用同一匹配逻辑。空数组代表该维度不限。
CREATE FUNCTION management.notice_audience(a jsonb) RETURNS TABLE(account bigint)
LANGUAGE sql STABLE AS $$
    SELECT id FROM app_account WHERE NOT disabled AND
      (a->>'mode'='all' OR (a->>'mode'='accounts' AND id IN
        (SELECT value::bigint FROM jsonb_array_elements_text(a->'accounts'))))
    UNION ALL
    SELECT s.account FROM management.notice_students s WHERE a->>'mode'='students'
      AND (a->'schools'='[]' OR a->'schools' ? s.school)
      AND (a->'colleges'='[]' OR a->'colleges' ? s.college)
      AND (a->'grades'='[]' OR a->'grades' ? s.grade)
      AND (a->'majors'='[]' OR a->'majors' ? s.major)
$$;
CREATE VIEW management.notice_visible AS
SELECT r.*, n.title,n.body,n.created FROM management.notice_recipient r
JOIN management.notice n ON n.id=r.notice
WHERE n.withdrawn IS NULL AND (r.favorite OR n.created>now()-interval '90 days')
AND (n.audience->>'mode'<>'students' OR EXISTS (
    SELECT FROM management.notice_audience(n.audience) s WHERE s.account=r.account
));
