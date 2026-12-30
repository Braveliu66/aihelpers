-- 旧群聊提醒没有序号，无法证明属于本次入队。不为已离队者展示队内摘要。
SELECT jsonb_strip_nulls(jsonb_build_object(
 'id',a.id,'room',a.room,'label',a.label,'created',a.created,
 'title',CASE WHEN m.person IS NOT NULL THEN t.info->>'title' END,
 'read',CASE WHEN p.kind='chat' THEN p.seq<=m.seen END,
 'seq',p.seq,'kind',CASE WHEN q.id IS NOT NULL THEN 'apply' ELSE p.kind END,
 'byline',CASE WHEN q.id IS NOT NULL OR NOT p.legacy THEN campus.signature(c,NULL::campus.event_org) END))
FROM teams.alert a JOIN teams.room t ON t.id=a.room
LEFT JOIN teams.member m ON m.room=a.room AND m.person=a.person
LEFT JOIN teams.post p ON p.room=a.room AND p.seq=a.seq
LEFT JOIN teams.request q ON q.room=a.room AND q.id=a.request_id AND q.state='pending'
 AND t.leader=a.person AND NOT t.closed AND (t.info->>'deadline')::bigint>extract(epoch FROM now())
LEFT JOIN teams.person u ON u.id=coalesce(p.author,q.person)
LEFT JOIN campus.appearance c ON c.account=u.account
WHERE a.person=$1 AND NOT t.hidden AND t.finish>extract(epoch FROM now())-604800
 AND (a.request_id IS NULL OR q.id IS NOT NULL)
 AND ((a.seq IS NULL AND a.label NOT IN ('群聊有新消息','有人回复了留言'))
    OR (m.person IS NOT NULL AND NOT p.recalled AND (p.kind<>'chat' OR p.seq>m.since_seq)))
ORDER BY a.id DESC LIMIT 100
