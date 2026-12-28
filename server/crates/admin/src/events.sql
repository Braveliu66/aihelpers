-- 举报绑定当时的版本，不能在活动更新后把新内容当成举报证据。
WITH queue AS (
  SELECT r.event AS id, r.event, r.version, r.state, r.data, r.credit_verified,
         r.created, NULL::text AS reason
  FROM campus.event_revision r
  WHERE $1 IN ('pending','published') AND r.state=$1
  UNION ALL
  SELECT t.id, t.event, t.version,
         CASE WHEN s.id IS NOT NULL THEN 'published'
              WHEN r.state='cancelled' AND NOT r.public_cancelled THEN 'removed'
              ELSE coalesce(r.state,'expired') END,
         coalesce(r.data,s.data), coalesce(r.credit_verified,false), t.created, t.note
  FROM campus.event_report t
  LEFT JOIN campus.event_revision r ON r.event=t.event AND r.version=t.version
  LEFT JOIN campus.school_event s ON s.id=t.event AND s.version=t.version AND s.expires>now()
  WHERE $1='reports' AND NOT t.handled
)
SELECT jsonb_build_object(
  'id',q.id, 'event',q.event, 'version',q.version, 'state',q.state,
  'source',CASE WHEN e.id IS NULL THEN 'school' WHEN e.org IS NULL THEN 'student' ELSE 'org' END,
  'creditVerified',q.credit_verified, 'orgActive',coalesce(o.active,false),
  'title',q.data->>'title', 'nickname',q.data->>'nickname', 'kind',q.data->>'kind',
  'start',q.data#>>'{sessions,0,start}', 'created',q.created, 'reason',q.reason
) || CASE WHEN $2='' THEN '{}'::jsonb ELSE jsonb_build_object(
  'data',q.data,
  'photos',(SELECT jsonb_object_agg(k,encode(p.bytes,'base64'))
            FROM unnest(ARRAY['avatar','poster','qr']) AS k
            JOIN campus.event_photo p ON p.event=q.event AND p.id::text=q.data->>k)
) END
FROM queue q
LEFT JOIN campus.event e ON e.id=q.event
LEFT JOIN campus.event_org o ON o.id=e.org
WHERE ($2='' OR q.id::text=$2)
  AND ($3='' OR strpos(lower(concat_ws(' ',q.data->>'title',q.data->>'nickname')),lower($3))>0)
ORDER BY CASE WHEN $1='published' THEN q.created END DESC, q.created, q.id
LIMIT 20 OFFSET $4
