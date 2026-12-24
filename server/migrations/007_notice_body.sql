-- 列表视图不包含正文。只有详情接口在核实可见性后才能投影此列。
ALTER TABLE campus.feed_article ADD COLUMN body text CHECK (channel='notice' OR body IS NULL);
UPDATE campus.feed_article SET list_hash=NULL WHERE channel='notice';
