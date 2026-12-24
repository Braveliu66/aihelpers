CREATE SCHEMA sharing;

-- Public nicknames are independent of login names, account IDs and student numbers.
CREATE TABLE sharing.member (
    account bigint PRIMARY KEY REFERENCES app_account ON DELETE CASCADE,
    alias text NOT NULL DEFAULT ('同学' || upper(substr(gen_random_uuid()::text,1,8)))
);

CREATE TABLE sharing.post (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    school text NOT NULL,
    author bigint NOT NULL REFERENCES sharing.member ON DELETE CASCADE,
    tab text NOT NULL CHECK (tab IN ('goods','food')),
    category text NOT NULL,
    title text NOT NULL,
    cents int NOT NULL CHECK (cents BETWEEN 0 AND 999999999),
    price_type text NOT NULL CHECK (price_type IN ('item','person')),
    link text NOT NULL,
    place text NOT NULL,
    body text NOT NULL,
    tried boolean NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON sharing.post(school,tab,created_at DESC,id DESC);
CREATE INDEX ON sharing.post(author,created_at DESC);

CREATE TABLE sharing.photo (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    post uuid NOT NULL REFERENCES sharing.post ON DELETE CASCADE,
    position int NOT NULL CHECK (position BETWEEN 0 AND 8),
    jpeg bytea NOT NULL,
    UNIQUE(post,position) DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE sharing.reaction (
    post uuid NOT NULL REFERENCES sharing.post ON DELETE CASCADE,
    account bigint NOT NULL REFERENCES app_account ON DELETE CASCADE,
    kind text NOT NULL CHECK (kind IN ('like','favorite')),
    PRIMARY KEY(post,account,kind)
);

CREATE TABLE sharing.comment (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    post uuid NOT NULL REFERENCES sharing.post ON DELETE CASCADE,
    author bigint NOT NULL REFERENCES sharing.member ON DELETE CASCADE,
    body text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    reply_to uuid REFERENCES sharing.comment ON DELETE SET NULL
);
CREATE INDEX ON sharing.comment(post,created_at);
CREATE INDEX ON sharing.comment(reply_to);

CREATE TABLE sharing.report (
    post uuid NOT NULL REFERENCES sharing.post ON DELETE CASCADE,
    account bigint NOT NULL REFERENCES app_account ON DELETE CASCADE,
    body text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(post,account)
);
