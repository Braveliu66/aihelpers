CREATE TABLE IF NOT EXISTS market_relay_owner (
    singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),
    school text NOT NULL
);
CREATE TABLE IF NOT EXISTS market_transfer (
    id uuid PRIMARY KEY,
    thread uuid NOT NULL,
    sender bigint NOT NULL,
    recipient bigint NOT NULL,
    nonce bytea NOT NULL CHECK(octet_length(nonce)=12),
    payload bytea NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL DEFAULT now()+interval '72 hours'
);
CREATE INDEX IF NOT EXISTS market_transfer_expiry ON market_transfer(expires_at);
CREATE INDEX IF NOT EXISTS market_transfer_recipient ON market_transfer(recipient,created_at,id);
