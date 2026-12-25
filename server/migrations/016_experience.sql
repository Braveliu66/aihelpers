CREATE SCHEMA experience;
CREATE TABLE experience.member (
 account bigint PRIMARY KEY REFERENCES app_account ON DELETE CASCADE,
 alias text NOT NULL DEFAULT ('同学'||upper(left(gen_random_uuid()::text,8))),
 college_enabled boolean NOT NULL DEFAULT false,
 answers boolean NOT NULL DEFAULT true, replies boolean NOT NULL DEFAULT true, accepted boolean NOT NULL DEFAULT true
);
-- 只解析有谱已有的身份，不查询学校，不复用其他模块的临时权限。
CREATE VIEW experience.people AS
SELECT a.id account,
 CASE WHEN i.active IS FALSE OR (i.account_id IS NOT NULL AND i.account_id<>a.id) THEN NULL
      WHEN i.active THEN i.school WHEN a.school_subject IS NOT NULL THEN 'hitwh' END school,
 CASE WHEN i.active AND m.college_enabled AND site.school=i.school THEN major.college END college
FROM app_account a
LEFT JOIN experience.member m ON m.account=a.id
LEFT JOIN school_identity i ON (a.school_subject IS NULL AND i.account_id=a.id)
 OR (a.school_subject IS NOT NULL AND i.school='hitwh' AND sha256(convert_to('hitwh:'||i.student,'UTF8'))=a.school_subject)
LEFT JOIN academic.enrollments e ON i.id=e.owner AND e.valid_until IS NULL AND e.valid_from<=now()
LEFT JOIN campus.classes c ON c.id=e.class_id
LEFT JOIN campus.majors major ON major.id=c.major
LEFT JOIN campus.colleges co ON co.id=major.college
LEFT JOIN campus.campuses site ON site.id=co.campus
WHERE NOT a.disabled;

CREATE TABLE experience.post (
 id uuid PRIMARY KEY DEFAULT uuidv7(), author bigint NOT NULL REFERENCES experience.member ON DELETE CASCADE,
 school text NOT NULL, kind text NOT NULL CHECK(kind IN ('story','help')),
 campus_wide boolean NOT NULL, created timestamptz NOT NULL DEFAULT now(),
 manual boolean NOT NULL DEFAULT false, accepted uuid, prompted boolean NOT NULL DEFAULT false,
 revision bigint NOT NULL DEFAULT 1, hidden boolean NOT NULL DEFAULT false
);
CREATE INDEX ON experience.post(school,kind,created DESC,id DESC);
CREATE INDEX ON experience.post(author,created DESC);
CREATE INDEX ON experience.post(school,created DESC) WHERE kind='help' AND NOT manual AND accepted IS NULL;
CREATE TABLE experience.post_college (
 post uuid REFERENCES experience.post ON DELETE CASCADE, college uuid REFERENCES campus.colleges, PRIMARY KEY(post,college)
);
CREATE INDEX ON experience.post_college(college,post);
CREATE TABLE experience.post_version (
 id uuid PRIMARY KEY DEFAULT uuidv7(), post uuid NOT NULL REFERENCES experience.post ON DELETE CASCADE,
 title text NOT NULL, body text NOT NULL, created timestamptz NOT NULL DEFAULT now(),
 state text NOT NULL DEFAULT 'pending' CHECK(state IN ('pending','published','returned','approved','old')),
 reason text NOT NULL DEFAULT ''
);
CREATE UNIQUE INDEX ON experience.post_version(post) WHERE state IN ('pending','approved','returned');
CREATE UNIQUE INDEX ON experience.post_version(post) WHERE state='published';
CREATE INDEX ON experience.post_version(state,created);
CREATE TABLE experience.post_category (
 version uuid REFERENCES experience.post_version ON DELETE CASCADE, category text, PRIMARY KEY(version,category)
);
CREATE INDEX ON experience.post_category(category,version);
CREATE TABLE experience.photo (
 id uuid PRIMARY KEY DEFAULT uuidv7(), version uuid NOT NULL REFERENCES experience.post_version ON DELETE CASCADE,
 position int NOT NULL, jpeg bytea NOT NULL, UNIQUE(version,position)
);
-- 回答、评论和追问共用一棵回复树，复合外键禁止跨帖引用。
CREATE TABLE experience.reply (
 id uuid PRIMARY KEY DEFAULT uuidv7(), post uuid NOT NULL REFERENCES experience.post ON DELETE CASCADE,
 author bigint NOT NULL REFERENCES experience.member ON DELETE CASCADE, parent uuid, body text NOT NULL,
 created timestamptz NOT NULL DEFAULT now(), hidden boolean NOT NULL DEFAULT false,
 UNIQUE(post,id), FOREIGN KEY(post,parent) REFERENCES experience.reply(post,id) ON DELETE CASCADE
);
ALTER TABLE experience.post ADD FOREIGN KEY(id,accepted) REFERENCES experience.reply(post,id) ON DELETE SET NULL (accepted);
CREATE TABLE experience.reaction (
 post uuid NOT NULL REFERENCES experience.post ON DELETE CASCADE, reply uuid,
 account bigint NOT NULL REFERENCES experience.member ON DELETE CASCADE, kind text NOT NULL CHECK(kind IN ('like','favorite')),
 FOREIGN KEY(post,reply) REFERENCES experience.reply(post,id) ON DELETE CASCADE,
 UNIQUE NULLS NOT DISTINCT(post,reply,account,kind)
);
CREATE TABLE experience.notification (
 id uuid PRIMARY KEY DEFAULT uuidv7(), recipient bigint NOT NULL REFERENCES experience.member ON DELETE CASCADE,
 post uuid NOT NULL REFERENCES experience.post ON DELETE CASCADE, reply uuid NOT NULL,
 kind text NOT NULL, seen boolean NOT NULL DEFAULT false, created timestamptz NOT NULL DEFAULT now(),
 FOREIGN KEY(post,reply) REFERENCES experience.reply(post,id) ON DELETE CASCADE
);
CREATE INDEX ON experience.notification(recipient,created DESC);
CREATE TABLE experience.report (
 id uuid PRIMARY KEY DEFAULT uuidv7(), post uuid NOT NULL REFERENCES experience.post ON DELETE CASCADE, reply uuid,
 account bigint NOT NULL REFERENCES experience.member ON DELETE CASCADE, reason text NOT NULL, done boolean NOT NULL DEFAULT false,
 FOREIGN KEY(post,reply) REFERENCES experience.reply(post,id) ON DELETE CASCADE
);
CREATE TABLE experience.review (
 target uuid NOT NULL, actor text NOT NULL, action text NOT NULL, created timestamptz NOT NULL DEFAULT now()
);
-- 来源 ID 无级联外键。发布成功后仅作判重和查询结果，原帖及互动全部删除。
CREATE TABLE experience.conversion (
 source uuid PRIMARY KEY, source_version uuid NOT NULL, story uuid NOT NULL UNIQUE REFERENCES experience.post ON DELETE CASCADE,
 device uuid NOT NULL, saved bigint NOT NULL, finished boolean NOT NULL DEFAULT false
);

