-- 列表指纹失效、写入和数据库约束共用一份规则。facts 由白名单解析器生成，不含空字段。
CREATE FUNCTION campus.needs_body(channel text, publisher text, facts jsonb)
RETURNS boolean LANGUAGE sql IMMUTABLE AS $$
    SELECT CASE channel
        WHEN 'notice' THEN true
        WHEN 'lecture' THEN NOT (facts ?& ARRAY['speaker','eventTime']
                              AND facts ?| ARRAY['location','meeting','meetingUrl'])
        WHEN 'abroad' THEN NOT (facts ? 'requirements'
                              AND facts ?| ARRAY['deadline','registrationTime'])
        WHEN 'disclosure' THEN publisher IS NULL OR facts='{}'
        WHEN 'job' THEN publisher IS NULL OR NOT (facts ?& ARRAY['positions','degrees','location','deadline'])
        WHEN 'internship' THEN publisher IS NULL OR NOT (facts ?& ARRAY['positions','requirements','deadline'])
        WHEN 'startup' THEN NOT (facts ? 'requirements'
                              AND facts ?| ARRAY['registrationTime','eventTime','deadline'])
        WHEN 'fair' THEN publisher IS NULL OR NOT (facts ?& ARRAY['eventDate','eventTime']
                              AND facts ?| ARRAY['location','meeting','meetingUrl'])
        ELSE false
    END
$$;
ALTER TABLE campus.feed_article DROP CONSTRAINT feed_article_check,
    ADD CONSTRAINT feed_body_policy CHECK (body IS NULL OR campus.needs_body(channel,publisher,facts));
-- 仅在第一次按新规则核对时重读缺项记录，不改变原有版本、授权或下次运行时间。
UPDATE campus.feed_article SET list_hash=NULL
WHERE channel<>'notice' AND body IS NULL AND campus.needs_body(channel,publisher,facts);
