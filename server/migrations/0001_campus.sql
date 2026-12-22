CREATE TABLE feed_state (
    channel text PRIMARY KEY,
    checked_at timestamptz NOT NULL,
    last_success timestamptz
);
CREATE TABLE articles (
    channel text NOT NULL,
    id text NOT NULL,
    title text NOT NULL,
    published_on date NOT NULL,
    publisher text,
    url text NOT NULL,
    verified_at timestamptz NOT NULL,
    version bigint NOT NULL DEFAULT 1,
    PRIMARY KEY (channel, id)
);
CREATE INDEX articles_latest ON articles (channel, published_on DESC, id DESC);
CREATE TABLE withdrawals (
    channel text NOT NULL,
    id text NOT NULL,
    PRIMARY KEY (channel,id)
);
