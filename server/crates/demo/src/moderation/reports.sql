WITH filtered AS (
    SELECT * FROM management.mobile_report_queue
    WHERE ($1='' OR kind=$1) AND ($2::uuid IS NULL OR id=$2) AND ($4 OR kind<>'errand')
), page AS (
    SELECT * FROM filtered ORDER BY created DESC NULLS LAST,id DESC,kind LIMIT 20 OFFSET $3
)
SELECT jsonb_build_object('total',(SELECT count(*) FROM filtered),'items',ARRAY(
    SELECT jsonb_build_object('kind',r.kind,'id',r.id,'reason',r.reason,'title',r.title,
        'created',coalesce(floor(extract(epoch FROM r.created))::bigint,0),
        'state',r.state,'version',r.version)
    || CASE WHEN p.id IS NULL THEN '{}'::jsonb ELSE jsonb_build_object('post',
        jsonb_build_object('kind',p.kind,'id',p.id,'title',p.title,'summary',p.summary,
            'created',floor(extract(epoch FROM p.created))::bigint,'version',p.version)) END
    || CASE WHEN f.id IS NULL THEN '{}'::jsonb ELSE jsonb_build_object(
        'evidence',f.evidence,'appeal',f.appeal,'reply',f.reply) END
    FROM page r
    LEFT JOIN (__VISIBLE_POSTS__) p ON p.kind=r.post_kind AND p.id=r.post_id AND p.version=r.post_version
    LEFT JOIN friendship.report f ON $2 IS NOT NULL AND r.kind='friendship' AND f.id=r.id
    ORDER BY r.created DESC NULLS LAST,r.id DESC,r.kind
))
