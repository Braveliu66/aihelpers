-- 每次请求重查当前登录、学籍与组织负责人。shown 只允许公开版本，mine 只允许负责人最近一版。
WITH viewer AS MATERIALIZED (
    SELECT i.account,i.owner,i.college,i.grade
    FROM app_session s JOIN app_account a ON a.id=s.account_id
    LEFT JOIN campus.event_identity i ON i.account=a.id
    WHERE s.digest=$1 AND s.expires_at>now() AND NOT a.disabled
), catalog AS NOT MATERIALIZED (
    SELECT e.id,r.version,r.state,r.data,r.first_day,r.last_day,
        CASE WHEN e.org IS NULL THEN 'student' ELSE 'org' END AS source,
        e.org,o.name AS org_name,w.owned,r.credit_verified,
        CASE WHEN w.owned THEN r.note ELSE '' END AS note,
        w.owned AND NOT EXISTS (
            SELECT FROM campus.event_revision n WHERE n.event=e.id AND n.version>r.version
        ) AS mine,
        (r.state='published' OR r.public_cancelled) AND (w.owned OR (
            (r.data#>'{visible,colleges}'='[]' OR r.data#>'{visible,colleges}' ? v.college)
            AND (r.data#>'{visible,grades}'='[]' OR r.data#>'{visible,grades}' ? v.grade)
        )) AS shown
    FROM campus.event e JOIN campus.event_revision r ON r.event=e.id
    LEFT JOIN campus.event_org o ON o.id=e.org
    CROSS JOIN viewer v
    CROSS JOIN LATERAL (SELECT coalesce(o.account,e.author)=v.account AS owned) w
    WHERE v.account IS NOT NULL AND (e.org IS NULL OR o.active) AND r.state<>'old'
    UNION ALL
    SELECT s.id,s.version,'published',s.data,s.first_day,s.last_day,
        'school',NULL,NULL,false,false,'',false,true
    FROM campus.school_event s WHERE s.expires>now()
)
