-- 撤回后保留原序号、发送时间和幂等键。只给当前能看见该消息的成员换历史版本。
-- 保存实际写入时间的小数秒，避免旧整秒四舍五入令两分钟边界提前或延后。
ALTER TABLE teams.post
    ADD COLUMN recalled boolean NOT NULL DEFAULT false,
    ALTER COLUMN created TYPE numeric(20,6),
    ALTER COLUMN created SET DEFAULT extract(epoch FROM clock_timestamp());
ALTER TABLE teams.member ADD COLUMN history_version uuid NOT NULL DEFAULT gen_random_uuid();

-- teams.command 每个事务只处理一条指令，成功插入后同一事务内给各成员写入提醒。
-- 用消息序号关联提醒，不把会话正文、头像和昵称复制到提醒表。
CREATE FUNCTION teams.attach_activity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_TABLE_NAME='post' THEN
        PERFORM set_config('youpu.team_message',NEW.seq::text,true);
    ELSE
        PERFORM set_config('youpu.team_request',NEW.id::text,true);
    END IF;
    RETURN NULL;
END $$;
CREATE TRIGGER attach_message AFTER INSERT ON teams.post FOR EACH ROW
    WHEN (NEW.kind IN ('chat','board')) EXECUTE FUNCTION teams.attach_activity();
CREATE TRIGGER attach_request AFTER INSERT ON teams.request FOR EACH ROW
    EXECUTE FUNCTION teams.attach_activity();
ALTER TABLE teams.alert
    ADD COLUMN seq bigint DEFAULT nullif(current_setting('youpu.team_message',true),'')::bigint,
    ADD COLUMN request_id uuid DEFAULT nullif(current_setting('youpu.team_request',true),'')::uuid,
    ADD COLUMN created bigint;
ALTER TABLE teams.alert ALTER COLUMN created SET DEFAULT floor(extract(epoch FROM clock_timestamp()));

-- 联系申请没有单独的消息类型。旧数据每个会话的第一条为买家申请。
ALTER TABLE market.delivery
    ADD COLUMN is_request boolean NOT NULL DEFAULT false,
    ADD COLUMN recalled_at timestamptz;
UPDATE market.delivery d SET is_request=true
    FROM (SELECT DISTINCT ON (thread) id FROM market.delivery ORDER BY thread,id) a
    WHERE d.id=a.id;
ALTER TABLE friendship.delivery ADD COLUMN recalled_at timestamptz;
ALTER TABLE friendship.event ADD COLUMN message_id uuid;
CREATE INDEX market_recalls ON market.delivery(thread,id) WHERE recalled_at IS NOT NULL;
CREATE INDEX friendship_recalls ON friendship.delivery(thread,id) WHERE recalled_at IS NOT NULL;
