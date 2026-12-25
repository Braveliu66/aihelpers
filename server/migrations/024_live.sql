-- 仅发送失效提示。PostgreSQL 在事务提交后投递，同一事务内相同提示自动合并。
-- 0 只用于公共栏目。个人数据必须按有谱账号路由，正文与业务标识不进入通道。
CREATE FUNCTION public.youpu_live_change() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    recipient_id bigint;
    seller_id bigint;
BEGIN
    CASE TG_TABLE_NAME
    WHEN 'delivery' THEN
        PERFORM pg_notify('youpu_live', NEW.recipient || ':market_message');
    WHEN 'thread' THEN
        SELECT seller INTO seller_id FROM market.grp WHERE id=NEW.group_id;
        IF TG_OP='INSERT' AND EXISTS (
            SELECT FROM market.relation WHERE owner=seller_id AND peer=NEW.buyer
        ) THEN RETURN NULL; END IF;
        PERFORM pg_notify('youpu_live', seller_id || ':market');
        PERFORM pg_notify('youpu_live', NEW.buyer || ':market');
    WHEN 'grp', 'item' THEN
        PERFORM pg_notify('youpu_live', buyer || ':market')
          FROM market.thread WHERE group_id=NEW.id AND state<>'closed';
    WHEN 'relation' THEN
        IF TG_OP='UPDATE' AND NEW.mode=OLD.mode THEN RETURN NULL; END IF;
        PERFORM pg_notify('youpu_live', coalesce(NEW.owner, OLD.owner) || ':market');
        -- 只有拉黑影响对方的联系权限。屏蔽和解除屏蔽不通知对方。
        IF NEW.mode='block' OR OLD.mode='block' THEN
            PERFORM pg_notify('youpu_live', coalesce(NEW.peer, OLD.peer) || ':market');
        END IF;
    WHEN 'school_job' THEN
        -- 教务直登可能未绑定普通账号，沿用 schedule_identity 的校方主体映射。
        SELECT coalesce(i.account_id, a.id) INTO recipient_id
          FROM school_identity i LEFT JOIN app_account a
            ON i.account_id IS NULL AND a.school_subject=sha256(convert_to('hitwh:'||i.student,'UTF8'))
          WHERE i.id=NEW.owner AND i.active AND i.school='hitwh';
        IF recipient_id IS NOT NULL THEN
            PERFORM pg_notify('youpu_live', recipient_id || ':academic');
        END IF;
    WHEN 'notification' THEN
        PERFORM pg_notify('youpu_live', NEW.recipient || ':experience');
    WHEN 'ai_daily_source' THEN
        PERFORM pg_notify('youpu_live', '0:daily');
    WHEN 'feed_article' THEN
        PERFORM pg_notify('youpu_live', '0:campus');
    END CASE;
    RETURN NULL;
END $$;

CREATE TRIGGER live_delivery AFTER INSERT ON market.delivery
FOR EACH ROW WHEN (NOT NEW.silent AND NEW.status='waiting') EXECUTE FUNCTION public.youpu_live_change();
CREATE TRIGGER live_request AFTER INSERT ON market.thread
FOR EACH ROW EXECUTE FUNCTION public.youpu_live_change();
CREATE TRIGGER live_decision AFTER UPDATE OF state ON market.thread
FOR EACH ROW WHEN (NEW.state<>OLD.state) EXECUTE FUNCTION public.youpu_live_change();
CREATE TRIGGER live_end AFTER UPDATE OF ended ON market.grp
FOR EACH ROW WHEN (NEW.ended IS DISTINCT FROM OLD.ended) EXECUTE FUNCTION public.youpu_live_change();
CREATE TRIGGER live_reserve AFTER UPDATE OF reserved ON market.item
FOR EACH ROW WHEN (NEW.reserved IS DISTINCT FROM OLD.reserved) EXECUTE FUNCTION public.youpu_live_change();
CREATE TRIGGER live_relation AFTER INSERT OR UPDATE OF mode OR DELETE ON market.relation
FOR EACH ROW EXECUTE FUNCTION public.youpu_live_change();
CREATE TRIGGER live_school AFTER UPDATE OF state ON school_job
FOR EACH ROW WHEN (NEW.state='done' AND OLD.state<>'done') EXECUTE FUNCTION public.youpu_live_change();
CREATE TRIGGER live_experience AFTER INSERT ON experience.notification
FOR EACH ROW EXECUTE FUNCTION public.youpu_live_change();
CREATE TRIGGER live_daily AFTER UPDATE OF enabled,issue_date,etag ON ai_daily_source
FOR EACH ROW WHEN ((NEW.enabled OR OLD.enabled) AND
    (OLD.enabled,OLD.issue_date,OLD.etag) IS DISTINCT FROM (NEW.enabled,NEW.issue_date,NEW.etag))
EXECUTE FUNCTION public.youpu_live_change();
CREATE TRIGGER live_article AFTER INSERT OR DELETE ON campus.feed_article
FOR EACH ROW EXECUTE FUNCTION public.youpu_live_change();
CREATE TRIGGER live_revision AFTER UPDATE OF revision ON campus.feed_article
FOR EACH ROW WHEN (NEW.revision<>OLD.revision) EXECUTE FUNCTION public.youpu_live_change();
