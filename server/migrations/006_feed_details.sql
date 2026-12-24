-- expires 是按北京时间发布日期计算的硬删除期限。授权、学期和列表复核另行控制展示。
ALTER TABLE campus.feed_article
    ADD COLUMN list_hash text,
    ADD COLUMN detail_checked timestamptz,
    ADD COLUMN active_until timestamp;
UPDATE campus.feed_article SET expires=(published::date + interval '6 months') AT TIME ZONE 'Asia/Shanghai';
CREATE INDEX feed_expiry ON campus.feed_article(expires);
CREATE INDEX feed_site_recent ON campus.feed_article(school,site,term_start,published DESC,id DESC);
CREATE OR REPLACE VIEW campus.feed_visible AS
 SELECT a.* FROM campus.feed_article a JOIN campus.feed_access s USING(school,site,channel)
 WHERE s.permitted AND a.term_start=s.starts
   AND a.published::date BETWEEN (s.starts-interval '1 month')::date AND s.today
   AND a.expires>now() AND a.verified+s.retention>now();
