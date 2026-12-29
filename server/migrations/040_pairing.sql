-- 组队只需本校身份。性别缺失时允许组队，交友等待本人资料补齐。
-- 保留原学籍核验视图供在读证明使用，不把教务登录推断为在读。
CREATE OR REPLACE VIEW teams.identity AS
SELECT s.account,s.subject,coalesce(d.data->>'学院','') college,
       coalesce(d.data->>'年级','') grade,0::bigint expires
FROM academic.verification_subject s LEFT JOIN academic.students d ON d.owner=s.owner;

CREATE VIEW friendship.identity AS
SELECT s.account,'hitwh'::text school,
       CASE d.data->>'性别' WHEN '男' THEN 'male' WHEN '女' THEN 'female' END gender,
       coalesce(d.data->>'年级','') grade,coalesce(d.data->>'学院','') college,s.subject
FROM academic.verification_subject s JOIN academic.students d ON d.owner=s.owner
WHERE d.data->>'性别' IN ('男','女');

ALTER TABLE friendship.profile ALTER COLUMN nickname SET DEFAULT '校园同学';
CREATE OR REPLACE VIEW friendship.people AS
SELECT i.account,i.school,i.gender,i.grade,i.college,p.public_id,a.nickname,a.avatar,a.avatar_version
FROM friendship.identity i JOIN friendship.profile p USING(account)
JOIN campus.appearance a USING(account)
WHERE NOT p.paused AND NOT p.suspended;

-- 计算期间释放数据库连接。租期内其他实例跳过，崩溃后可重领。
ALTER TABLE friendship.round ADD COLUMN claim uuid, ADD COLUMN claim_until timestamptz;

-- 发布身份与队长、队内成员和私聊独立。无署名行的旧招募保留原队长代号。
ALTER TABLE teams.post ADD COLUMN legacy boolean NOT NULL DEFAULT true;
ALTER TABLE teams.post ALTER COLUMN legacy SET DEFAULT false;
CREATE TABLE teams.publisher (
    room uuid PRIMARY KEY REFERENCES teams.room ON DELETE CASCADE,
    account bigint NOT NULL REFERENCES app_account,
    org uuid REFERENCES campus.event_org
);
CREATE VIEW teams.published AS
SELECT t.*, CASE WHEN p.room IS NULL THEN teams.card(t)
    ELSE (teams.card(t)-'captain')||jsonb_build_object('byline',campus.signature(a,o)) END AS card
FROM teams.room t LEFT JOIN teams.publisher p ON p.room=t.id
LEFT JOIN campus.appearance a ON a.account=p.account
LEFT JOIN campus.event_org o ON o.id=p.org;

CREATE TRIGGER teams_public_profile AFTER UPDATE OF state ON campus.profile_revision
FOR EACH ROW WHEN (NEW.state='approved') EXECUTE FUNCTION teams.invalidate();
CREATE TRIGGER teams_org AFTER UPDATE OF name,active,account,avatar ON campus.event_org
FOR EACH STATEMENT EXECUTE FUNCTION teams.invalidate();
