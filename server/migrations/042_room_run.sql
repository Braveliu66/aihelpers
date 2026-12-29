-- 未完成的旧请求没有开始时间，视为已中断。保留日唯一约束，禁止后台自动重试。
ALTER TABLE school_room_run ADD COLUMN IF NOT EXISTS started_at timestamptz;
ALTER TABLE school_room_run ADD COLUMN IF NOT EXISTS run_token uuid NOT NULL DEFAULT uuidv7();
UPDATE school_room_run SET state='interrupted' WHERE state='running' AND started_at IS NULL;
