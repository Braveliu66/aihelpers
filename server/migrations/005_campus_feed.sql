-- 校区统一维护学期边界，不依赖某个学生是否登录。重复启动不覆盖配置。
CREATE TABLE IF NOT EXISTS campus.feed_term (
    school text PRIMARY KEY CHECK (school='hitwh'),
    starts date NOT NULL, ends date NOT NULL CHECK (ends>=starts)
);
INSERT INTO campus.feed_term VALUES ('hitwh','2026-08-31','2027-01-10') ON CONFLICT DO NOTHING;

-- 只允许已核实可向全部登录用户展示的公开字段。逐栏启用，审批引用不发给手机。
CREATE TABLE IF NOT EXISTS campus.feed_source (
    school text NOT NULL DEFAULT 'hitwh' REFERENCES campus.feed_term,
    site text NOT NULL CHECK(site IN ('today','employment')),
    channel text NOT NULL, name text NOT NULL,
    PRIMARY KEY(school,site,channel), UNIQUE(channel),
    enabled boolean NOT NULL DEFAULT false,
    approval text, allowed_until timestamptz,
    CHECK(NOT enabled OR (nullif(btrim(approval),'') IS NOT NULL AND allowed_until IS NOT NULL)),
    min_interval interval NOT NULL DEFAULT '1 hour' CHECK(min_interval>=interval '1 minute'),
    request_gap integer NOT NULL DEFAULT 3 CHECK(request_gap BETWEEN 1 AND 3600),
    retention interval NOT NULL DEFAULT '1 day' CHECK(retention>interval '0'),
    next_check timestamptz NOT NULL DEFAULT now(),
    attempt timestamptz, checked_at timestamptz, success_term date, last_error text,
    lease uuid, lease_until timestamptz,
    last_page integer, list_total integer, had_items boolean
);
INSERT INTO campus.feed_source(site,channel,name) VALUES
    ('today','notice','通知公告'),('today','lecture','学术讲座'),
    ('today','abroad','留学咨询'),('today','disclosure','信息公开'),
    ('employment','job','就业信息'),('employment','internship','实习信息'),
    ('employment','startup','创新创业'),('employment','fair','专场招聘')
ON CONFLICT DO NOTHING;

CREATE TABLE IF NOT EXISTS campus.feed_article (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    school text NOT NULL, site text NOT NULL, channel text NOT NULL,
    external_id text NOT NULL, term_start date NOT NULL,
    FOREIGN KEY (school,site,channel) REFERENCES campus.feed_source,
    UNIQUE(school,site,channel,external_id),
    published timestamp NOT NULL, title text NOT NULL, publisher text, link text NOT NULL,
    summary text, facts jsonb NOT NULL, revision integer NOT NULL DEFAULT 1,
    verified timestamptz NOT NULL DEFAULT now(), expires timestamptz NOT NULL
);
CREATE INDEX IF NOT EXISTS feed_recent ON campus.feed_article(term_start,published DESC,id DESC);
CREATE INDEX IF NOT EXISTS feed_channel_recent ON campus.feed_article(channel,term_start,published DESC,id DESC);

CREATE OR REPLACE VIEW campus.feed_access AS
 SELECT s.*, t.starts,t.ends, (now() AT TIME ZONE 'Asia/Shanghai')::date AS today,
    (s.enabled AND s.allowed_until>now() AND
     (now() AT TIME ZONE 'Asia/Shanghai')::date BETWEEN t.starts AND t.ends) AS permitted
 FROM campus.feed_source s JOIN campus.feed_term t USING(school);

CREATE OR REPLACE VIEW campus.feed_visible AS
 SELECT a.* FROM campus.feed_article a JOIN campus.feed_access s USING(school,site,channel)
 WHERE s.permitted AND a.term_start=s.starts AND a.published::date BETWEEN s.starts AND s.today
   AND a.expires>now() AND a.verified+s.retention>now();

-- 授权变化使在途采集失效。撤销后再开也不能恢复上次授权的缓存。
CREATE OR REPLACE FUNCTION campus.reset_feed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.lease=NULL;
    NEW.lease_until=NULL;
    NEW.checked_at=NULL;
    NEW.success_term=NULL;
    NEW.last_error=NULL;
    NEW.last_page=NULL;
    NEW.list_total=NULL;
    NEW.had_items=NULL;
    DELETE FROM campus.feed_article WHERE channel=OLD.channel;
    RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER reset_feed BEFORE UPDATE OF enabled,approval,allowed_until ON campus.feed_source
FOR EACH ROW WHEN ((OLD.enabled,OLD.approval,OLD.allowed_until) IS DISTINCT FROM
                   (NEW.enabled,NEW.approval,NEW.allowed_until))
EXECUTE FUNCTION campus.reset_feed();