CREATE FUNCTION experience.visible(p experience.post, who bigint) RETURNS boolean
LANGUAGE sql STABLE AS $$
 SELECT NOT p.hidden AND EXISTS(SELECT FROM experience.people m WHERE m.account=who AND m.school=p.school AND
 (p.author=who OR p.campus_wide OR EXISTS(SELECT FROM experience.post_college pc WHERE pc.post=p.id AND pc.college=m.college)))
$$;

-- 普通业务库角色按事务内账号隔离。表所有者可能绕过 RLS，应用查询仍显式校验。
CREATE FUNCTION experience.viewer() RETURNS bigint LANGUAGE sql STABLE AS $$
 SELECT nullif(current_setting('experience.viewer',true),'')::bigint
$$;
ALTER TABLE experience.post ENABLE ROW LEVEL SECURITY;
CREATE POLICY visible_post ON experience.post
 USING (experience.visible(post,experience.viewer()))
 WITH CHECK (experience.visible(post,experience.viewer()));
ALTER TABLE experience.post_version ENABLE ROW LEVEL SECURITY;
CREATE POLICY visible_version ON experience.post_version
 USING (EXISTS(SELECT FROM experience.post p WHERE p.id=post_version.post
    AND (post_version.state='published' OR p.author=experience.viewer())));
ALTER TABLE experience.photo ENABLE ROW LEVEL SECURITY;
CREATE POLICY visible_photo ON experience.photo
 USING (EXISTS(SELECT FROM experience.post_version v WHERE v.id=photo.version));
ALTER TABLE experience.reply ENABLE ROW LEVEL SECURITY;
CREATE POLICY visible_discussion ON experience.reply
 USING (EXISTS(SELECT FROM experience.post p JOIN experience.post_version v ON v.post=p.id
    WHERE p.id=reply.post AND v.state='published'));

-- 取消解决或采纳的回答被撤回、隐藏时，未完成的转换回到可修改状态。
CREATE FUNCTION experience.reopen() RETURNS trigger LANGUAGE plpgsql
SET search_path=experience,pg_catalog AS $$
BEGIN
 UPDATE post_version SET state='returned',reason='问题已重新打开'
 WHERE post IN (SELECT story FROM conversion WHERE source=NEW.id AND NOT finished)
   AND state IN ('approved','pending');
 RETURN NEW;
