SELECT CASE WHEN j.state IN ('pending','open') AND j.deadline <= $4 THEN 'expired' ELSE j.state END,
       j.instant, j.owner=$2 AND j.subject=$3,
       coalesce(a.account=$2 AND a.subject=$3,false),
       o.account IS NOT NULL, h.account IS NOT NULL,
       j.owner=$2 OR j.subject=$3,
       (SELECT state FROM errands.application
        WHERE job=j.id AND account=$2 AND subject=$3 ORDER BY id DESC LIMIT 1)
FROM errands.job j
LEFT JOIN errands.application a ON a.job=j.id AND a.state='accepted'
LEFT JOIN academic.verification_subject o ON o.account=j.owner AND o.subject=j.subject
LEFT JOIN academic.verification_subject h ON h.account=a.account AND h.subject=a.subject
WHERE j.id=$1 AND j.state<>'removed'
