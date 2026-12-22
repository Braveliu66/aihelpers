-- Only the last attempt is kept. Never store raw page bodies or credentials.
ALTER TABLE feed_state ADD COLUMN error_kind text;
