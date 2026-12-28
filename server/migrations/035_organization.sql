-- 既有组织未设置统一头像时保留原活动配图。新组织统一使用认证资料。
ALTER TABLE campus.event_org
    ADD COLUMN avatar text CHECK (length(avatar)<=32768),
    ADD COLUMN intro text NOT NULL DEFAULT '' CHECK(length(intro)<=240);

ALTER TABLE experience.post ADD COLUMN org uuid REFERENCES campus.event_org,
    ADD CHECK(org IS NULL OR kind='story');
CREATE INDEX ON experience.post(org) WHERE org IS NOT NULL;

-- 组织被撤销时，帖子、配图、互动与消息一同停止展示，保留原有学院范围。
CREATE OR REPLACE FUNCTION experience.visible(p experience.post, who bigint) RETURNS boolean
LANGUAGE sql STABLE AS $$
 SELECT NOT p.hidden AND (p.org IS NULL OR EXISTS(SELECT FROM campus.event_org o WHERE o.id=p.org AND o.active))
 AND EXISTS(SELECT FROM experience.people m WHERE m.account=who AND m.school=p.school AND
 (p.author=who OR p.campus_wide OR EXISTS(SELECT FROM experience.post_college pc WHERE pc.post=p.id AND pc.college=m.college)))
$$;

-- 邀请码只在发放时显示。核验不消耗，提交资料时与创建组织在同一事务完成。
CREATE TABLE campus.org_invite (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    name text NOT NULL CHECK(length(btrim(name)) BETWEEN 1 AND 30),
    digest bytea UNIQUE NOT NULL,
    expires timestamptz NOT NULL DEFAULT now()+interval '7 days',
    issued timestamptz NOT NULL DEFAULT now(),
    revoked boolean NOT NULL DEFAULT false,
    claimed uuid UNIQUE REFERENCES campus.event_org
);
CREATE UNIQUE INDEX org_invite_pending ON campus.org_invite(name) WHERE NOT revoked AND claimed IS NULL;
