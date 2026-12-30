-- 北京时间整点排期。白天错过只补本轮，20:00 的一分钟允许调度器启动最后一轮。
CREATE FUNCTION campus.feed_slot(moment timestamptz) RETURNS timestamptz
LANGUAGE sql IMMUTABLE STRICT AS $$
    SELECT (CASE
        WHEN bj::time < time '08:00' THEN bj::date + time '08:00'
        WHEN bj::time >= time '20:01' THEN (bj::date + 1) + time '08:00'
        ELSE date_trunc('hour', bj)
    END) AT TIME ZONE 'Asia/Shanghai'
    FROM (SELECT moment AT TIME ZONE 'Asia/Shanghai' AS bj) clock
$$;

-- 旧日更预约的次日 08:00 不能挡住今天剩余轮次。已领取过的小时不重复请求。
UPDATE campus.feed_source
SET next_check=greatest(campus.feed_slot(now()),
    campus.feed_slot(date_trunc('hour',attempt,'Asia/Shanghai')+interval '1 hour'))
WHERE isfinite(next_check) AND (next_check AT TIME ZONE 'Asia/Shanghai')::time=time '08:00';
