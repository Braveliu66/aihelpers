SELECT teams.card(t)||jsonb_build_object(
 'leader',t.leader=$2,'joined',m.person IS NOT NULL,'offered',t.transfer=$2,
 'draft',CASE WHEN t.leader=$2 THEN draft END,'pending',t.leader=$2 AND version IS NOT NULL,
 'noteAdmin',CASE WHEN t.leader=$2 THEN note END,
 'muted',m.muted,'confirmed',m.confirmed=t.pin,
 'unread',(SELECT count(*) FROM teams.post p WHERE p.room=t.id AND kind='chat' AND seq>m.seen AND author<>$2),
 'requested',(SELECT id FROM teams.request WHERE room=t.id AND person=$2 AND state='pending'),
 'waiting',CASE WHEN t.leader=$2 AND NOT closed AND (info->>'deadline')::bigint>extract(epoch from now())
    THEN (SELECT count(*) FROM teams.request WHERE room=t.id AND state='pending') ELSE 0 END,
 'requests',CASE WHEN $4 IN ('','requests') AND t.leader=$2 AND NOT closed AND (info->>'deadline')::bigint>extract(epoch from now()) THEN
   ARRAY(SELECT profile||detail||jsonb_build_object('id',id) FROM teams.request WHERE room=t.id AND state='pending' ORDER BY id LIMIT 20 OFFSET $5) END,
 'members',CASE WHEN m.person IS NOT NULL THEN ARRAY(
   SELECT (CASE WHEN $4='members' THEN profile ELSE '{}'::jsonb END)||jsonb_build_object('id',person,'confirmed',confirmed=t.pin,'leader',person=t.leader)
   FROM teams.member WHERE room=t.id ORDER BY person=t.leader DESC,person) END)
FROM teams.room t LEFT JOIN teams.member m ON m.room=t.id AND m.person=$2
WHERE t.id=$1 AND NOT hidden AND finish>extract(epoch from now())-604800 AND
 (m.person IS NOT NULL OR (info IS NOT NULL AND finish>extract(epoch from now()) AND (cardinality(colleges)=0 OR $3=ANY(colleges))))
