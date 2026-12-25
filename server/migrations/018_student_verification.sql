-- 仅教务适配器填写核验结果。授权记录绑定账号和校方主体，换绑不能沿用。
CREATE TABLE academic.enrollment_verification (
    account bigint PRIMARY KEY REFERENCES app_account ON DELETE CASCADE,
    subject bytea NOT NULL,
    request_id uuid NOT NULL DEFAULT gen_random_uuid(),
    requested_at timestamptz DEFAULT now(),
    source text NOT NULL DEFAULT 'hitwh.portal.enrollment',
    checked_at timestamptz,
    valid_until timestamptz,
    gender text CHECK (gender IN ('male','female')),
    grade text,
    college text,
    enrolled boolean
);

-- 已绑定普通号以当前有效绑定为准，直登以已核验的主体为准。
-- 冲突、禁用或无效身份均不查出。直登不要求事先已存课表。
CREATE VIEW academic.verification_subject AS
SELECT a.id account, sha256(convert_to('hitwh:'||i.student,'UTF8')) subject, i.id owner
FROM app_account a JOIN school_identity i ON i.account_id=a.id
WHERE NOT a.disabled AND a.school_subject IS NULL AND i.school='hitwh' AND i.active
UNION ALL
SELECT a.id account, a.school_subject subject, i.id owner
FROM app_account a LEFT JOIN school_identity i
 ON i.school='hitwh' AND sha256(convert_to('hitwh:'||i.student,'UTF8'))=a.school_subject
WHERE NOT a.disabled AND a.school_subject IS NOT NULL
 AND (i.id IS NULL OR (i.active AND (i.account_id IS NULL OR i.account_id=a.id)));

CREATE VIEW academic.friendship_identity AS
SELECT s.account, 'hitwh'::text school, v.gender,
       coalesce(v.grade,d.reported_grade,'') grade, coalesce(v.college,d.college,'') college
FROM academic.verification_subject s
JOIN academic.enrollment_verification v USING(account,subject)
LEFT JOIN academic.student_directory d ON d.owner=s.owner
WHERE v.enrolled AND v.gender IS NOT NULL AND v.checked_at<=now() AND v.valid_until>now();
