-- 校历仍供空教室换算教学周。旧资讯字段保留供升级期间读取，不再参与授权和时效判断。
ALTER TABLE campus.feed_source DROP CONSTRAINT feed_source_check;
DROP TRIGGER reset_feed ON campus.feed_source;
CREATE TRIGGER reset_feed BEFORE UPDATE OF enabled ON campus.feed_source
FOR EACH ROW WHEN (OLD.enabled IS DISTINCT FROM NEW.enabled) EXECUTE FUNCTION campus.reset_feed();
ALTER TABLE campus.feed_source ADD COLUMN heartbeat timestamptz;
-- 仅校方实际核实后记录主体摘要。管理员填写的学号不能决定共用哪一个浏览器。
ALTER TABLE management.public_collector ADD COLUMN verified_subject bytea;
ALTER TABLE campus.feed_article ALTER COLUMN term_start DROP NOT NULL;

CREATE OR REPLACE VIEW campus.feed_access AS
SELECT s.school,s.site,s.channel,s.name,s.enabled,s.approval,s.allowed_until,s.min_interval,
       s.request_gap,s.retention,s.next_check,s.attempt,s.checked_at,s.success_term,s.last_error,
       s.lease,s.lease_until,s.last_page,s.list_total,s.had_items,
       (d.today-interval '7 months')::date AS starts,d.today AS ends,d.today,
       s.enabled AND ((site='today' AND channel IN ('notice','lecture','abroad','disclosure'))
         OR (site='employment' AND channel IN ('job','internship','fair','startup'))) AS permitted
FROM campus.feed_source s CROSS JOIN (SELECT (now() AT TIME ZONE 'Asia/Shanghai')::date today) d;

-- 从首个不再满足「发布日期 >= 当天减七个月」的北京零点起过期。
-- 月末反推会截断，例如 2 月 29 日在 9 月 30 日仍须保留。
CREATE FUNCTION campus.feed_expiry(published date) RETURNS timestamptz
LANGUAGE sql IMMUTABLE STRICT AS $$
    SELECT (CASE WHEN extract(day FROM published+1)=1
        THEN (published+1)+interval '7 months'
        ELSE published+interval '7 months 1 day' END) AT TIME ZONE 'Asia/Shanghai'
$$;
CREATE FUNCTION campus.feed_publication() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='UPDATE' THEN
        NEW.published=least(OLD.published,NEW.published);
    END IF;
    NEW.expires=campus.feed_expiry(NEW.published::date);
    RETURN NEW;
END $$;
CREATE TRIGGER feed_publication BEFORE INSERT OR UPDATE OF published,expires ON campus.feed_article
FOR EACH ROW EXECUTE FUNCTION campus.feed_publication();
UPDATE campus.feed_article SET expires=campus.feed_expiry(published::date);
DELETE FROM campus.feed_article WHERE expires<=now();
DROP INDEX campus.feed_recent, campus.feed_channel_recent, campus.feed_site_recent;
CREATE INDEX feed_recent ON campus.feed_article(published DESC,id DESC);
CREATE INDEX feed_channel_recent ON campus.feed_article(channel,published DESC,id DESC);
CREATE INDEX feed_site_recent ON campus.feed_article(school,site,published DESC,id DESC);
CREATE OR REPLACE VIEW campus.feed_visible AS
SELECT a.id,a.school,a.site,a.channel,a.external_id,a.term_start,a.published,a.title,
       a.publisher,a.link,a.summary,a.facts,a.revision,a.verified,a.expires,a.list_hash,
       a.detail_checked,a.active_until
FROM campus.feed_article a JOIN campus.feed_access s USING(school,site,channel)
WHERE s.permitted AND a.published::date BETWEEN s.starts AND s.today AND a.expires>now();

CREATE OR REPLACE VIEW campus.school_event AS
SELECT a.id,a.revision AS version,
    jsonb_build_object(
        'orgId','','nickname',coalesce(nullif(a.publisher,''),'学校官网'),'avatar','',
        'title',a.title,'summary',coalesce(a.summary,''),'host',coalesce(a.publisher,''),
        'kind',CASE a.channel WHEN 'lecture' THEN '学术讲座' WHEN 'startup' THEN '创新创业'
            WHEN 'abroad' THEN '实践交流' ELSE '其他' END,
        'link',a.link,'poster','','qr','','visible','{"colleges":[],"grades":[]}'::jsonb,
        'eligible','{"colleges":[],"grades":[]}'::jsonb,'sessions',e.sessions,'benefits','[]'::jsonb
    ) AS data,e.first_day,e.last_day,a.expires
FROM campus.feed_event e JOIN campus.feed_visible a USING(id);

-- 旧排期不能挡住漏跑的当天任务。已在当日 08:00 后领取的栏目只预约次日。
UPDATE campus.feed_source s SET next_check=((a.today+
    CASE WHEN s.attempt AT TIME ZONE 'Asia/Shanghai'>=a.today+time '08:00' THEN 1 ELSE 0 END)
    +time '08:00') AT TIME ZONE 'Asia/Shanghai', last_page=NULL,list_total=NULL
FROM campus.feed_access a WHERE a.channel=s.channel;
