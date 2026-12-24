CREATE SCHEMA market;

-- 公开别名与学校登录名分离。性别仅允许可信来源写入，用户只能选择是否公开。
CREATE TABLE market.profile (
    account_id bigint PRIMARY KEY REFERENCES app_account,
    public_id uuid UNIQUE NOT NULL DEFAULT uuidv7(),
    nickname text NOT NULL DEFAULT ('小伙伴' || upper(substr(gen_random_uuid()::text,1,6))),
    gender text,
    show_gender boolean NOT NULL DEFAULT false
);
-- 仅由开发库管理员按已确认的账号 ID 授予，不写入教务身份或登录会话。
CREATE TABLE market.temporary_access (
    account_id bigint PRIMARY KEY REFERENCES app_account ON DELETE CASCADE,
    school text NOT NULL CHECK (school='hitwh'),
    granted_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL CHECK (expires_at>granted_at)
);
CREATE VIEW market.people AS
SELECT p.*, CASE WHEN a.disabled THEN NULL
    WHEN a.school_subject IS NOT NULL THEN
        CASE WHEN NOT EXISTS (SELECT FROM school_identity i WHERE i.school='hitwh'
            AND (NOT i.active OR i.account_id<>a.id)
            AND sha256(convert_to('hitwh:'||i.student,'UTF8'))=a.school_subject)
            THEN 'hitwh' END
    WHEN b.active THEN b.school ELSE t.school END AS school,
    t.account_id IS NOT NULL AS temporary
FROM market.profile p JOIN app_account a ON a.id=p.account_id
LEFT JOIN school_identity b ON b.account_id=a.id
LEFT JOIN market.temporary_access t ON t.account_id=a.id
    AND NOT a.disabled AND a.password_hash IS NOT NULL AND a.school_subject IS NULL
    AND b.id IS NULL AND t.granted_at<=now() AND now()<t.expires_at;

CREATE FUNCTION market.person(p market.people, viewer_school text) RETURNS jsonb
LANGUAGE sql STABLE AS $$
    SELECT jsonb_build_object('id',p.public_id,'name',p.nickname,
      'school',coalesce(s.label,''),'student',p.school IS NOT NULL,
      'temporary',p.temporary,
      'label',CASE WHEN p.school IS NULL THEN '外校 · 未认证'
          WHEN p.school=viewer_school THEN '本校学生' ELSE s.label END
          || CASE WHEN p.temporary THEN ' · 临时' ELSE '' END,
      'gender',CASE WHEN p.school IS NOT NULL AND NOT p.temporary AND p.show_gender THEN coalesce(p.gender,'') ELSE '' END)
    FROM (SELECT CASE p.school WHEN 'hitwh' THEN '哈尔滨工业大学（威海）'
        WHEN 'sdu' THEN '山东大学（威海）' ELSE p.school END AS label) s
$$;

CREATE TABLE market.relation (
    owner bigint REFERENCES market.profile,
    peer bigint REFERENCES market.profile,
    mode text NOT NULL CHECK (mode IN ('mute','block')),
    PRIMARY KEY(owner,peer), CHECK(owner<>peer)
);

-- 商品被物理删除后，按原卖方学校继续路由，不保留商品快照。
CREATE TABLE market.grp (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    seller bigint NOT NULL REFERENCES market.profile,
    school text NOT NULL,
    ended text CHECK (ended IN ('sold','withdraw')),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX market_seller ON market.grp(seller);
CREATE TABLE market.thread (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    group_id uuid NOT NULL REFERENCES market.grp,
    buyer bigint NOT NULL REFERENCES market.profile,
    state text NOT NULL CHECK(state IN ('pending','accepted','closed')),
    UNIQUE(group_id,buyer)
);
CREATE INDEX market_buyer ON market.thread(buyer);
CREATE TABLE market.fold (
    owner bigint REFERENCES market.profile, group_id uuid REFERENCES market.grp,
    PRIMARY KEY(owner,group_id)
);

-- 主库只记投递位置和状态，不存正文。清理失败保留 purge，后台重试。
CREATE TABLE market.delivery (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    thread uuid NOT NULL REFERENCES market.thread,
    sender bigint NOT NULL REFERENCES market.profile,
    recipient bigint NOT NULL REFERENCES market.profile,
    client_id uuid NOT NULL,
    sent_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    silent boolean NOT NULL,
    seen boolean NOT NULL DEFAULT false,
    status text NOT NULL DEFAULT 'waiting' CHECK(status IN ('waiting','purge','done','expired','cancelled')),
    UNIQUE(sender,client_id),
    CHECK(sender<>recipient)
);
CREATE INDEX market_recent ON market.delivery(thread,id DESC);
CREATE INDEX market_receiving ON market.delivery(recipient,status,id);
CREATE INDEX market_cleanup ON market.delivery(sent_at) WHERE status IN ('waiting','purge','cancelled');
