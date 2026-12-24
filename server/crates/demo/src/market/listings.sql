-- 商品与图片共用生命周期。售出、下架时不删除另存的聊天分组。
CREATE TABLE IF NOT EXISTS market.item (
    id uuid PRIMARY KEY REFERENCES market.grp ON DELETE CASCADE,
    scope text NOT NULL CHECK (scope IN ('campus', 'city')),
    title text NOT NULL,
    price integer NOT NULL CHECK (price BETWEEN 0 AND 999999999),
    category text NOT NULL,
    condition text NOT NULL,
    description text NOT NULL,
    place text NOT NULL,
    photo bytea,
    reserved uuid REFERENCES market.thread ON DELETE SET NULL
);
CREATE TABLE IF NOT EXISTS market.favorite (
    owner bigint NOT NULL REFERENCES app_account ON DELETE CASCADE,
    item uuid NOT NULL REFERENCES market.item ON DELETE CASCADE,
    PRIMARY KEY (owner, item)
);
CREATE INDEX IF NOT EXISTS market_favorite_item ON market.favorite(item);
CREATE TABLE IF NOT EXISTS market.report (
    reporter bigint NOT NULL REFERENCES app_account ON DELETE CASCADE,
    target bigint NOT NULL REFERENCES app_account ON DELETE CASCADE,
    item uuid REFERENCES market.grp ON DELETE CASCADE,
    reason text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE NULLS NOT DISTINCT (reporter, target, item)
);

-- 列表、图片、收藏、举报和联系申请使用相同的访问规则。
CREATE OR REPLACE FUNCTION market.visible_items(viewer bigint, viewer_school text)
RETURNS TABLE(id uuid) LANGUAGE sql STABLE AS $$
    SELECT i.id FROM market.item i
    JOIN market.grp g ON g.id=i.id
    JOIN market.people p ON p.account_id=g.seller
    WHERE g.seller=viewer OR (
        p.school=g.school AND (i.scope='city' OR g.school=viewer_school)
        AND NOT EXISTS (SELECT FROM market.relation r
            WHERE r.owner=viewer AND r.peer=g.seller AND r.mode='mute')
    )
$$;
