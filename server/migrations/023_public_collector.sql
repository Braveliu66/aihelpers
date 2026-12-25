-- 账号别名只作展示。浏览器目录用随机编号，校方凭据、身份与资料不进管理库。
CREATE TABLE management.public_collector (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    alias text NOT NULL UNIQUE CHECK (alias ~ '^[a-zA-Z][a-zA-Z0-9_-]{0,39}$'),
    school text NOT NULL DEFAULT 'hitwh' CHECK(school='hitwh'),
    campus text NOT NULL DEFAULT '威海' CHECK(campus='威海'),
    section text NOT NULL DEFAULT 'rooms' CHECK(section='rooms'),
    profile uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    state text NOT NULL DEFAULT 'new' CHECK(state IN ('new','verifying','ready','enabled','removing')),
    revision bigint NOT NULL DEFAULT 1,
    registered boolean NOT NULL DEFAULT false,
    changed_at timestamptz NOT NULL DEFAULT now(),
    checked_at timestamptz,
    last_error text
);
CREATE UNIQUE INDEX public_collector_active ON management.public_collector(school,campus,section)
 WHERE state='enabled';
