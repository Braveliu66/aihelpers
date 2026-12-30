SELECT j.effective_state, j.instant, j.owner=$2 AND j.subject=$3,
       coalesce(a.account=$2 AND a.subject=$3,false),
       o.account IS NOT NULL, h.account IS NOT NULL,
       j.owner=$2 OR j.subject=$3,
       (SELECT state FROM errands.application
        WHERE job=j.id AND account=$2 AND subject=$3 ORDER BY id DESC LIMIT 1),
       j.capacity, j.filled, a.id, a.progress
FROM errands.status j
LEFT JOIN errands.application a ON a.job=j.id AND a.state='accepted'
    AND (a.id=$4 OR ($4::uuid IS NULL AND j.capacity=1))
LEFT JOIN academic.verification_subject o ON o.account=j.owner AND o.subject=j.subject
LEFT JOIN academic.verification_subject h ON h.account=a.account AND h.subject=a.subject
WHERE j.id=$1 AND j.state<>'removed'
  AND (NOT j.unlisted OR (j.owner=$2 AND j.subject=$3) OR EXISTS (
      SELECT FROM errands.application participant WHERE participant.job=j.id
      AND participant.account=$2 AND participant.subject=$3 AND participant.progress<>'cancelled'))
