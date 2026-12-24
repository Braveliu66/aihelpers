-- 单校首版。只分配刷新时刻，不由此授予后台访问权限。
CREATE TABLE refresh_slot (
    identity_id bigint PRIMARY KEY,
    second_of_day integer NOT NULL CHECK (second_of_day BETWEEN 0 AND 86399),
    authorized_until timestamptz,
    due timestamptz
);
CREATE INDEX refresh_slot_time ON refresh_slot (due) WHERE due IS NOT NULL;

CREATE TABLE public_source (
    school text PRIMARY KEY CHECK (school = 'hitwh'),
    enabled boolean NOT NULL DEFAULT false,
    next_check timestamptz NOT NULL DEFAULT now(),
    checked_at timestamptz,
    valid_until timestamptz,
    min_interval interval NOT NULL DEFAULT interval '1 hour' CHECK (min_interval >= interval '1 minute'),
    lifetime interval NOT NULL DEFAULT interval '1 day' CHECK (lifetime > interval '0')
);
INSERT INTO public_source (school) VALUES ('hitwh');

-- 全校一个公开列表快照，无用户标识。受限正文与附件不在读取范围。
CREATE TABLE public_notice (
    school text REFERENCES public_source,
    position integer NOT NULL,
    title text NOT NULL,
    published date NOT NULL,
    link text NOT NULL,
    PRIMARY KEY (school, link)
);
