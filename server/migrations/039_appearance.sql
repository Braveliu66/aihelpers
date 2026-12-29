-- 草稿只供本人和审核端读取。署名只读取通过版本，系统昵称不使用登录资料。
CREATE TABLE campus.profile_revision (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    account bigint NOT NULL REFERENCES app_account ON DELETE CASCADE,
    nickname text NOT NULL CHECK(length(nickname) BETWEEN 1 AND 20),
    avatar text NOT NULL CHECK(length(avatar)<=32768),
    state text NOT NULL DEFAULT 'pending' CHECK(state IN ('pending','approved','rejected','old')),
    reason text NOT NULL DEFAULT '',
    created timestamptz NOT NULL DEFAULT now(),
    version bigint GENERATED ALWAYS AS IDENTITY
);
CREATE UNIQUE INDEX profile_public ON campus.profile_revision(account) WHERE state='approved';
CREATE UNIQUE INDEX profile_draft ON campus.profile_revision(account) WHERE state IN ('pending','rejected');
CREATE INDEX profile_pending ON campus.profile_revision(created) WHERE state='pending';
CREATE VIEW campus.appearance AS
SELECT a.id account,coalesce(p.nickname,'校园同学') nickname,coalesce(p.avatar,'') avatar,
       p.id version,CASE WHEN p.avatar<>'' THEN p.id END avatar_version
FROM app_account a LEFT JOIN campus.profile_revision p ON p.account=a.id AND p.state='approved';

-- 与本人修改共用账号行锁。先核对当前版本，再替换对外显示版本。
CREATE FUNCTION campus.review_profile(target uuid, expected bigint, approve boolean, note text)
RETURNS boolean LANGUAGE plpgsql AS $$
DECLARE who bigint;
BEGIN
    SELECT a.id INTO who FROM app_account a JOIN campus.profile_revision p ON p.account=a.id
    WHERE p.id=target AND p.version=expected AND p.state='pending' AND NOT a.disabled FOR UPDATE OF a;
    IF NOT FOUND OR NOT EXISTS(SELECT FROM campus.profile_revision
        WHERE id=target AND version=expected AND state='pending') THEN RETURN false; END IF;
    IF approve THEN
        UPDATE campus.profile_revision SET state='old',avatar='' WHERE account=who AND state='approved';
    END IF;
    UPDATE campus.profile_revision SET state=CASE WHEN approve THEN 'approved' ELSE 'rejected' END,
        reason=CASE WHEN approve THEN '' ELSE coalesce(note,'') END
        WHERE id=target AND version=expected AND state='pending';
    PERFORM pg_notify('youpu_live',who || ':experience');
    RETURN true;
END $$;
CREATE TRIGGER profile_approved AFTER UPDATE OF state ON campus.profile_revision
FOR EACH ROW WHEN (NEW.state='approved') EXECUTE FUNCTION campus.event_changed();

-- 既有帖子和评论使用旧署名。ALTER DEFAULT 只作用于新记录，不重写历史数据。
ALTER TABLE campus.event ADD COLUMN legacy boolean NOT NULL DEFAULT true;
ALTER TABLE campus.event ALTER COLUMN legacy SET DEFAULT false;
ALTER TABLE sharing.post ADD COLUMN legacy boolean NOT NULL DEFAULT true, ADD COLUMN org uuid REFERENCES campus.event_org;
ALTER TABLE sharing.post ALTER COLUMN legacy SET DEFAULT false;
-- 经验新版本和闲置商品的 ID 不复用，分享编辑则需单独换版。
ALTER TABLE sharing.post ADD COLUMN card_version uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE;
CREATE FUNCTION sharing.change_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.card_version := gen_random_uuid();
    RETURN NEW;
END $$;
CREATE TRIGGER share_card_changed BEFORE UPDATE OF tab,category,title,cents,price_type,tried ON sharing.post
FOR EACH ROW EXECUTE FUNCTION sharing.change_version();
ALTER TABLE sharing.comment ADD COLUMN legacy boolean NOT NULL DEFAULT true;
ALTER TABLE sharing.comment ALTER COLUMN legacy SET DEFAULT false;
ALTER TABLE experience.post DROP CONSTRAINT post_check, ADD COLUMN legacy boolean NOT NULL DEFAULT true;
ALTER TABLE experience.post ALTER COLUMN legacy SET DEFAULT false;
ALTER TABLE experience.reply ADD COLUMN legacy boolean NOT NULL DEFAULT true;
ALTER TABLE experience.reply ALTER COLUMN legacy SET DEFAULT false;
ALTER TABLE market.grp ADD COLUMN legacy boolean NOT NULL DEFAULT true, ADD COLUMN org uuid REFERENCES campus.event_org;
ALTER TABLE market.grp ALTER COLUMN legacy SET DEFAULT false;
ALTER TABLE market.profile ALTER COLUMN nickname SET DEFAULT '校园同学';
ALTER TABLE sharing.member ALTER COLUMN alias SET DEFAULT '校园同学';
ALTER TABLE experience.member ALTER COLUMN alias SET DEFAULT '校园同学';

-- 组织头像只在认证领取时写入，交接或撤销不改变其内容。
ALTER TABLE campus.event_org ADD COLUMN avatar_version uuid UNIQUE DEFAULT gen_random_uuid();
CREATE FUNCTION campus.signature(a campus.appearance, o campus.event_org, original text DEFAULT NULL)
RETURNS jsonb LANGUAGE sql IMMUTABLE AS $$
    SELECT jsonb_build_object('nickname',coalesce(o.name,original,a.nickname),
        'avatarVersion',CASE WHEN o.id IS NOT NULL THEN CASE WHEN o.avatar<>'' THEN o.avatar_version END
            WHEN original IS NULL THEN a.avatar_version END,
        'orgId',o.id,'orgVerified',coalesce(o.active,false))
$$;
CREATE FUNCTION campus.byline(who bigint, organization uuid) RETURNS jsonb LANGUAGE sql STABLE AS $$
    SELECT campus.signature(a,o) FROM campus.appearance a
    LEFT JOIN campus.event_org o ON o.id=organization WHERE a.account=who
$$;

-- 撤销只收回发布权限。阅读仍须按本校、学院、作者及下架状态判断。
CREATE OR REPLACE FUNCTION experience.visible(p experience.post, who bigint) RETURNS boolean
LANGUAGE sql STABLE AS $$
 SELECT NOT p.hidden AND EXISTS(SELECT FROM experience.people m WHERE m.account=who AND m.school=p.school AND
 (p.author=who OR p.campus_wide OR EXISTS(SELECT FROM experience.post_college pc WHERE pc.post=p.id AND pc.college=m.college)))
$$;

-- 不改变交易主体和好友关系。旧商品保留原集市昵称，消息仍归私人账号。
CREATE FUNCTION market.publisher(p market.people, viewer_school text, byline jsonb) RETURNS jsonb
LANGUAGE sql STABLE AS $$
    SELECT market.person(p,viewer_school) || jsonb_build_object('name',byline->>'nickname','byline',byline)
        || CASE WHEN byline->>'orgId' IS NOT NULL THEN jsonb_build_object('gender','') ELSE '{}'::jsonb END
$$;
