WITH queue AS (
 SELECT v.id,v.post,v.id version,v.created,NULL::text reason,NULL::uuid reply
 FROM experience.post_version v JOIN experience.post p ON p.id=v.post
 WHERE v.state='pending' AND NOT p.hidden AND $1<>'reports'
 UNION ALL
 SELECT r.id,r.post,v.id,v.created,r.reason,r.reply FROM experience.report r
 JOIN experience.post_version v ON v.post=r.post AND v.state='published'
 WHERE NOT r.done AND $1='reports'
)
SELECT jsonb_build_object('id',q.id,'kind',p.kind,'title',v.title,'created',q.created,
 'body',coalesce(a.body,v.body),'reason',q.reason,'reply',q.reply,
 'categories',ARRAY(SELECT category FROM experience.post_category WHERE version=v.id),
 'colleges',ARRAY(SELECT c.name FROM experience.post_college pc JOIN campus.colleges c ON c.id=pc.college WHERE pc.post=p.id),
 'photos',CASE WHEN $2<>'' AND q.reply IS NULL THEN ARRAY(SELECT replace(encode(jpeg,'base64'),chr(10),'') FROM experience.photo WHERE version=v.id ORDER BY position) END)
FROM queue q JOIN experience.post p ON p.id=q.post JOIN experience.post_version v ON v.id=q.version
LEFT JOIN experience.reply a ON a.id=q.reply
WHERE $2='' OR q.id::text=$2 ORDER BY q.created,q.id LIMIT 20 OFFSET $3
