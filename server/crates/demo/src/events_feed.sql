-- 权限、版本和响应在同一语句快照中读取。命中版本时不取正文，不向学校或共享缓存写入私人数据。
, who AS (
    SELECT v.*, (now() AT TIME ZONE 'Asia/Shanghai')::date AS today,
        jsonb_build_object('college',v.college,'grade',v.grade,
        'orgs',ARRAY(SELECT jsonb_build_object('id',id,'name',name)
            FROM campus.event_org WHERE account=v.account AND active ORDER BY name),
        'colleges',ARRAY(SELECT DISTINCT c.name FROM campus.colleges c JOIN campus.campuses s
            ON s.id=c.campus WHERE s.school='hitwh' AND c.name<>'' ORDER BY c.name),
        'grades',ARRAY(SELECT k.reported_grade FROM campus.classes k
            JOIN campus.majors m ON m.id=k.major JOIN campus.colleges c ON c.id=m.college
            JOIN campus.campuses s ON s.id=c.campus WHERE s.school='hitwh' AND k.reported_grade<>''
            UNION SELECT v.grade WHERE v.grade<>'' ORDER BY 1)) AS me
    FROM viewer v WHERE v.account IS NOT NULL
), page AS MATERIALIZED (
    SELECT w.me, coalesce($2::text::date,w.today) lo, coalesce($3::text::date,w.today+30) hi,
        encode(sha256(convert_to(jsonb_build_array(
            'calendar-v1',w.account,w.owner,w.me,w.today,$2,$3,$4::uuid,$5::bool,$6::bigint,
            (SELECT stamp FROM campus.event_epoch),
            (SELECT stamp FROM campus.browse_version WHERE kind='feed'),
            (SELECT min(expires) FROM campus.school_event WHERE expires>now())
        )::text,'utf8')),'hex') AS tag
    FROM who w
)
SELECT v.account IS NOT NULL,
    CASE WHEN v.account IS NULL THEN NULL
    WHEN p.tag=$7 THEN jsonb_build_object('unchanged',true,'version',p.tag)::text
    WHEN p.tag=$8 THEN ''
    ELSE (
        WITH slice AS MATERIALIZED (
            SELECT c.*,d.starts FROM catalog c
            CROSS JOIN LATERAL (
                SELECT min(s->>'start') starts FROM jsonb_array_elements(c.data->'sessions') s
                WHERE $5 OR $4 IS NOT NULL OR (
                    (s->>'start')::timestamp::date<=p.hi
                    AND coalesce(nullif(s->>'end',''),s->>'start')::timestamp::date>=p.lo
                )
            ) d
            WHERE (CASE WHEN $5 THEN c.mine ELSE c.shown END)
                AND ($4 IS NULL OR c.id=$4)
                AND ($5 OR $4 IS NOT NULL OR (c.first_day<=p.hi AND c.last_day>=p.lo))
                AND d.starts IS NOT NULL
            ORDER BY d.starts,c.id LIMIT 61 OFFSET $6
        )
        SELECT jsonb_build_object('items',ARRAY(
            SELECT data || jsonb_build_object(
                'id',id,'version',version,'state',state,'source',source,'owned',owned,
                'orgIntro',coalesce((SELECT intro FROM campus.event_org o WHERE o.id=slice.org),''),
                'verified',org IS NOT NULL,'creditVerified',credit_verified,
                'orgId',coalesce(org::text,''),'nickname',coalesce(org_name,data->>'nickname'),'note',note)
            FROM slice ORDER BY starts,id LIMIT 60
        ),'version',p.tag,'me',p.me,'more',EXISTS(SELECT FROM slice OFFSET 60))
        WHERE $4 IS NULL OR EXISTS(SELECT FROM slice)
    )::text END,p.tag
FROM viewer v LEFT JOIN page p ON true
