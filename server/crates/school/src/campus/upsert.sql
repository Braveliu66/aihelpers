-- 一个栏目一次写入。失败项可以新建列表记录，不能覆盖已有的详情。
WITH updated AS (
 INSERT INTO campus.feed_article AS old
    (school,site,channel,external_id,term_start,published,title,publisher,link,summary,facts,
     expires,list_hash,detail_checked,active_until,body)
 SELECT s.school,s.site,s.channel,i.external_id,s.starts,i.published,i.title,i.publisher,i.link,i.summary,i.facts,
        (i.published::date+interval '6 months') AT TIME ZONE 'Asia/Shanghai',i.list_hash,
        CASE WHEN i.list_hash IS NOT NULL THEN now() END,i.active_until,
        CASE WHEN campus.needs_body(s.channel,i.publisher,i.facts) THEN i.body END
 FROM campus.feed_access s CROSS JOIN jsonb_to_recordset($2::text::jsonb)
   AS i(external_id text,published timestamp,title text,publisher text,link text,summary text,
        facts jsonb,list_hash text,active_until timestamp,body text)
 WHERE s.channel=$1 AND s.permitted
   AND i.published::date BETWEEN (s.starts-interval '1 month')::date AND s.today
   AND i.published::date+interval '6 months'>s.today
 ON CONFLICT(school,site,channel,external_id) DO UPDATE SET
   revision=old.revision+((old.title,old.publisher,old.link,old.published,old.summary,old.facts,old.body)
      IS DISTINCT FROM (excluded.title,excluded.publisher,excluded.link,excluded.published,excluded.summary,excluded.facts,excluded.body))::int,
   term_start=excluded.term_start,published=excluded.published,title=excluded.title,publisher=excluded.publisher,
   link=excluded.link,summary=excluded.summary,facts=excluded.facts,verified=now(),expires=excluded.expires,
   list_hash=excluded.list_hash,detail_checked=excluded.detail_checked,active_until=excluded.active_until,body=excluded.body
 WHERE excluded.detail_checked IS NOT NULL OR old.detail_checked IS NULL AND old.list_hash IS NULL
   AND old.publisher IS NULL AND old.summary IS NULL
 RETURNING WITH (OLD AS prev, NEW AS cur) prev.id IS NULL AS added,prev.revision<cur.revision AS changed
)
SELECT count(*) FILTER(WHERE added),count(*) FILTER(WHERE changed) FROM updated
