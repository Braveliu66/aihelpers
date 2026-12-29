-- 首页包含栏目状态，详情和分页只随正文变更。空清理不再使所有实例失效。
INSERT INTO campus.browse_version(kind) VALUES ('feed-home');
DROP TRIGGER browse_term ON campus.feed_term;
DROP TRIGGER browse_source ON campus.feed_source;
DROP TRIGGER browse_article ON campus.feed_article;
DROP TRIGGER browse_rooms ON campus.room_weeks;
CREATE OR REPLACE FUNCTION campus.bump_browse_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE campus.browse_version SET stamp=gen_random_uuid()
     WHERE kind=TG_ARGV[0] OR (TG_ARGV[0]='feed' AND kind='feed-home');
    RETURN NULL;
END $$;

CREATE TRIGGER browse_article AFTER INSERT OR DELETE ON campus.feed_article
    FOR EACH ROW EXECUTE FUNCTION campus.bump_browse_version('feed');
CREATE TRIGGER browse_article_changed AFTER UPDATE ON campus.feed_article
    FOR EACH ROW WHEN (
        (OLD.id, OLD.school, OLD.site, OLD.channel, OLD.published, OLD.title, OLD.publisher, OLD.link,
         OLD.summary, OLD.body, OLD.facts, OLD.revision, OLD.active_until, OLD.expires)
        IS DISTINCT FROM
        (NEW.id, NEW.school, NEW.site, NEW.channel, NEW.published, NEW.title, NEW.publisher, NEW.link,
         NEW.summary, NEW.body, NEW.facts, NEW.revision, NEW.active_until, NEW.expires))
    EXECUTE FUNCTION campus.bump_browse_version('feed');
CREATE TRIGGER browse_source AFTER INSERT OR DELETE ON campus.feed_source
    FOR EACH ROW EXECUTE FUNCTION campus.bump_browse_version('feed');
CREATE TRIGGER browse_source_changed AFTER UPDATE OF enabled,site,channel,school ON campus.feed_source
    FOR EACH ROW WHEN ((OLD.enabled,OLD.site,OLD.channel,OLD.school)
      IS DISTINCT FROM (NEW.enabled,NEW.site,NEW.channel,NEW.school))
    EXECUTE FUNCTION campus.bump_browse_version('feed');
CREATE TRIGGER browse_health AFTER UPDATE OF name,attempt,checked_at,last_error,lease,had_items ON campus.feed_source
    FOR EACH ROW WHEN ((OLD.name,OLD.attempt,OLD.checked_at,OLD.last_error,OLD.lease,OLD.had_items)
      IS DISTINCT FROM (NEW.name,NEW.attempt,NEW.checked_at,NEW.last_error,NEW.lease,NEW.had_items))
    EXECUTE FUNCTION campus.bump_browse_version('feed-home');
CREATE TRIGGER browse_rooms AFTER INSERT OR DELETE OR UPDATE ON campus.room_weeks
    FOR EACH ROW EXECUTE FUNCTION campus.bump_browse_version('rooms');
CREATE TRIGGER browse_article_reset AFTER TRUNCATE ON campus.feed_article
    FOR EACH STATEMENT EXECUTE FUNCTION campus.bump_browse_version('feed');
CREATE TRIGGER browse_source_reset AFTER TRUNCATE ON campus.feed_source
    FOR EACH STATEMENT EXECUTE FUNCTION campus.bump_browse_version('feed');
CREATE TRIGGER browse_rooms_reset AFTER TRUNCATE ON campus.room_weeks
    FOR EACH STATEMENT EXECUTE FUNCTION campus.bump_browse_version('rooms');
