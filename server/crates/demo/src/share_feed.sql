-- Scope, filter, count reactions and sort before loading photos or comments.
WITH matches AS (
    SELECT p.*, r.*
    FROM sharing.post p
    CROSS JOIN LATERAL (
        SELECT count(*) FILTER (WHERE kind='like') AS likes,
               count(*) FILTER (WHERE kind='favorite') AS favorites,
               coalesce(bool_or(kind='like' AND account=$2),false) AS liked,
               coalesce(bool_or(kind='favorite' AND account=$2),false) AS favorited
        FROM sharing.reaction WHERE post=p.id
    ) r
    WHERE p.school=$1 AND NOT p.hidden AND ($3::uuid IS NULL OR p.id=$3)
      AND ($4::text IS NULL OR p.tab=$4)
      AND ($5::text IS NULL OR p.category=$5)
      AND ($6::text IS NULL OR strpos(lower(p.title||' '||p.place||' '||p.body),lower($6))>0)
      AND p.cents BETWEEN $7 AND $8
      AND ($9::text IS NULL OR p.price_type=$9)
      AND ($10::int IS NULL OR p.created_at >=
          ((now() AT TIME ZONE 'Asia/Shanghai') - make_interval(months=>$10)) AT TIME ZONE 'Asia/Shanghai')
      AND (NOT $11 OR p.tried)
      AND CASE $12::text WHEN 'posts' THEN p.author=$2
               WHEN 'likes' THEN r.liked WHEN 'favorites' THEN r.favorited ELSE true END
), page AS (
    SELECT * FROM matches
    ORDER BY CASE $13::text WHEN 'likes' THEN likes WHEN 'favorites' THEN favorites END DESC,
             CASE $13 WHEN 'asc' THEN cents END ASC,
             CASE $13 WHEN 'desc' THEN cents END DESC, created_at DESC, id DESC
    LIMIT 21 OFFSET $14
)
SELECT (jsonb_build_object(
    'id',p.id,
    'photos',(SELECT jsonb_agg(f.id ORDER BY f.position) FROM sharing.photo f WHERE f.post=p.id),
    'author',b.byline->>'nickname','byline',b.byline,
    'createdAt',floor(extract(epoch FROM p.created_at))::bigint,
    'owned',p.author=$2,'liked',p.liked,'favorited',p.favorited,
    'likes',p.likes,'favorites',p.favorites,
    'commentCount',(SELECT count(*) FROM sharing.comment c WHERE c.post=p.id)
) || CASE WHEN $3 IS NULL AND coalesce($6,'')='' AND $12 IS NULL THEN jsonb_build_object('_card',p.card_version)
    ELSE jsonb_build_object('tab',p.tab,'category',p.category,'title',p.title,'cents',p.cents,
        'priceType',p.price_type,'tried',p.tried) END
    || CASE WHEN $3 IS NULL THEN jsonb_build_object('link','','place','','body','') ELSE jsonb_build_object(
    'link',p.link,'place',p.place,'body',p.body,'comments',coalesce((
        SELECT jsonb_agg(jsonb_build_object('id',c.id,'author',cb.byline->>'nickname','byline',cb.byline,'body',c.body,
                   'createdAt',floor(extract(epoch FROM c.created_at))::bigint,'replyTo',c.reply_to)
                   ORDER BY c.created_at,c.id)
        FROM sharing.comment c JOIN sharing.member m ON m.account=c.author
        JOIN campus.appearance ca ON ca.account=c.author
        CROSS JOIN LATERAL (SELECT campus.signature(ca,NULL,CASE WHEN c.legacy THEN m.alias END) byline) cb
        WHERE c.post=p.id
    ),'[]'::jsonb)
) END)::text FROM page p
JOIN sharing.member m ON m.account=p.author
JOIN campus.appearance a ON a.account=p.author
LEFT JOIN campus.event_org o ON o.id=p.org
CROSS JOIN LATERAL (SELECT campus.signature(a,o,CASE WHEN p.legacy THEN m.alias END) byline) b
ORDER BY CASE $13 WHEN 'likes' THEN p.likes WHEN 'favorites' THEN p.favorites END DESC,
         CASE $13 WHEN 'asc' THEN p.cents END ASC,
         CASE $13 WHEN 'desc' THEN p.cents END DESC,p.created_at DESC,p.id DESC
