SELECT jsonb_build_object('id',id,'title',title,'body',body,'created',created,'report',reported)
FROM (
 SELECT version id,draft->>'title' title,concat_ws(' · ',draft->>'kind',draft->>'fields',draft->>'note',
    CASE WHEN cardinality(colleges)=0 THEN '全校' ELSE array_to_string(colleges,'、') END) body,
    to_timestamp(created) created,false reported
 FROM teams.room WHERE $1='' AND version IS NOT NULL AND NOT hidden AND finish>extract(epoch from now())
 UNION ALL
 SELECT id,reason,evidence,created,true FROM teams.report WHERE $1='reports' AND NOT done
) q ORDER BY created,id OFFSET $2 LIMIT 20
