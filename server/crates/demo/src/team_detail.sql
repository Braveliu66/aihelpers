SELECT t.card||jsonb_build_object(
 'historyVersion',m.history_version, 'leader',t.leader=$2,'joined',m.person IS NOT NULL,'offered',t.transfer=$2,
 'draft',CASE WHEN t.leader=$2 THEN draft END,'pending',t.leader=$2 AND version IS NOT NULL,
 'noteAdmin',CASE WHEN t.leader=$2 THEN note END,
 'muted',m.muted,'confirmed',m.confirmed=t.pin,
 'unread',(SELECT count(*) FROM teams.post p WHERE p.room=t.id AND kind='chat' AND NOT p.recalled AND seq>m.seen AND author<>$2),
 'requested',(SELECT id FROM teams.request WHERE room=t.id AND person=$2 AND state='pending'),
 'waiting',CASE WHEN t.leader=$2 AND NOT closed AND (info->>'deadline')::bigint>extract(epoch from now())
    THEN (SELECT count(*) FROM teams.request WHERE room=t.id AND state='pending') ELSE 0 END,
 'requests',CASE WHEN $4 IN ('','requests') AND t.leader=$2 AND NOT closed AND (info->>'deadline')::bigint>extract(epoch from now()) THEN
   ARRAY(SELECT (CASE WHEN q.profile?'avatarVersion' THEN campus.signature(a,NULL::campus.event_org) ELSE q.profile END)||q.detail||jsonb_build_object('id',q.id)
   FROM teams.request q JOIN teams.person u ON u.id=q.person JOIN campus.appearance a USING(account)
   WHERE q.room=t.id AND q.state='pending' ORDER BY q.id LIMIT 20 OFFSET $5) END,
 'members',CASE WHEN m.person IS NOT NULL THEN ARRAY(
   SELECT (CASE WHEN $4='members' THEN (CASE WHEN x.profile?'avatarVersion' THEN campus.signature(a,NULL::campus.event_org) ELSE x.profile END) ELSE '{}'::jsonb END)||jsonb_build_object('id',person,'confirmed',confirmed=t.pin,'leader',person=t.leader)
   FROM teams.member x JOIN teams.person u ON u.id=x.person JOIN campus.appearance a USING(account) WHERE room=t.id ORDER BY person=t.leader DESC,person) END)
FROM teams.published t LEFT JOIN teams.member m ON m.room=t.id AND m.person=$2
WHERE t.id=$1 AND NOT hidden AND finish>extract(epoch from now())-604800 AND
 (m.person IS NOT NULL OR (info IS NOT NULL AND finish>extract(epoch from now()) AND (cardinality(colleges)=0 OR $3=ANY(colleges))))
