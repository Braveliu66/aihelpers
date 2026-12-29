-- $1、$2 始终成对核对。单条详情的访问已在同一快照中由 job.sql 检查。
WITH cards AS (
    SELECT j.*, j.owner=$1 AND j.subject=$2 AS mine,
           a.id AS aid, a.state AS applied, a.note
    FROM errands.job j
    LEFT JOIN LATERAL (
        SELECT id,state,note FROM errands.application
        WHERE job=j.id AND account=$1 AND subject=$2 ORDER BY id DESC LIMIT 1
    ) a ON true
    WHERE j.state<>'removed' AND CASE
        WHEN $4::uuid IS NOT NULL THEN j.id=$4
        WHEN $5 THEN (j.owner=$1 AND j.subject=$2) OR a.id IS NOT NULL
        ELSE j.state='open' AND j.deadline>$3 AND EXISTS (
            SELECT FROM academic.verification_subject WHERE account=j.owner AND subject=j.subject)
    END
    ORDER BY j.id DESC LIMIT 100
)
SELECT jsonb_strip_nulls(jsonb_build_object(
    'id',j.id,'category',j.category,'title',j.title,'body',j.body,'area',j.area,
    'reward',j.reward,'budget',j.budget,'instant',j.instant,'deadline',j.deadline,
    'state',CASE WHEN j.state IN ('pending','open') AND j.deadline<=$3 THEN 'expired' ELSE j.state END,
    'owner',o.nickname,'mine',j.mine,
    'reason',CASE WHEN j.mine AND j.state='rejected' THEN j.reason END,
    'myApplication',CASE WHEN j.aid IS NOT NULL THEN jsonb_build_object(
        'id',j.aid,'state',j.applied,'note',j.note,'name',me.nickname) END,
    'applications',CASE WHEN $4 IS NOT NULL AND j.mine THEN ARRAY(
        SELECT jsonb_build_object('id',a.id,'state',a.state,'note',a.note,'name',p.nickname)
        FROM errands.application a
        JOIN campus.appearance p ON p.account=a.account
        JOIN academic.verification_subject v ON v.account=a.account AND v.subject=a.subject
        WHERE a.job=j.id AND (
            (a.state='pending' AND j.state='open' AND j.deadline>$3)
            OR (a.state='accepted' AND j.state IN ('active','submitted')))
        ORDER BY a.id
    ) END,
    'helper',CASE WHEN $4 IS NOT NULL AND (j.mine OR j.applied='accepted')
                  AND j.state IN ('active','submitted') THEN (
        SELECT p.nickname FROM errands.application a
        JOIN campus.appearance p ON p.account=a.account
        JOIN academic.verification_subject v ON v.account=a.account AND v.subject=a.subject
        WHERE a.job=j.id AND a.state='accepted'
    ) END
))
FROM cards j JOIN campus.appearance o ON o.account=j.owner
JOIN campus.appearance me ON me.account=$1
ORDER BY j.id DESC