END $$;
CREATE TRIGGER reopen_question AFTER UPDATE OF accepted,manual ON experience.post
FOR EACH ROW WHEN ((OLD.manual OR OLD.accepted IS NOT NULL) AND NOT NEW.manual AND NEW.accepted IS NULL)
EXECUTE FUNCTION experience.reopen();

-- 审核与手机确认均可触发。与讨论写入串行，检查完整版本后再发布和清理。
CREATE FUNCTION experience.publish(story_id uuid) RETURNS boolean LANGUAGE plpgsql
SET search_path=experience,pg_catalog AS $$
DECLARE original post; target post; conv conversion; draft uuid;
BEGIN
 SELECT * INTO conv FROM conversion WHERE story=story_id AND NOT finished;
 IF FOUND THEN
   SELECT * INTO original FROM post WHERE id=conv.source FOR UPDATE;
   IF NOT FOUND OR original.hidden OR NOT (original.manual OR original.accepted IS NOT NULL)
      OR NOT visible(original,original.author)
      OR NOT EXISTS(SELECT FROM post_version WHERE id=conv.source_version AND post=original.id AND state='published')
      OR EXISTS(SELECT FROM post_version WHERE post=original.id AND state='pending')
   THEN RETURN false; END IF;
   SELECT * INTO conv FROM conversion WHERE story=story_id AND NOT finished FOR UPDATE;
   IF NOT FOUND OR conv.saved<>original.revision THEN RETURN false; END IF;
 END IF;
 SELECT * INTO target FROM post WHERE id=story_id AND NOT hidden FOR UPDATE;
 IF NOT FOUND OR NOT visible(target,target.author) OR
   (original.id IS NOT NULL AND (target.author<>original.author OR target.school<>original.school)) THEN RETURN false; END IF;
 SELECT id INTO draft FROM post_version WHERE post=target.id AND state='approved';
 IF NOT FOUND THEN RETURN false; END IF;
 UPDATE post_version SET state='old' WHERE post=target.id AND state='published';
 UPDATE post_version SET state='published' WHERE id=draft;
 UPDATE post SET revision=revision+1 WHERE id=target.id;
 IF original.id IS NOT NULL THEN
   UPDATE conversion SET finished=true WHERE source=original.id;
   DELETE FROM post WHERE id=original.id;
 END IF;
 RETURN true;
END $$;

CREATE FUNCTION experience.moderate(item uuid, decision text, operator_name text, note text) RETURNS boolean
LANGUAGE plpgsql SET search_path=experience,pg_catalog AS $$
DECLARE pid uuid; rid uuid; src uuid;
BEGIN
 IF decision IN ('approve','return') THEN
   SELECT post INTO pid FROM post_version WHERE id=item AND state='pending';
   IF NOT FOUND THEN RETURN false; END IF;
   SELECT source INTO src FROM conversion WHERE story=pid AND NOT finished;
   IF FOUND THEN PERFORM FROM post WHERE id=src FOR UPDATE; END IF;
   PERFORM FROM post WHERE id=pid AND NOT hidden FOR UPDATE;
   IF NOT FOUND THEN RETURN false; END IF;
   UPDATE post_version SET state=CASE WHEN decision='approve' THEN 'approved' ELSE 'returned' END,
     reason=CASE WHEN decision='return' THEN note ELSE '' END WHERE id=item AND state='pending';
   IF NOT FOUND THEN RETURN false; END IF;
   IF decision='approve' AND NOT publish(pid) AND src IS NULL THEN
     UPDATE post_version SET state='pending' WHERE id=item;
     RETURN false;
   END IF;
 ELSIF decision IN ('hide','dismiss') THEN
   SELECT post,reply INTO pid,rid FROM report WHERE id=item AND NOT done;
   IF NOT FOUND THEN RETURN false; END IF;
   PERFORM FROM post WHERE id=pid FOR UPDATE;
   UPDATE report SET done=true WHERE id=item AND NOT done;
   IF NOT FOUND THEN RETURN false; END IF;
   IF decision='hide' THEN
     IF rid IS NULL THEN UPDATE post SET hidden=true WHERE id=pid;
     ELSE
       UPDATE reply SET hidden=true WHERE id=rid;
       DELETE FROM notification WHERE reply=rid;
       UPDATE post SET revision=revision+1,accepted=NULLIF(accepted,rid) WHERE id=pid;
     END IF;
   END IF;
 ELSE RETURN false; END IF;
 INSERT INTO review(target,actor,action) VALUES(item,operator_name,decision);
 RETURN true;
END $$;
