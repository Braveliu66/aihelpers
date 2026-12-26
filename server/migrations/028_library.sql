-- 每个账号有独立游标。计数行同时是写入锁，保证版本分配顺序和提交顺序一致。
CREATE SCHEMA library;

CREATE TABLE library.space (
    owner bigint PRIMARY KEY REFERENCES app_account ON DELETE CASCADE,
    public_id uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    revision bigint NOT NULL DEFAULT 0,
    used_bytes bigint NOT NULL DEFAULT 0 CHECK (used_bytes >= 0),
    code_digest bytea UNIQUE,
    code_until timestamptz
);

CREATE TABLE library.desktop (
    digest bytea PRIMARY KEY,
    owner bigint NOT NULL REFERENCES library.space ON DELETE CASCADE,
    expires_at timestamptz NOT NULL DEFAULT now() + interval '12 hours'
);
CREATE INDEX desktop_owner ON library.desktop (owner);
CREATE INDEX desktop_expiry ON library.desktop (expires_at);

CREATE FUNCTION library.revoke_all(account_id bigint) RETURNS void LANGUAGE sql AS $$
    UPDATE library.space SET code_digest=NULL, code_until=NULL WHERE owner=account_id;
    DELETE FROM library.desktop WHERE owner=account_id;
$$;

-- 和普通会话一样，账号重新启用也不能恢复旧电脑会话。
CREATE FUNCTION library.disabled() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM library.revoke_all(NEW.id);
    RETURN NEW;
END $$;
CREATE TRIGGER library_disabled AFTER UPDATE OF disabled ON app_account
    FOR EACH ROW WHEN (NEW.disabled) EXECUTE FUNCTION library.disabled();

-- 目录写入永远不自动挂接原件。即使摘要相同，也需客户端主动上传并校验后才能读取。
CREATE TABLE library.blob (
    owner bigint NOT NULL REFERENCES library.space ON DELETE CASCADE,
    sha256 text NOT NULL,
    content bytea NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 33554432),
    PRIMARY KEY(owner, sha256)
);
ALTER TABLE library.blob ALTER COLUMN content SET STORAGE EXTERNAL;

CREATE TABLE library.item (
    owner bigint NOT NULL REFERENCES library.space ON DELETE CASCADE,
    id uuid NOT NULL,
    revision bigint NOT NULL,
    metadata jsonb NOT NULL,
    attachment text CHECK (attachment = metadata->>'sha256'),
    PRIMARY KEY(owner,id),
    UNIQUE(owner,revision),
    FOREIGN KEY(owner,attachment) REFERENCES library.blob(owner,sha256)
);

CREATE VIEW library.feed AS
    SELECT owner, id, revision,
           metadata || jsonb_build_object('id',id,'revision',revision,'hasFile',attachment IS NOT NULL) AS item
    FROM library.item;
