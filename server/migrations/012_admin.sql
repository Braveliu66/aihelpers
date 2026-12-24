-- 旧用户的注册时间不可推断。会话管理使用独立编号，永不返回令牌或摘要。
ALTER TABLE app_account ADD COLUMN registered_at timestamptz, ADD COLUMN disabled boolean NOT NULL DEFAULT false;
ALTER TABLE app_account ALTER COLUMN registered_at SET DEFAULT now();
ALTER TABLE app_session ADD COLUMN session_id uuid NOT NULL DEFAULT uuidv7() UNIQUE;
CREATE FUNCTION revoke_disabled_sessions() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  DELETE FROM app_session WHERE account_id=NEW.id;
  RETURN NEW;
END $$;
CREATE TRIGGER disable_account AFTER UPDATE OF disabled ON app_account
FOR EACH ROW WHEN (NEW.disabled) EXECUTE FUNCTION revoke_disabled_sessions();

-- 采集暂停与授权撤销分离。保留在途租约和当前有效文章。
ALTER TABLE campus.feed_source ADD COLUMN paused boolean NOT NULL DEFAULT false;
CREATE TABLE campus.feed_run (
  lease uuid PRIMARY KEY, channel text NOT NULL, started timestamptz NOT NULL,
  finished timestamptz, error text, added bigint DEFAULT 0, changed bigint DEFAULT 0, failed int DEFAULT 0
);
CREATE INDEX ON campus.feed_run(channel,started DESC);
CREATE SCHEMA management;
CREATE TABLE management.owner (
  singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton), username text NOT NULL,
  hash text NOT NULL, secret bytea NOT NULL, last_step bigint NOT NULL DEFAULT 0
);
CREATE TABLE management.audit (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, at timestamptz NOT NULL DEFAULT now(),
  actor text NOT NULL, action text NOT NULL, target text NOT NULL, reason text NOT NULL, success boolean NOT NULL
);
CREATE TABLE management.threshold (key text PRIMARY KEY, value double precision NOT NULL);
INSERT INTO management.threshold VALUES
('cpu',85),('memory',85),('disk',90),('connections',80),('p95',2),('errors',5),('api_down',60),
('db_down',60),('feed_failure',0),('queue',30),('missing',60);
CREATE TABLE management.alert (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, key text NOT NULL, level text NOT NULL,
 started timestamptz NOT NULL, resolved timestamptz, confirmed boolean DEFAULT false, muted_until timestamptz
);
CREATE UNIQUE INDEX ON management.alert(key) WHERE resolved IS NULL;
