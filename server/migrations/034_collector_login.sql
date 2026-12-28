-- 仅显式授权的专用账号。旧配置仍走手工核验。
CREATE TABLE IF NOT EXISTS management.collector_login (
 profile uuid PRIMARY KEY REFERENCES management.public_collector(profile) ON DELETE CASCADE,
 recipient bigint REFERENCES app_account(id) ON DELETE SET NULL,
 sealed bytea NOT NULL,
 verified_at timestamptz
);
CREATE TABLE IF NOT EXISTS management.collector_challenge (
 profile uuid PRIMARY KEY REFERENCES management.collector_login(profile) ON DELETE CASCADE,
 revision bigint NOT NULL,
 notice uuid NOT NULL UNIQUE REFERENCES management.notice(id) ON DELETE CASCADE,
 step uuid NOT NULL DEFAULT gen_random_uuid(),
 stage text NOT NULL CHECK(stage IN ('choose','selected','code','retry')),
 hint bytea,
 reply bytea,
 expires timestamptz NOT NULL
);
