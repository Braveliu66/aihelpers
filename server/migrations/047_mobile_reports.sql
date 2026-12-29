-- 好物和集市原来的唯一键包含账号，另发不含身份的举报编号。重复提交重新打开原记录。
ALTER TABLE sharing.report ADD COLUMN id uuid NOT NULL DEFAULT uuidv7() UNIQUE,
    ADD COLUMN done boolean NOT NULL DEFAULT false, ADD COLUMN post_version text;
ALTER TABLE market.report ADD COLUMN id uuid NOT NULL DEFAULT uuidv7() UNIQUE,
    ADD COLUMN done boolean NOT NULL DEFAULT false, ADD COLUMN post_version text;
ALTER TABLE experience.report ADD COLUMN post_version text;
ALTER TABLE teams.report ADD COLUMN source text, ADD COLUMN post_version text;

-- 只记录新举报当时的发布版本。旧举报、回复、成员、聊天等不能据此下架当前帖子。
CREATE FUNCTION management.bind_report_post() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_TABLE_SCHEMA='sharing' THEN
        NEW.done := false;
        SELECT card_version::text INTO NEW.post_version FROM sharing.post WHERE id=NEW.post AND NOT hidden;
    ELSIF TG_TABLE_SCHEMA='market' THEN
        NEW.done := false;
        SELECT xmin::text INTO NEW.post_version FROM market.item WHERE id=NEW.item AND NOT hidden;
    ELSIF TG_TABLE_SCHEMA='experience' THEN
        SELECT id::text INTO NEW.post_version FROM experience.post_version
        WHERE NEW.reply IS NULL AND post=NEW.post AND state='published';
    ELSIF TG_TABLE_SCHEMA='teams' THEN
        NEW.source := nullif(current_setting('youpu.team_report_source',true),'');
        IF NEW.source='recruit' THEN
            SELECT xmin::text INTO NEW.post_version FROM teams.room WHERE id=NEW.room AND NOT hidden;
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER bind_report BEFORE INSERT OR UPDATE OF body,created_at ON sharing.report
FOR EACH ROW EXECUTE FUNCTION management.bind_report_post();
CREATE TRIGGER bind_report BEFORE INSERT OR UPDATE OF reason,created_at ON market.report
FOR EACH ROW EXECUTE FUNCTION management.bind_report_post();
CREATE TRIGGER bind_report BEFORE INSERT ON experience.report
FOR EACH ROW EXECUTE FUNCTION management.bind_report_post();
CREATE TRIGGER bind_report BEFORE INSERT ON teams.report
FOR EACH ROW EXECUTE FUNCTION management.bind_report_post();

-- 不投影举报双方、私聊或主动提交的证据。交友申诉和同一编号的重报都要复核新行版本。
CREATE VIEW management.report_queue AS
SELECT 'event'::text kind,id,xmin::text version,note reason,'校园活动举报'::text title,created,
    'pending'::text state,'event'::text post_kind,event post_id,version::text post_version
FROM campus.event_report WHERE NOT handled
UNION ALL
SELECT 'team',id,xmin::text,reason,
    CASE source WHEN 'recruit' THEN '组队招募举报' WHEN 'message' THEN '组队消息举报'
        WHEN 'member' THEN '组队成员或申请举报' ELSE '组队举报' END,
    created,'pending','team',room,post_version
FROM teams.report WHERE NOT done
UNION ALL
SELECT 'experience',r.id,r.xmin::text,r.reason,
    CASE WHEN p.kind='story' THEN '经验分享' ELSE '求助' END ||
        CASE WHEN r.reply IS NULL THEN '举报' ELSE '回复举报' END,
    uuid_extract_timestamp(r.id),'pending',p.kind,r.post,r.post_version
FROM experience.report r JOIN experience.post p ON p.id=r.post WHERE NOT r.done
UNION ALL
SELECT 'friendship',id,xmin::text,reason,CASE WHEN state='appeal' THEN '交友申诉' ELSE '交友举报' END,
    created,state,NULL,NULL,NULL
FROM friendship.report WHERE state IN ('pending','appeal')
UNION ALL
SELECT 'share',id,xmin::text,body,'好物分享举报',created_at,'pending','share',post,post_version
FROM sharing.report WHERE NOT done
UNION ALL
SELECT 'market',id,xmin::text,reason,CASE WHEN item IS NULL THEN '集市用户举报' ELSE '集市商品举报' END,
    created_at,'pending','market',item,post_version
FROM market.report WHERE NOT done;

CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OR DELETE ON campus.event_report
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OR DELETE ON teams.report
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OR DELETE ON experience.report
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OR DELETE ON friendship.report
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OR DELETE ON sharing.report
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OR DELETE ON market.report
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
