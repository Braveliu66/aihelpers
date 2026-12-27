CREATE SCHEMA IF NOT EXISTS planner;
CREATE TABLE planner.space(
 owner bigint PRIMARY KEY REFERENCES app_account(id) ON DELETE CASCADE,
 rev bigint NOT NULL DEFAULT 0
);
CREATE TABLE planner.device(
 owner bigint REFERENCES planner.space ON DELETE CASCADE, device uuid, files boolean NOT NULL,
 PRIMARY KEY(owner,device)
);
-- Folder and task documents share a cursor. Private fields, including filenames, are sealed together.
CREATE TABLE planner.item(
 owner bigint REFERENCES planner.space ON DELETE CASCADE, id text, rev bigint NOT NULL,
 body bytea NOT NULL, parents text[] NOT NULL, hashes text[] NOT NULL,
 folder boolean NOT NULL, removed timestamptz, purged boolean NOT NULL,
 PRIMARY KEY(owner,id), UNIQUE(owner,rev)
);
CREATE TABLE planner.receipt(
 owner bigint REFERENCES planner.space ON DELETE CASCADE, operation uuid,
 digest bytea NOT NULL, rev bigint NOT NULL, created timestamptz DEFAULT now(),
 PRIMARY KEY(owner,operation)
);
CREATE TABLE planner.blob(
 owner bigint REFERENCES planner.space ON DELETE CASCADE, hash text, size int NOT NULL,
 body bytea NOT NULL, PRIMARY KEY(owner,hash)
);
CREATE TABLE planner.part(
 owner bigint REFERENCES planner.space ON DELETE CASCADE, hash text, part int,
 size int NOT NULL, body bytea NOT NULL, created timestamptz DEFAULT now(),
 PRIMARY KEY(owner,hash,part)
);
