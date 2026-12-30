-- 只返回本人申请。委托人的候选名单在单条详情核对身份后另读。
WITH cards AS (
    SELECT j.*, j.owner=$1 AND j.subject=$2 AS mine, v.account IS NOT NULL AS owner_valid,
           a.id AS aid, a.state AS applied, a.note, a.progress
    FROM errands.status j
    LEFT JOIN academic.verification_subject v ON v.account=j.owner AND v.subject=j.subject
    LEFT JOIN LATERAL (
        SELECT id,state,note,progress FROM errands.application
        WHERE job=j.id AND account=$1 AND subject=$2 ORDER BY id DESC LIMIT 1
    ) a ON true
    WHERE j.state<>'removed'
      AND (NOT j.unlisted OR (j.owner=$1 AND j.subject=$2) OR a.progress<>'cancelled')
      AND CASE
        WHEN $3::uuid IS NOT NULL THEN j.id=$3
        WHEN $4 THEN (j.owner=$1 AND j.subject=$2) OR a.id IS NOT NULL
        ELSE j.effective_state='open' AND v.account IS NOT NULL
    END
    ORDER BY j.id DESC LIMIT 100
)
SELECT jsonb_strip_nulls(jsonb_build_object(
    'id',j.id,'category',j.category,'title',j.title,'body',j.body,'area',j.area,
    'reward',j.reward,'budget',j.budget,'instant',j.instant,'deadline',j.deadline,
    'capacity',j.capacity,'filled',j.filled,'state',j.effective_state,
    'owner',CASE WHEN j.owner_valid THEN o.nickname ELSE '身份已失效' END,'mine',j.mine,
    'reason',CASE WHEN j.mine AND j.state='rejected' THEN j.reason END,
    'myApplication',CASE WHEN j.aid IS NOT NULL THEN jsonb_build_object(
        'id',j.aid,'state',CASE WHEN j.applied='pending' AND j.effective_state<>'open'
            THEN 'declined' ELSE j.applied END,'note',j.note,'name',me.nickname,'progress',j.progress) END
)), j.owner_valid
FROM cards j JOIN campus.appearance o ON o.account=j.owner
JOIN campus.appearance me ON me.account=$1
ORDER BY j.id DESC
