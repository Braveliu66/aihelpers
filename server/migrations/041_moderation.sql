-- 手机只持有审核凭据，不能换取管理会话。配对码和令牌只保存摘要。
CREATE TABLE management.review_device (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    actor text NOT NULL,
    label text NOT NULL CHECK (length(label) BETWEEN 1 AND 40),
    pair_digest bytea UNIQUE,
    token_digest bytea UNIQUE,
    created timestamptz NOT NULL DEFAULT now(),
    paired timestamptz,
    revoked timestamptz,
    CHECK ((paired IS NULL) = (token_digest IS NULL)),
    CHECK ((paired IS NULL) = (pair_digest IS NOT NULL))
);

-- 结果只指向版本和审计记录，不复制稿件。撤销后不能继续读取。
CREATE TABLE management.review_result (
    device uuid NOT NULL REFERENCES management.review_device,
    kind text NOT NULL,
    id uuid NOT NULL,
    version text NOT NULL,
    audit bigint NOT NULL UNIQUE REFERENCES management.audit,
    PRIMARY KEY(kind,id,version)
);
CREATE INDEX ON management.review_result(device,audit DESC);

CREATE FUNCTION management.revoke_review_devices() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE management.review_device SET revoked=now() WHERE revoked IS NULL;
    RETURN NULL;
END $$;
CREATE TRIGGER owner_changed AFTER UPDATE OF hash,secret OR DELETE ON management.owner
FOR EACH STATEMENT EXECUTE FUNCTION management.revoke_review_devices();

-- 只选待审编号和时间。交友每次重新提交均生成新审核编号，其本身就是不可变版本。
CREATE VIEW management.review_queue AS
SELECT 'event' AS kind,r.event AS id,r.version::text,r.created
FROM campus.event_revision r JOIN campus.event e ON r.event=e.id
WHERE r.state='pending' AND e.org IS NULL
UNION ALL
SELECT p.kind,p.id,v.id::text,v.created FROM experience.post_version v JOIN experience.post p ON v.post=p.id
WHERE v.state='pending' AND NOT p.hidden
UNION ALL
-- 重新提交生成新的 UUIDv7，等待从这次提交开始计算。
SELECT 'team',id,version::text,coalesce(uuid_extract_timestamp(version),to_timestamp(created)) FROM teams.room
WHERE version IS NOT NULL AND NOT hidden AND finish>extract(epoch FROM now())
UNION ALL
SELECT 'friendship',id,id::text,created FROM friendship.review WHERE state='pending'
UNION ALL
SELECT 'profile',p.id,p.version::text,p.created FROM campus.profile_revision p
JOIN app_account a ON a.id=p.account AND NOT a.disabled WHERE p.state='pending';

-- 唤醒前台监听。通知不带标识或原文，重连时复查整个编号集合。
CREATE FUNCTION management.review_changed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM pg_notify('youpu_review','');
    RETURN NULL;
END $$;
CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OF state OR DELETE ON campus.event_revision
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OF state OR DELETE ON experience.post_version
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER UPDATE OF hidden ON experience.post
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OF version,hidden OR DELETE ON teams.room
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OF state OR DELETE ON friendship.review
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OF state OR DELETE ON campus.profile_revision
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER UPDATE OF revoked ON management.review_device
FOR EACH ROW EXECUTE FUNCTION management.review_changed();

CREATE TRIGGER review_account AFTER UPDATE OF disabled ON app_account
FOR EACH ROW WHEN (OLD.disabled IS DISTINCT FROM NEW.disabled)
EXECUTE FUNCTION management.review_changed();
