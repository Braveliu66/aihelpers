-- NULL 表示无有效教务主体，0 表示已确认主体、个人信息尚未采集。
CREATE FUNCTION academic.profile_version(who bigint) RETURNS integer LANGUAGE sql STABLE AS $$
    SELECT coalesce(d.revision,0)
    FROM academic.verification_subject v LEFT JOIN academic.students d ON d.owner=v.owner
    WHERE v.account=who
$$;
