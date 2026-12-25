-- 旧点赞和审核没有发生时间，不用迁移时间冒充新消息。
ALTER TABLE sharing.reaction ADD COLUMN activity_id uuid, ADD COLUMN created_at timestamptz;
ALTER TABLE sharing.reaction ALTER COLUMN activity_id SET DEFAULT uuidv7(),
    ALTER COLUMN created_at SET DEFAULT now();
ALTER TABLE experience.post_version ADD COLUMN reviewed_at timestamptz;
ALTER TABLE friendship.report ADD COLUMN resolved_at timestamptz;
CREATE FUNCTION management.notify_activity() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    recipient_id bigint;
BEGIN
    IF TG_TABLE_SCHEMA='sharing' THEN
        IF TG_TABLE_NAME='reaction' THEN
            IF coalesce(NEW.kind,OLD.kind)<>'like' THEN RETURN NULL; END IF;
            SELECT author INTO recipient_id FROM sharing.post
             WHERE id=coalesce(NEW.post,OLD.post) AND author<>coalesce(NEW.account,OLD.account);
        ELSE
            SELECT author INTO recipient_id FROM sharing.post
             WHERE id=NEW.post AND author<>NEW.author;
            PERFORM pg_notify('youpu_live',author || ':notices') FROM sharing.comment
             WHERE id=NEW.reply_to AND author<>NEW.author;
        END IF;
    ELSIF TG_TABLE_SCHEMA='experience' THEN
        NEW.reviewed_at=now();
        SELECT author INTO recipient_id FROM experience.post WHERE id=NEW.post;
    ELSE
        NEW.resolved_at=now();
        recipient_id=NEW.account;
    END IF;
    IF recipient_id IS NOT NULL THEN
        PERFORM pg_notify('youpu_live',recipient_id || ':notices');
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER live_like AFTER INSERT OR DELETE ON sharing.reaction
FOR EACH ROW EXECUTE FUNCTION management.notify_activity();
CREATE TRIGGER live_comment AFTER INSERT ON sharing.comment
FOR EACH ROW EXECUTE FUNCTION management.notify_activity();
CREATE TRIGGER live_review BEFORE UPDATE OF state ON experience.post_version
FOR EACH ROW WHEN (OLD.state<>NEW.state AND NEW.state IN ('approved','published','returned'))
EXECUTE FUNCTION management.notify_activity();
CREATE TRIGGER live_report BEFORE UPDATE OF state ON friendship.report
FOR EACH ROW WHEN (OLD.state<>NEW.state AND NEW.state='closed')
EXECUTE FUNCTION management.notify_activity();
CREATE INDEX share_comment_author ON sharing.comment(author,id);
CREATE INDEX friend_report_owner ON friendship.report(account,resolved_at);
