-- 直登查询不再对每一条学籍记录重复计算摘要。与原视图保持相同的 UTF-8 输入。
ALTER TABLE school_identity ADD COLUMN browse_subject bytea;
CREATE FUNCTION academic.set_browse_subject() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.browse_subject := sha256(convert_to('hitwh:' || NEW.student, 'UTF8'));
    RETURN NEW;
END $$;
CREATE TRIGGER browse_subject BEFORE INSERT OR UPDATE OF student, browse_subject ON school_identity
FOR EACH ROW EXECUTE FUNCTION academic.set_browse_subject();
UPDATE school_identity SET browse_subject = NULL;
ALTER TABLE school_identity ALTER COLUMN browse_subject SET NOT NULL;
CREATE INDEX identity_browse_subject ON school_identity(browse_subject);

CREATE OR REPLACE VIEW academic.verification_subject AS
SELECT a.id account, i.browse_subject subject, i.id owner
FROM app_account a JOIN school_identity i ON i.account_id=a.id
WHERE NOT a.disabled AND a.school_subject IS NULL AND i.school='hitwh' AND i.active
UNION ALL
SELECT a.id account, a.school_subject subject, i.id owner
FROM app_account a LEFT JOIN school_identity i
 ON i.school='hitwh' AND i.browse_subject=a.school_subject
WHERE NOT a.disabled AND a.school_subject IS NOT NULL
 AND (i.id IS NULL OR (i.active AND (i.account_id IS NULL OR i.account_id=a.id)));

-- 随业务事务提交。随机版本避免独立数据库、回滚或重建时复用同名缓存。
CREATE TABLE campus.browse_version (
    kind text PRIMARY KEY,
    stamp uuid NOT NULL DEFAULT gen_random_uuid()
);
INSERT INTO campus.browse_version(kind) VALUES ('feed'),('rooms');
CREATE FUNCTION campus.bump_browse_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE campus.browse_version SET stamp=gen_random_uuid() WHERE kind=TG_ARGV[0];
    RETURN NULL;
END $$;
CREATE TRIGGER browse_article AFTER INSERT OR UPDATE OR DELETE OR TRUNCATE ON campus.feed_article
FOR EACH STATEMENT EXECUTE FUNCTION campus.bump_browse_version('feed');
CREATE TRIGGER browse_source AFTER INSERT OR UPDATE OR DELETE OR TRUNCATE ON campus.feed_source
FOR EACH STATEMENT EXECUTE FUNCTION campus.bump_browse_version('feed');
CREATE TRIGGER browse_term AFTER INSERT OR UPDATE OR DELETE OR TRUNCATE ON campus.feed_term
FOR EACH STATEMENT EXECUTE FUNCTION campus.bump_browse_version('feed');
CREATE TRIGGER browse_rooms AFTER INSERT OR UPDATE OR DELETE OR TRUNCATE ON campus.room_weeks
FOR EACH STATEMENT EXECUTE FUNCTION campus.bump_browse_version('rooms');

CREATE OR REPLACE VIEW market.people AS
SELECT p.*, CASE WHEN a.disabled THEN NULL
    WHEN a.school_subject IS NOT NULL THEN
        CASE WHEN NOT EXISTS (SELECT FROM school_identity i WHERE i.school='hitwh'
            AND (NOT i.active OR i.account_id<>a.id)
            AND i.browse_subject=a.school_subject)
            THEN 'hitwh' END
    WHEN b.active THEN b.school ELSE t.school END AS school,
    t.account_id IS NOT NULL AS temporary
FROM market.profile p JOIN app_account a ON a.id=p.account_id
LEFT JOIN school_identity b ON b.account_id=a.id
LEFT JOIN market.temporary_access t ON t.account_id=a.id
    AND NOT a.disabled AND a.password_hash IS NOT NULL AND a.school_subject IS NULL
    AND b.id IS NULL AND t.granted_at<=now() AND now()<t.expires_at;

CREATE OR REPLACE VIEW experience.verified_people AS
SELECT a.id account,
 CASE WHEN i.active IS FALSE OR (i.account_id IS NOT NULL AND i.account_id<>a.id) THEN NULL
      WHEN i.active THEN i.school WHEN a.school_subject IS NOT NULL THEN 'hitwh' END school,
 CASE WHEN i.active AND m.college_enabled AND site.school=i.school THEN major.college END college
FROM app_account a
LEFT JOIN experience.member m ON m.account=a.id
LEFT JOIN school_identity i ON (a.school_subject IS NULL AND i.account_id=a.id)
 OR (a.school_subject IS NOT NULL AND i.school='hitwh' AND i.browse_subject=a.school_subject)
LEFT JOIN academic.enrollments e ON i.id=e.owner AND e.valid_until IS NULL AND e.valid_from<=now()
LEFT JOIN campus.classes c ON c.id=e.class_id
LEFT JOIN campus.majors major ON major.id=c.major
LEFT JOIN campus.colleges co ON co.id=major.college
LEFT JOIN campus.campuses site ON site.id=co.campus
WHERE NOT a.disabled;
