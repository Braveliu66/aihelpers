-- 管理员下架不物理删除帖子、图片或关联记录。
ALTER TABLE sharing.post ADD COLUMN hidden boolean NOT NULL DEFAULT false;
ALTER TABLE market.item ADD COLUMN hidden boolean NOT NULL DEFAULT false;

-- 统一覆盖列表、图片、收藏、举报、商品卡和聊天收件箱，包括卖家本人。
CREATE OR REPLACE FUNCTION market.visible_items(viewer bigint, viewer_school text)
RETURNS TABLE(id uuid) LANGUAGE sql STABLE AS $$
    SELECT i.id FROM market.item i
    JOIN market.grp g ON g.id=i.id
    JOIN market.people p ON p.account_id=g.seller
    WHERE NOT i.hidden AND (g.seller=viewer OR (
        p.school=g.school AND (i.scope='city' OR g.school=viewer_school)
        AND NOT EXISTS (SELECT FROM market.relation r
            WHERE r.owner=viewer AND r.peer=g.seller AND r.mode='mute')
    ))
$$;
