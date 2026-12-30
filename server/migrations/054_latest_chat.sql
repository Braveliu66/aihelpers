-- 会话列表按最新有效消息恢复本机已移除的会话，已读记录也要能按会话定位。
CREATE INDEX latest_chat ON friendship.delivery(thread, sent_at DESC)
    WHERE recalled_at IS NULL AND status IN ('waiting','purge','done');
