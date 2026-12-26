-- 只留累计学分绩和专业排名的变化点。原汇总仍是当前值，重复核实不移动历史时间。
CREATE TABLE academic.gpa_history (
    owner bigint NOT NULL REFERENCES school_identity ON DELETE CASCADE,
    item text NOT NULL,
    revision integer NOT NULL,
    checked_at timestamptz NOT NULL,
    data jsonb NOT NULL,
    PRIMARY KEY(owner, item, revision)
);

CREATE FUNCTION academic.gpa_point(s academic.gpa_statistics) RETURNS jsonb
LANGUAGE sql IMMUTABLE AS $$
    SELECT jsonb_strip_nulls(jsonb_build_object(
        'from', s.start_term, 'to', s.end_term,
        'average_text', s.data->>'average_text',
        'average', coalesce(to_jsonb(s.average),s.data->'average'),
        'rank', CASE WHEN s.rank_position IS NOT NULL AND s.rank_total IS NOT NULL
                     THEN jsonb_build_array(s.rank_position,s.rank_total) END))
$$;

CREATE FUNCTION academic.record_gpa_point() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    point jsonb := academic.gpa_point(NEW);
BEGIN
    IF TG_OP = 'INSERT' OR (point->'average',point->'rank')
           IS DISTINCT FROM (academic.gpa_point(OLD)->'average',academic.gpa_point(OLD)->'rank') THEN
        INSERT INTO academic.gpa_history(owner,item,revision,checked_at,data)
        VALUES(NEW.owner,NEW.item,NEW.revision,NEW.checked_at,point);
    END IF;
    RETURN NULL;
END $$;

CREATE TRIGGER gpa_history AFTER INSERT OR UPDATE OF data ON academic.gpa_statistics
    FOR EACH ROW WHEN (NEW.scope='cumulative') EXECUTE FUNCTION academic.record_gpa_point();

-- 建触发器后再回填，沿用校方上次核实时间，不推测更早的记录。
INSERT INTO academic.gpa_history(owner,item,revision,checked_at,data)
SELECT owner,item,revision,checked_at,academic.gpa_point(s)
FROM academic.gpa_statistics s WHERE scope='cumulative';
