WITH viewer AS MATERIALIZED (
 SELECT school,college FROM people WHERE account=$1
), posts AS (
 SELECT p.*,v.id version,v.title,v.body,v.state,v.reason,v.created edited,
  p.author=$1 owned,p.manual OR p.accepted IS NOT NULL solved,
  ARRAY(SELECT category FROM post_category WHERE version=v.id ORDER BY category) categories,
  ARRAY(SELECT college FROM post_college WHERE post=p.id ORDER BY college) colleges,
  r.*
 FROM post p
 JOIN viewer u ON u.school=p.school
 JOIN post_version v ON v.post=p.id AND
  CASE WHEN $4 IN ('posts','draft') THEN p.author=$1 AND v.state<>'old'
    AND (v.state<>'published' OR NOT EXISTS(SELECT FROM post_version d WHERE d.post=p.id AND d.state IN ('pending','returned','approved')))
   ELSE v.state='published' END
 CROSS JOIN LATERAL (
   SELECT count(*) FILTER(WHERE kind='like') likes,count(*) FILTER(WHERE kind='favorite') favorites,
    coalesce(bool_or(kind='like' AND account=$1),false) liked,
    coalesce(bool_or(kind='favorite' AND account=$1),false) favorited
   FROM reaction WHERE post=p.id AND reply IS NULL
 ) r
 WHERE NOT p.hidden AND (p.author=$1 OR p.campus_wide OR EXISTS (
     SELECT FROM post_college pc WHERE pc.post=p.id AND pc.college=u.college))
   AND ($2::uuid IS NULL OR p.id=$2) AND ($3='' OR p.kind=$3)
   AND ($4<>'favorites' OR r.favorited)
   AND ($4<>'answers' OR (p.kind='help' AND EXISTS(SELECT FROM reply a WHERE a.post=p.id AND a.author=$1 AND a.parent IS NULL AND NOT hidden)))
   AND ($5='' OR strpos(lower(v.title||' '||v.body),lower($5))>0)
   AND ($6='' OR p.campus_wide=($6='school'))
), page AS (
 SELECT * FROM posts WHERE ($7='' OR categories && string_to_array($7,','))
  AND ($8='' OR solved=($8='solved'))
 ORDER BY CASE $9 WHEN 'likes' THEN likes WHEN 'favorites' THEN favorites END DESC,created DESC,id DESC
 LIMIT 21 OFFSET $10
)
SELECT jsonb_build_object('id',p.id,'version',p.version,'kind',p.kind,
 'created',extract(epoch FROM p.created)::bigint,'updated',extract(epoch FROM p.edited)::bigint,
 'orgId',coalesce(p.org::text,''),'byline',b.byline,'orgIntro',coalesce(o.intro,''),
 'state',p.state,'reason',p.reason,'author',b.byline->>'nickname','owned',p.owned,
 'hasPublished',EXISTS(SELECT FROM post_version WHERE post=p.id AND state='published'),
 'colleges',p.colleges,'solved',p.solved,'manual',p.manual,'accepted',p.accepted,
 'revision',p.revision,'likes',p.likes,'liked',p.liked,'favorites',p.favorites,'favorited',p.favorited,
 'count',(SELECT count(*) FROM reply WHERE post=p.id AND NOT hidden),
 'conversion',CASE WHEN p.owned THEN (SELECT jsonb_build_object('id',c.story,'state',d.state,'saved',c.saved)
  FROM conversion c JOIN post_version d ON d.post=c.story AND d.state IN ('returned','pending','approved') WHERE c.source=p.id AND NOT c.finished) END)
 || CASE WHEN $2 IS NULL AND $4='' AND $5='' AND p.campus_wide THEN jsonb_build_object('_card',p.version)
    ELSE jsonb_build_object('title',p.title,'body',CASE WHEN $2 IS NULL THEN left(p.body,130) ELSE p.body END,
        'categories',p.categories,'photos',ARRAY(SELECT id FROM photo WHERE version=p.version ORDER BY position)) END
 || CASE WHEN $2 IS NULL THEN '{}'::jsonb ELSE jsonb_build_object('replies',ARRAY(
 SELECT jsonb_build_object('id',a.id,'parent',a.parent,'body',a.body,'author',ab.byline->>'nickname','byline',ab.byline,'owned',a.author=$1,
 'created',extract(epoch FROM a.created)::bigint,
 'likes',(SELECT count(*) FROM reaction WHERE post=p.id AND reply=a.id),
 'liked',EXISTS(SELECT FROM reaction WHERE post=p.id AND reply=a.id AND account=$1))
 FROM reply a JOIN member am ON am.account=a.author
 JOIN campus.appearance aa ON aa.account=a.author
 CROSS JOIN LATERAL (SELECT campus.signature(aa,NULL,CASE WHEN a.legacy THEN am.alias END) byline) ab
 WHERE a.post=p.id AND NOT a.hidden
 ORDER BY (a.id IS NOT DISTINCT FROM p.accepted) DESC,a.created,a.id)) END
FROM page p
JOIN member m ON m.account=p.author
JOIN campus.appearance pub ON pub.account=p.author
LEFT JOIN campus.event_org o ON o.id=p.org
CROSS JOIN LATERAL (SELECT campus.signature(pub,o,CASE WHEN p.legacy THEN m.alias END) byline) b
ORDER BY CASE $9 WHEN 'likes' THEN likes WHEN 'favorites' THEN favorites END DESC,p.created DESC,p.id DESC
