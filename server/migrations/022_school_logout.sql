-- 仅保存本次已核验设备的隔离目录编号，不保存设备密钥或 Cookie。
ALTER TABLE app_session ADD COLUMN IF NOT EXISTS school_profile uuid;
