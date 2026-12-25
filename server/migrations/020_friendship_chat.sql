-- 互选建立一条关系，沿用匹配的 UUID 作会话标识。双方的内部账号不出库。
CREATE TABLE friendship.relationship (
    id uuid PRIMARY KEY REFERENCES friendship.match,
    a bigint NOT NULL REFERENCES app_account,
    b bigint NOT NULL REFERENCES app_account,
    active boolean NOT NULL DEFAULT true,
    CHECK(a<b)
);
CREATE UNIQUE INDEX one_active_relationship ON friendship.relationship(a,b) WHERE active;
CREATE INDEX relationship_peer ON friendship.relationship(b) WHERE active;
CREATE TABLE friendship.connection_kind (
    thread uuid NOT NULL REFERENCES friendship.relationship,
    kind text NOT NULL CHECK(kind IN ('friendship','partner')),
    proposer bigint NOT NULL REFERENCES app_account,
    accepted boolean NOT NULL DEFAULT false,
    PRIMARY KEY(thread,kind)
);
CREATE TABLE friendship.conversation (
    id uuid PRIMARY KEY REFERENCES friendship.relationship,
    school text NOT NULL,
    touched timestamptz NOT NULL DEFAULT now()
);
-- 每次获取会话或中转消息时重新核验，不能仅依赖历史配对或客户端缓存。
CREATE VIEW friendship.active_thread AS
SELECT c.id,c.school,c.touched,r.a,r.b
FROM friendship.conversation c JOIN friendship.relationship r ON r.id=c.id
JOIN friendship.match m ON m.id=r.id AND m.a=r.a AND m.b=r.b
WHERE r.active AND NOT m.void AND m.reveal_at<=now()
AND (SELECT count(DISTINCT p.account) FROM friendship.people p
     WHERE p.account IN(r.a,r.b) AND p.school=c.school)=2
AND NOT EXISTS (
    SELECT FROM friendship.block WHERE
        (account=r.a AND peer=r.b) OR (account=r.b AND peer=r.a)
);

CREATE TABLE friendship.delivery (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    thread uuid NOT NULL REFERENCES friendship.conversation,
    sender bigint NOT NULL REFERENCES app_account,
    recipient bigint NOT NULL REFERENCES app_account,
    client_id uuid NOT NULL,
    sent_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    status text NOT NULL DEFAULT 'waiting' CHECK(status IN
        ('waiting','purge','done','expired','expired_ack','cancelled','removed')),
    seen boolean NOT NULL DEFAULT false,
    CHECK(sender<>recipient), UNIQUE(sender,client_id)
);
CREATE INDEX friendship_pending ON friendship.delivery(recipient,id) WHERE status IN ('waiting','expired');
CREATE INDEX friendship_delivery_unread ON friendship.delivery(thread,recipient) WHERE NOT seen;
CREATE INDEX friendship_delivery_expiry ON friendship.delivery(sent_at) WHERE status='waiting';
CREATE INDEX friendship_delivery_purge ON friendship.delivery(thread) WHERE status IN ('purge','cancelled');

CREATE TABLE friendship.invitation (
    id uuid PRIMARY KEY,
    thread uuid NOT NULL REFERENCES friendship.conversation,
    activity text NOT NULL,
    creator bigint NOT NULL REFERENCES app_account,
    proposer bigint NOT NULL REFERENCES app_account,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL CHECK(ends_at>starts_at),
    place text NOT NULL CHECK(length(place) BETWEEN 1 AND 100),
    revision integer NOT NULL DEFAULT 1,
    state text NOT NULL DEFAULT 'pending' CHECK(state IN ('pending','accepted','declined'))
);
CREATE INDEX friendship_invitations ON friendship.invitation(thread,starts_at);

CREATE TABLE friendship.event_cursor (
    account bigint PRIMARY KEY REFERENCES app_account ON DELETE CASCADE,
    last_id bigint NOT NULL
);
CREATE TABLE friendship.event (
    id bigint NOT NULL,
    account bigint NOT NULL REFERENCES app_account ON DELETE CASCADE,
    kind text NOT NULL,
    ref uuid,
    at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(account,id)
);
-- 行锁保证同一收件人的游标提交顺序，批量揭晓也不为每个用户占用共享的 advisory lock 配额。
CREATE FUNCTION friendship.signal_event() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO friendship.event_cursor(account,last_id) VALUES(NEW.account,1)
        ON CONFLICT(account) DO UPDATE SET last_id=friendship.event_cursor.last_id+1
        RETURNING last_id INTO NEW.id;
    PERFORM pg_notify('friendship_changed',NEW.account::text);
    RETURN NEW;
END $$;
CREATE TRIGGER signal_event BEFORE INSERT ON friendship.event
    FOR EACH ROW EXECUTE FUNCTION friendship.signal_event();

CREATE FUNCTION friendship.disconnect() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE friendship.delivery SET status='cancelled',seen=true
      WHERE thread=OLD.id AND status='waiting';
    DELETE FROM friendship.event WHERE account IN (OLD.a, OLD.b) AND ref=OLD.id;
    INSERT INTO friendship.event(account,kind,ref)
        VALUES(OLD.a,'closed',OLD.id),(OLD.b,'closed',OLD.id);
    RETURN NEW;
END $$;
CREATE TRIGGER disconnect AFTER UPDATE OF active ON friendship.relationship
    FOR EACH ROW WHEN (OLD.active AND NOT NEW.active) EXECUTE FUNCTION friendship.disconnect();
