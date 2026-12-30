-- 正文仅存在于卖方学校的临时库及收发设备，列表不读取消息正文。
SELECT jsonb_build_object(
    'id',t.id, 'item',g.id, 'peer',market.publisher(p,$2,campus.signature(a,NULL)),
    'selling',g.seller=$1,'state',t.state,'ended',coalesce(g.ended,''),
    'title',coalesce(i.title,''),'price',coalesce(i.price,0),'photo',i.photo IS NOT NULL,
    'reserved',i.reserved IS NOT NULL,'reservedHere',coalesce(i.reserved=t.id,false),
    'recallVersion',(SELECT count(*) FROM market.delivery d WHERE d.thread=t.id AND d.recalled_at IS NOT NULL),
    'lastAt',coalesce(floor(extract(epoch FROM latest.sent_at)*1000)::bigint,0),
    'lastId',coalesce(latest.id::text,''),'unread',CASE WHEN r.mode IS NULL AND NOT blocked THEN
        (SELECT count(*) FROM market.delivery d WHERE d.thread=t.id AND d.recipient=$1
         AND NOT d.silent AND NOT d.seen AND d.recalled_at IS NULL AND d.status NOT IN ('cancelled','expired')) ELSE 0 END,
    'folded',f.owner IS NOT NULL,'mode',coalesce(r.mode,'normal'),'blocked',blocked)
FROM market.thread t JOIN market.grp g ON g.id=t.group_id
JOIN market.people p ON p.account_id=CASE WHEN t.buyer=$1 THEN g.seller ELSE t.buyer END
JOIN campus.appearance a ON a.account=p.account_id
LEFT JOIN market.visible_items($1,$2) v ON v.id=g.id
LEFT JOIN market.item i ON i.id=v.id
LEFT JOIN market.fold f ON f.owner=$1 AND f.group_id=g.id
LEFT JOIN market.relation r ON r.owner=$1 AND r.peer=p.account_id
CROSS JOIN LATERAL (SELECT EXISTS(SELECT FROM market.relation b WHERE b.mode='block' AND
   ((b.owner=$1 AND b.peer=p.account_id) OR (b.peer=$1 AND b.owner=p.account_id))) AS blocked) access
LEFT JOIN LATERAL (
    SELECT id,sent_at FROM market.delivery d WHERE d.thread=t.id
        AND (d.recipient<>$1 OR NOT d.silent) AND d.recalled_at IS NULL AND d.status NOT IN ('cancelled','expired')
    ORDER BY d.id DESC LIMIT 1
) latest ON true
WHERE (g.seller=$1 OR t.buyer=$1) AND t.state<>'closed'
ORDER BY latest.id DESC NULLS LAST
