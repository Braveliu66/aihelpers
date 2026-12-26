-- 按批次汇总指标，不读取交友画像、问答或聊天正文。
WITH rounds AS (
 SELECT id,state,cutoff,reveal_at,duration_ms,failures,config->'version' AS version
 FROM friendship.round ORDER BY id DESC LIMIT 20 OFFSET $1
), signups AS (
 SELECT round_id,count(*) AS registrations,
 count(*) FILTER(WHERE data->>'mode'='friendship') AS friends,
 count(*) FILTER(WHERE data->>'mode'='partner') AS partners,
 count(*) FILTER(WHERE data->>'mode'='combined') AS combined
 FROM friendship.registration JOIN rounds ON round_id=rounds.id GROUP BY round_id
), pairs AS (
 SELECT m.id,m.round_id,m.reveal_at,r.id IS NOT NULL AS mutual
 FROM friendship.match m JOIN rounds t ON t.id=m.round_id
 LEFT JOIN friendship.relationship r ON m.id=r.id WHERE NOT m.void
), coverage AS (
 SELECT p.round_id,count(DISTINCT mm.account) AS recommended
 FROM pairs p JOIN friendship.match_member mm ON p.id=mm.match_id GROUP BY p.round_id
), messages AS (
 SELECT p.id,
 count(DISTINCT sender) FILTER(WHERE d.sent_at<=p.reveal_at+interval '48 hours')=2 AS replied,
 count(DISTINCT sender) FILTER(WHERE d.sent_at>=p.reveal_at+interval '1 day' AND d.sent_at<p.reveal_at+interval '7 days')=2 AS week,
 count(DISTINCT sender) FILTER(WHERE d.sent_at>=p.reveal_at+interval '28 days')=2 AS later
 FROM pairs p JOIN friendship.delivery d ON p.id=d.thread WHERE d.status NOT IN ('cancelled','removed') GROUP BY p.id
), results AS (
 SELECT round_id,count(*) AS matches,count(*) FILTER(WHERE mutual) AS mutual,
 count(*) FILTER(WHERE replied) AS replied,count(*) FILTER(WHERE week) AS week,count(*) FILTER(WHERE later) AS later
 FROM pairs LEFT JOIN messages USING(id) GROUP BY round_id
), invites AS (
 SELECT round_id,count(*) AS proposals,count(*) FILTER(WHERE state='accepted') AS accepted
 FROM pairs p JOIN friendship.invitation i ON p.id=i.thread GROUP BY round_id
), feedback AS (
 SELECT round_id,count(*) AS ratings,round(avg(rating),1) AS satisfaction,
 count(*) FILTER(WHERE met) AS met,count(met) AS answered
 FROM pairs p JOIN friendship.feedback f ON p.id=f.match_id GROUP BY round_id
)
SELECT to_jsonb(t)||coalesce(to_jsonb(s),'{}')||coalesce(to_jsonb(r),'{}')||coalesce(to_jsonb(c),'{}')||
 coalesce(to_jsonb(i),'{}')||coalesce(to_jsonb(f),'{}')
FROM rounds t LEFT JOIN signups s ON s.round_id=t.id
LEFT JOIN coverage c ON c.round_id=t.id
LEFT JOIN results r ON r.round_id=t.id LEFT JOIN invites i ON i.round_id=t.id
LEFT JOIN feedback f ON f.round_id=t.id ORDER BY t.id DESC
