-- 学籍定向只用当前账号自己的在校资料；临时社区权限、个人填写的资料不能授予活动权限。
CREATE VIEW campus.event_identity AS
SELECT v.account, v.owner, coalesce(c.name,'') college,
       coalesce(nullif(e.current_grade,''),k.reported_grade,'') grade
FROM academic.verification_subject v
LEFT JOIN academic.enrollments e ON e.owner=v.owner AND e.valid_until IS NULL AND e.valid_from<=now()
LEFT JOIN campus.classes k ON k.id=e.class_id
LEFT JOIN campus.majors m ON m.id=k.major
LEFT JOIN campus.colleges c ON c.id=m.college;

CREATE TABLE campus.event_org (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    name text UNIQUE NOT NULL CHECK(length(btrim(name)) BETWEEN 1 AND 30),
    account bigint NOT NULL REFERENCES app_account,
    active boolean NOT NULL DEFAULT true,
    updated timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON campus.event_org(account) WHERE active;
CREATE TABLE campus.event (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    author bigint NOT NULL REFERENCES app_account,
    org uuid REFERENCES campus.event_org,
    created timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON campus.event(author,created DESC);
CREATE INDEX ON campus.event(org) WHERE org IS NOT NULL;

-- 审核、图片和个人编辑均指向具体版本，待审版不影响正在展示的内容。
CREATE TABLE campus.event_revision (
    event uuid REFERENCES campus.event ON DELETE CASCADE,
    version int NOT NULL CHECK(version>0),
    state text NOT NULL CHECK(state IN ('published','pending','rejected','cancelled','old')),
    data jsonb NOT NULL CHECK (jsonb_typeof(data->'sessions')='array' AND jsonb_array_length(data->'sessions') BETWEEN 1 AND 20),
    credit_verified boolean NOT NULL DEFAULT false,
    public_cancelled boolean NOT NULL DEFAULT false CHECK(NOT public_cancelled OR state='cancelled'),
    note text NOT NULL DEFAULT '',
    created timestamptz NOT NULL DEFAULT now(),
    first_day date NOT NULL, last_day date NOT NULL,
    PRIMARY KEY(event,version)
);
CREATE UNIQUE INDEX ON campus.event_revision(event,state) WHERE state IN ('pending','published');
CREATE INDEX ON campus.event_revision(state,created DESC);
CREATE INDEX ON campus.event_revision(first_day,last_day,event)
    WHERE state='published' OR public_cancelled;
CREATE FUNCTION campus.event_dates() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    SELECT min((s->>'start')::timestamp::date),
           max(coalesce(nullif(s->>'end',''), s->>'start')::timestamp::date)
    INTO NEW.first_day, NEW.last_day FROM jsonb_array_elements(NEW.data->'sessions') s;
    RETURN NEW;
END $$;
CREATE TRIGGER event_dates BEFORE INSERT OR UPDATE OF data ON campus.event_revision
FOR EACH ROW EXECUTE FUNCTION campus.event_dates();

CREATE TABLE campus.event_photo (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    event uuid NOT NULL REFERENCES campus.event ON DELETE CASCADE,
    bytes bytea NOT NULL CHECK (octet_length(bytes) BETWEEN 1 AND 1048576)
);
CREATE INDEX ON campus.event_photo(event);
-- 个人标记与纠错同时支持学校文章和用户活动，只保留定位信息，不复制受限内容。
CREATE TABLE campus.event_report (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    event uuid NOT NULL, version int NOT NULL,
    reporter bigint NOT NULL REFERENCES app_account ON DELETE CASCADE,
    note text NOT NULL, handled boolean NOT NULL DEFAULT false,
    created timestamptz NOT NULL DEFAULT now(),
    UNIQUE(event,version,reporter)
);
CREATE INDEX ON campus.event_report(created) WHERE NOT handled;
CREATE TABLE campus.event_mark (
    account bigint REFERENCES app_account ON DELETE CASCADE, event uuid, session text,
    followed boolean NOT NULL, registered boolean NOT NULL,
    updated timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(account,event,session)
);
CREATE TABLE campus.event_epoch (
    singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton), stamp uuid NOT NULL DEFAULT gen_random_uuid()
);
INSERT INTO campus.event_epoch DEFAULT VALUES;
CREATE FUNCTION campus.event_changed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE campus.event_epoch SET stamp=gen_random_uuid();
    PERFORM pg_notify('youpu_live','0:campus');
    RETURN NULL;
END $$;
CREATE TRIGGER event_changed AFTER INSERT OR UPDATE OR DELETE OR TRUNCATE ON campus.event_revision
FOR EACH STATEMENT EXECUTE FUNCTION campus.event_changed();
CREATE TRIGGER org_changed AFTER INSERT OR UPDATE OR DELETE OR TRUNCATE ON campus.event_org
FOR EACH STATEMENT EXECUTE FUNCTION campus.event_changed();

-- 只识别带年份、日期和时分的明确时间。校方原文缺失、无效或只有报名截止时不生成场次。
CREATE FUNCTION campus.event_time(raw text) RETURNS timestamp LANGUAGE plpgsql IMMUTABLE STRICT AS $$
DECLARE
    p text[];
    h int;
BEGIN
    p := regexp_match(raw,
        '([12][0-9]{3})[年./-]([0-9]{1,2})[月./-]([0-9]{1,2})日?[ T]*(?:[（(]?(?:周|星期)[一二三四五六日天][）)]?)? *(上午|下午|晚上|中午)? *([0-9]{1,2})[：:]([0-9]{2})');
    IF p IS NULL OR p[6]::int>59 THEN RETURN NULL; END IF;
    h := p[5]::int;
    IF h>23 THEN RETURN NULL; END IF;
    IF p[4] IN ('下午','晚上','中午') AND h<12 THEN h:=h+12; END IF;
    RETURN make_timestamp(p[1]::int,p[2]::int,p[3]::int,h,p[6]::int,0);
EXCEPTION WHEN datetime_field_overflow THEN RETURN NULL;
END $$;

-- 解析成本放在文章写入端。仅保留原文派生的场次，不改变采集范围、权限、缓存或生命周期。
CREATE FUNCTION campus.event_slots(facts jsonb) RETURNS jsonb LANGUAGE plpgsql IMMUTABLE AS $$
DECLARE
    times jsonb := facts->'eventTime';
    locations jsonb := facts->'location';
    place text;
    cutoff text;
    slot jsonb;
    raw text;
    t timestamp;
    last_time text[];
    ending timestamp;
    slots jsonb := '[]';
    n int := 0;
BEGIN
    IF jsonb_typeof(times)='string' THEN times:=jsonb_build_array(times); END IF;
    IF jsonb_typeof(times) IS DISTINCT FROM 'array' THEN RETURN slots; END IF;
    place := CASE jsonb_typeof(locations)
        WHEN 'string' THEN facts->>'location'
        WHEN 'array' THEN CASE WHEN jsonb_array_length(locations)=1 THEN locations->>0 END END;
    cutoff := CASE WHEN jsonb_typeof(facts->'deadline')='array' THEN facts#>>'{deadline,0}' ELSE facts->>'deadline' END;
    FOR raw IN SELECT value FROM jsonb_array_elements_text(times) LIMIT 20 LOOP
        n:=n+1;
        IF raw ~ '报名|申请|截止|待定|取消' THEN CONTINUE; END IF;
        t := campus.event_time(raw);
        IF t IS NULL THEN CONTINUE; END IF;
        last_time:=regexp_match(raw,'[：:][0-9]{2} *[-–—~至～] *([0-9]{1,2})[：:]([0-9]{2})');
        ending:=NULL;
        IF last_time[1]::int<24 AND last_time[2]::int<60 THEN
            ending:=t::date+make_time(last_time[1]::int,last_time[2]::int,0);
            IF ending<=t THEN ending:=NULL; END IF;
        END IF;
        slot:=jsonb_build_object('id','slot-'||n,'start',to_char(t,'YYYY-MM-DD"T"HH24:MI'),
             'end',coalesce(to_char(ending,'YYYY-MM-DD"T"HH24:MI'),''),
             'place',coalesce(nullif(place,''),facts->>'meeting','地点待核实'),
             'limit',0,'full',false,'opens','','signup','',
             'deadline',coalesce(to_char(campus.event_time(cutoff),'YYYY-MM-DD"T"HH24:MI'),''),
             'instructions',concat_ws(' · ',facts#>>'{audience,0}',facts#>>'{requirements,0}',
                  CASE WHEN cutoff IS NOT NULL THEN '报名截止 '||cutoff END,'参加资格和报名方式请核对原文'));
        slots:=slots||jsonb_build_array(slot);
    END LOOP;
    RETURN slots;
END $$;

CREATE TABLE campus.feed_event (
    id uuid PRIMARY KEY REFERENCES campus.feed_article ON DELETE CASCADE,
    sessions jsonb NOT NULL,first_day date NOT NULL,last_day date NOT NULL
);
CREATE INDEX ON campus.feed_event(first_day,last_day);
CREATE FUNCTION campus.index_event(article uuid, facts jsonb) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    slots jsonb:=campus.event_slots(facts);
BEGIN
    IF slots='[]' THEN
        DELETE FROM campus.feed_event WHERE id=article;
        RETURN;
    END IF;
    INSERT INTO campus.feed_event(id,sessions,first_day,last_day)
    SELECT article,slots,min((s->>'start')::timestamp::date),max((s->>'start')::timestamp::date)
    FROM jsonb_array_elements(slots) s
    ON CONFLICT(id) DO UPDATE SET sessions=excluded.sessions,first_day=excluded.first_day,last_day=excluded.last_day;
END $$;
CREATE FUNCTION campus.index_article_event() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.channel IN ('lecture','notice','startup','abroad') THEN
        PERFORM campus.index_event(NEW.id,NEW.facts);
    ELSIF TG_OP='UPDATE' THEN
        DELETE FROM campus.feed_event WHERE id=NEW.id;
    END IF;
    RETURN NULL;
END $$;
CREATE TRIGGER index_article_event AFTER INSERT OR UPDATE OF facts,channel ON campus.feed_article
FOR EACH ROW EXECUTE FUNCTION campus.index_article_event();
SELECT campus.index_event(id,facts) FROM campus.feed_article WHERE channel IN ('lecture','notice','startup','abroad');
CREATE VIEW campus.school_event AS
SELECT a.id,a.revision AS version,
    jsonb_build_object(
        'orgId','','nickname',coalesce(nullif(a.publisher,''),'学校官网'),'avatar','',
        'title',a.title,'summary',coalesce(a.summary,''),'host',coalesce(a.publisher,''),
        'kind',CASE a.channel WHEN 'lecture' THEN '学术讲座' WHEN 'startup' THEN '创新创业'
            WHEN 'abroad' THEN '实践交流' ELSE '其他' END,
        'link',a.link,'poster','','qr','','visible','{"colleges":[],"grades":[]}'::jsonb,
        'eligible','{"colleges":[],"grades":[]}'::jsonb,'sessions',e.sessions,'benefits','[]'::jsonb
    ) AS data,e.first_day,e.last_day,least(a.expires,a.verified+s.retention,s.allowed_until) expires
FROM campus.feed_event e JOIN campus.feed_visible a USING(id)
JOIN campus.feed_source s ON s.channel=a.channel;
