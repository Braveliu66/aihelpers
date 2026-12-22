DO $$ BEGIN
  IF current_database() <> 'aihelper_load' THEN RAISE EXCEPTION 'isolated load DB only'; END IF;
END $$;
INSERT INTO feed_state(channel,checked_at,last_success)
SELECT c, now(), now() FROM unnest(ARRAY['notices','lectures']) AS c
ON CONFLICT(channel) DO UPDATE SET checked_at=now(),last_success=now();
INSERT INTO articles(channel,id,title,published_on,publisher,url,verified_at,expires_at)
SELECT c, c||'-'||n, 'Isolated load test '||n, current_date, NULL,
       'https://example.invalid/'||c||'/'||n, now(), now() + interval '1 hour'
FROM unnest(ARRAY['notices','lectures']) AS c CROSS JOIN generate_series(1,20) AS n
ON CONFLICT(channel,id) DO UPDATE SET verified_at=now(),expires_at=excluded.expires_at;
