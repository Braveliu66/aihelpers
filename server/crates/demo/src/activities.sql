-- 只返回可访问的原记录和通用提示，应用内再根据当前权限打开详情。
WITH permission AS (
    SELECT CASE WHEN b.active=false THEN NULL
      WHEN a.school_subject IS NOT NULL THEN
        CASE WHEN NOT EXISTS (SELECT FROM school_identity i
            WHERE i.school='hitwh' AND (NOT i.active OR i.account_id<>a.id)
               AND sha256(convert_to('hitwh:'||i.student,'UTF8'))=a.school_subject) THEN 'hitwh' END
      WHEN b.active THEN b.school WHEN a.password_hash IS NOT NULL THEN t.school END school
    FROM app_account a LEFT JOIN school_identity b ON b.account_id=a.id
    LEFT JOIN sharing.temporary_access t ON t.account_id=a.id AND t.granted_at<=now() AND now()<t.expires_at
    WHERE a.id=$1 AND NOT a.disabled
), actions AS (
    SELECT r.activity_id::text id,'share' AS type,'好物分享' title,'你的分享收到了点赞' body,
        r.created_at created,p.id target
      FROM sharing.post p JOIN sharing.reaction r ON r.post=p.id JOIN permission x ON x.school=p.school
      WHERE NOT p.hidden AND p.author=$1 AND r.kind='like' AND r.account<>$1
    UNION
    SELECT c.id::text,'share','好物分享','你的分享收到了评论',c.created_at,p.id
      FROM sharing.post p JOIN sharing.comment c ON c.post=p.id JOIN permission x ON x.school=p.school
      WHERE NOT p.hidden AND p.author=$1 AND c.author<>$1
    UNION
    SELECT c.id::text,'share','好物分享','你的评论收到了回复',c.created_at,p.id
      FROM sharing.comment m JOIN sharing.comment c ON c.reply_to=m.id
      JOIN sharing.post p ON p.id=c.post JOIN permission x ON x.school=p.school
      WHERE NOT p.hidden AND m.author=$1 AND c.author<>$1 AND p.author<>$1
    UNION
    SELECT v.id::text||'-'||v.state,'experience','经验与求助',
        CASE WHEN v.state='returned' THEN '投稿已退回，请查看处理说明' ELSE '投稿已通过审核' END,
        v.reviewed_at,p.id
      FROM experience.post p JOIN experience.post_version v ON v.post=p.id
      WHERE p.author=$1 AND experience.visible(p,$1) AND v.state IN ('published','approved','returned')
    UNION
    SELECT r.id::text||CASE WHEN appeal IS NULL THEN '-report' ELSE '-appeal' END,'friend','同频交友',
        CASE WHEN appeal IS NULL THEN '举报已处理' ELSE '申诉已处理' END,r.resolved_at,r.id
      FROM friendship.report r JOIN friendship.people p USING(account)
      WHERE r.account=$1 AND r.state='closed'
)
SELECT jsonb_build_object('id',id,'type',type,'title',title,'body',body,
    'created',floor(extract(epoch FROM created)*1000)::bigint,'target',target)
FROM actions WHERE created>now()-interval '90 days' ORDER BY created DESC,id DESC LIMIT 500
