-- 每个任务独立编号，基于全部申请排序，撤回或改选不改变其他人的编号。
WITH applicants AS (
    SELECT *,row_number() OVER (ORDER BY id) AS ordinal FROM errands.application WHERE job=$1
)
SELECT jsonb_strip_nulls(jsonb_build_object(
    'id',a.id,'state',a.state,'progress',a.progress,
    'note',CASE WHEN v.account IS NULL OR a.progress IN ('cancelled','done') THEN '' ELSE a.note END,
    'name',concat(CASE WHEN v.account IS NULL THEN '身份已失效' ELSE p.nickname END,' · ',a.ordinal,' 号')
)), v.account IS NOT NULL
FROM applicants a
JOIN campus.appearance p ON p.account=a.account
LEFT JOIN academic.verification_subject v ON v.account=a.account AND v.subject=a.subject
WHERE a.job=$1 AND (a.state='accepted' OR ($2 AND a.state='pending' AND v.account IS NOT NULL))
ORDER BY a.id
