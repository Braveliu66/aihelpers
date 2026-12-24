-- 新业务表只接受新采集结果。旧库仅复用已核验的身份和账号关联。
CREATE SCHEMA IF NOT EXISTS campus;
CREATE SCHEMA IF NOT EXISTS academic;
CREATE TABLE IF NOT EXISTS campus.schools (
    code text PRIMARY KEY, name text NOT NULL
);
CREATE TABLE IF NOT EXISTS campus.campuses (
    id uuid PRIMARY KEY DEFAULT uuidv7(), school text NOT NULL REFERENCES campus.schools,
    name text NOT NULL, UNIQUE(school,name)
);
CREATE TABLE IF NOT EXISTS campus.colleges (
    id uuid PRIMARY KEY DEFAULT uuidv7(), campus uuid NOT NULL REFERENCES campus.campuses,
    name text NOT NULL, UNIQUE(campus,name)
);
CREATE TABLE IF NOT EXISTS campus.majors (
    id uuid PRIMARY KEY DEFAULT uuidv7(), college uuid NOT NULL REFERENCES campus.colleges,
    name text NOT NULL, UNIQUE(college,name)
);
CREATE TABLE IF NOT EXISTS campus.classes (
    id uuid PRIMARY KEY DEFAULT uuidv7(), major uuid NOT NULL REFERENCES campus.majors,
    reported_grade text NOT NULL, name text NOT NULL, UNIQUE(major,reported_grade,name)
);
CREATE TABLE IF NOT EXISTS academic.enrollments (
    id uuid PRIMARY KEY DEFAULT uuidv7(), owner bigint NOT NULL REFERENCES school_identity ON DELETE CASCADE,
    class_id uuid NOT NULL REFERENCES campus.classes, admission_grade text, current_grade text,
    valid_from timestamptz NOT NULL DEFAULT now(), valid_until timestamptz
);
CREATE UNIQUE INDEX IF NOT EXISTS one_current_class ON academic.enrollments(owner) WHERE valid_until IS NULL;
CREATE INDEX IF NOT EXISTS class_members ON academic.enrollments(class_id,owner) WHERE valid_until IS NULL;
CREATE TABLE IF NOT EXISTS academic.academic_terms (
    owner bigint PRIMARY KEY REFERENCES school_identity ON DELETE CASCADE,
    current_term text NOT NULL, previous_term text, checked_at timestamptz NOT NULL DEFAULT now()
);

-- 同一栏目统一保留校方响应的已筛选字段。查询列由数据库从该份数据生成，避免双写不一致。
CREATE TABLE IF NOT EXISTS academic.students (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    owner bigint NOT NULL REFERENCES school_identity ON DELETE CASCADE,
    scope text NOT NULL, item text NOT NULL, data jsonb NOT NULL,
    revision integer NOT NULL DEFAULT 1, checked_at timestamptz NOT NULL DEFAULT now(),
    student_no text GENERATED ALWAYS AS ((data #>> '{学号}')) STORED,
    name text GENERATED ALWAYS AS ((data #>> '{姓名}')) STORED,
    student_status text GENERATED ALWAYS AS ((data #>> '{学籍状态}')) STORED,
    UNIQUE(owner,scope,item), UNIQUE(owner)
);
CREATE TABLE IF NOT EXISTS academic.schedules (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    owner bigint NOT NULL REFERENCES school_identity ON DELETE CASCADE,
    scope text NOT NULL, item text NOT NULL, data jsonb NOT NULL,
    revision integer NOT NULL DEFAULT 1, checked_at timestamptz NOT NULL DEFAULT now(),
    term text GENERATED ALWAYS AS ((data #>> '{term}')) STORED,
    week text GENERATED ALWAYS AS ((data #>> '{week}')) STORED,
    UNIQUE(owner,scope,item),
    CHECK (term = scope AND coalesce(week,'total') = item)
);
CREATE TABLE IF NOT EXISTS academic.exam_arrangements (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    owner bigint NOT NULL REFERENCES school_identity ON DELETE CASCADE,
    scope text NOT NULL, item text NOT NULL, data jsonb NOT NULL,
    revision integer NOT NULL DEFAULT 1, checked_at timestamptz NOT NULL DEFAULT now(),
    course_code text GENERATED ALWAYS AS ((data #>> '{课程代码}')) STORED,
    course_name text GENERATED ALWAYS AS ((data #>> '{课程名称}')) STORED,
    exam_time text GENERATED ALWAYS AS ((data #>> '{考试具体时间}')) STORED,
    exam_type text GENERATED ALWAYS AS ((data #>> '{type}')) STORED,
    starts_at text GENERATED ALWAYS AS ((data #>> '{start}')) STORED,
    ends_at text GENERATED ALWAYS AS ((data #>> '{end}')) STORED,
    room text GENERATED ALWAYS AS ((data #>> '{考试地点}')) STORED,
    seat text GENERATED ALWAYS AS ((data #>> '{座位号}')) STORED,
    pending boolean GENERATED ALWAYS AS ((data #>> '{pending}')::boolean) STORED,
    UNIQUE(owner,scope,item)
);
CREATE TABLE IF NOT EXISTS academic.grades (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    owner bigint NOT NULL REFERENCES school_identity ON DELETE CASCADE,
    scope text NOT NULL, item text NOT NULL, data jsonb NOT NULL,
    revision integer NOT NULL DEFAULT 1, checked_at timestamptz NOT NULL DEFAULT now(),
    kind text GENERATED ALWAYS AS ((data #>> '{kind}')) STORED,
    course_code text GENERATED ALWAYS AS ((data #>> '{course,课程代码}')) STORED,
    course_name text GENERATED ALWAYS AS ((data #>> '{course,课程名称}')) STORED,
    department text GENERATED ALWAYS AS ((data #>> '{course,开课院系}')) STORED,
    credits text GENERATED ALWAYS AS ((data #>> '{course,学分}')) STORED,
    grade text GENERATED ALWAYS AS ((data #>> '{course,成绩}')) STORED,
    total_grade text GENERATED ALWAYS AS ((data #>> '{course,总成绩}')) STORED,
    final_grade text GENERATED ALWAYS AS ((data #>> '{course,最终成绩}')) STORED,
    attempt text GENERATED ALWAYS AS ((data #>> '{course,补考重修标记}')) STORED,
    submitted text GENERATED ALWAYS AS ((data #>> '{course,成绩提交时间}')) STORED,
    counts_for_gpa text GENERATED ALWAYS AS ((data #>> '{course,参与学分绩}')) STORED,
    UNIQUE(owner,scope,item), UNIQUE(owner,id)
);
CREATE TABLE IF NOT EXISTS academic.gpa_statistics (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    owner bigint NOT NULL REFERENCES school_identity ON DELETE CASCADE,
    scope text NOT NULL, item text NOT NULL, data jsonb NOT NULL,
    revision integer NOT NULL DEFAULT 1, checked_at timestamptz NOT NULL DEFAULT now(),
    start_term text GENERATED ALWAYS AS ((data #>> '{from}')) STORED,
    end_term text GENERATED ALWAYS AS ((data #>> '{to}')) STORED,
    average numeric GENERATED ALWAYS AS ((data #>> '{average_text}')::numeric) STORED,
    rank_position integer GENERATED ALWAYS AS ((data #>> '{rank,0}')::integer) STORED,
    rank_total integer GENERATED ALWAYS AS ((data #>> '{rank,1}')::integer) STORED,
    exam_points numeric GENERATED ALWAYS AS ((data #>> '{exam_points}')::numeric) STORED,
    exam_credits numeric GENERATED ALWAYS AS ((data #>> '{exam_credits}')::numeric) STORED,
    failed_credits numeric GENERATED ALWAYS AS ((data #>> '{failed_non_exam_credits}')::numeric) STORED,
    calculated_terms integer GENERATED ALWAYS AS ((data #>> '{calculated_terms}')::integer) STORED,
    UNIQUE(owner,scope,item)
);
CREATE TABLE IF NOT EXISTS academic.gpa_details (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    owner bigint NOT NULL REFERENCES school_identity ON DELETE CASCADE,
    scope text NOT NULL, item text NOT NULL, data jsonb NOT NULL,
    revision integer NOT NULL DEFAULT 1, checked_at timestamptz NOT NULL DEFAULT now(),
    term text GENERATED ALWAYS AS ((data #>> '{term}')) STORED,
    course_code text GENERATED ALWAYS AS ((data #>> '{code}')) STORED,
    course_name text GENERATED ALWAYS AS ((data #>> '{name}')) STORED,
    department text GENERATED ALWAYS AS ((data #>> '{department}')) STORED,
    score text GENERATED ALWAYS AS ((data #>> '{score}')) STORED,
    credits text GENERATED ALWAYS AS ((data #>> '{credits}')) STORED,
    points text GENERATED ALWAYS AS ((data #>> '{points}')) STORED,
    UNIQUE(owner,scope,item)
);
CREATE TABLE IF NOT EXISTS academic.learning_progress (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    owner bigint NOT NULL REFERENCES school_identity ON DELETE CASCADE,
    scope text NOT NULL, item text NOT NULL, data jsonb NOT NULL,
    revision integer NOT NULL DEFAULT 1, checked_at timestamptz NOT NULL DEFAULT now(),
    required_count text GENERATED ALWAYS AS ((data #>> '{counts,0,要求门数}')) STORED,
    completed_count text GENERATED ALWAYS AS ((data #>> '{counts,0,已完成门数}')) STORED,
    required_credits text GENERATED ALWAYS AS ((data #>> '{credits,0,要求学分}')) STORED,
    completed_credits text GENERATED ALWAYS AS ((data #>> '{credits,0,已完成学分}')) STORED,
    UNIQUE(owner,scope,item)
);
CREATE TABLE IF NOT EXISTS academic.cet_scores (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    owner bigint NOT NULL REFERENCES school_identity ON DELETE CASCADE,
    scope text NOT NULL, item text NOT NULL, data jsonb NOT NULL,
    revision integer NOT NULL DEFAULT 1, checked_at timestamptz NOT NULL DEFAULT now(),
    level text GENERATED ALWAYS AS ((data #>> '{level}')) STORED,
    exam_date text GENERATED ALWAYS AS ((data #>> '{date}')) STORED,
    score integer GENERATED ALWAYS AS ((data #>> '{score}')::integer) STORED,
    UNIQUE(owner,scope,item)
);
CREATE TABLE IF NOT EXISTS academic.innovation_credits (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    owner bigint NOT NULL REFERENCES school_identity ON DELETE CASCADE,
    scope text NOT NULL, item text NOT NULL, data jsonb NOT NULL,
    revision integer NOT NULL DEFAULT 1, checked_at timestamptz NOT NULL DEFAULT now(),
    category text GENERATED ALWAYS AS ((data #>> '{category}')) STORED,
    credits text GENERATED ALWAYS AS ((data #>> '{detail,学分}')) STORED,
    approval text GENERATED ALWAYS AS ((data #>> '{detail,审核状态}')) STORED,
    completion text GENERATED ALWAYS AS ((data #>> '{detail,结题状态}')) STORED,
    UNIQUE(owner,scope,item)
);

CREATE INDEX IF NOT EXISTS exams_by_time ON academic.exam_arrangements(owner,exam_time);
CREATE INDEX IF NOT EXISTS grades_by_course ON academic.grades(owner,scope,course_code);
CREATE OR REPLACE VIEW academic.student_directory AS
SELECT s.owner, u.name AS school, p.name AS campus, c.name AS college, m.name AS major,
       b.reported_grade, b.name AS class_name, s.student_no, s.name, s.student_status,
       e.admission_grade, e.current_grade, s.checked_at
FROM academic.students s JOIN academic.enrollments e ON e.owner=s.owner AND e.valid_until IS NULL
JOIN campus.classes b ON b.id=e.class_id JOIN campus.majors m ON m.id=b.major
JOIN campus.colleges c ON c.id=m.college JOIN campus.campuses p ON p.id=c.campus
JOIN campus.schools u ON u.code=p.school;

CREATE TABLE IF NOT EXISTS campus.courses (
    id uuid PRIMARY KEY DEFAULT uuidv7(), school text NOT NULL REFERENCES campus.schools,
    term text NOT NULL, code text NOT NULL, name text NOT NULL, department text NOT NULL,
    UNIQUE(school,term,code,name,department)
);
CREATE TABLE IF NOT EXISTS academic.course_enrollments (
    owner bigint NOT NULL, grade_id uuid PRIMARY KEY, course_id uuid NOT NULL REFERENCES campus.courses,
    FOREIGN KEY(owner,grade_id) REFERENCES academic.grades(owner,id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS student_courses ON academic.course_enrollments(owner,course_id);

-- 共享结果按周和楼打包，同楼重名场地原样保留。发布整批使用单一事务。
CREATE TABLE IF NOT EXISTS campus.room_weeks (
    school text NOT NULL, campus text NOT NULL, term text NOT NULL,
    week integer NOT NULL CHECK(week BETWEEN 1 AND 53), building text NOT NULL,
    rooms jsonb NOT NULL, checked_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(school,campus,term,week,building)
);

-- 旧任务没有新表写入凭据，不能据此跳过首次采集。
ALTER TABLE school_job ADD COLUMN IF NOT EXISTS structured boolean NOT NULL DEFAULT false;
ALTER TABLE school_job ALTER COLUMN structured SET DEFAULT true;
CREATE INDEX IF NOT EXISTS structured_job_lookup ON school_job(owner,section,scope,state) WHERE structured;


-- 只从核实后的本人资料建立组织路径。校方仅返回“年级”时不推断入学或在读年级。
CREATE OR REPLACE FUNCTION academic.link_student(person bigint) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    d jsonb;
    school_code text;
    site uuid;
    faculty uuid;
    program uuid;
    group_id uuid;
BEGIN
    SELECT i.school,s.data INTO STRICT school_code,d
    FROM academic.students s JOIN school_identity i ON i.id=s.owner
    WHERE s.owner=person AND i.student=s.student_no AND i.active;
    INSERT INTO campus.schools VALUES(school_code,d->>'学校') ON CONFLICT DO NOTHING;
    INSERT INTO campus.campuses(school,name) VALUES(school_code,d->>'校区') ON CONFLICT DO NOTHING;
    SELECT id INTO STRICT site FROM campus.campuses WHERE school=school_code AND name=d->>'校区';
    INSERT INTO campus.colleges(campus,name) VALUES(site,d->>'学院') ON CONFLICT DO NOTHING;
    SELECT id INTO STRICT faculty FROM campus.colleges WHERE campus=site AND name=d->>'学院';
    INSERT INTO campus.majors(college,name) VALUES(faculty,d->>'专业') ON CONFLICT DO NOTHING;
    SELECT id INTO STRICT program FROM campus.majors WHERE college=faculty AND name=d->>'专业';
    INSERT INTO campus.classes(major,reported_grade,name)
        VALUES(program,d->>'年级',d->>'班级') ON CONFLICT DO NOTHING;
    SELECT id INTO STRICT group_id FROM campus.classes
        WHERE major=program AND reported_grade=d->>'年级' AND name=d->>'班级';
    UPDATE academic.enrollments SET valid_until=now()
        WHERE owner=person AND valid_until IS NULL AND class_id<>group_id;
    INSERT INTO academic.enrollments(owner,class_id) VALUES(person,group_id) ON CONFLICT DO NOTHING;
END $$;

CREATE OR REPLACE FUNCTION academic.link_courses(person bigint) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO campus.courses(school,term,code,name,department)
    SELECT DISTINCT i.school,g.scope,g.course_code,g.course_name,coalesce(g.department,'')
    FROM academic.grades g JOIN school_identity i ON i.id=g.owner
    JOIN campus.schools s ON s.code=i.school
    WHERE g.owner=person AND g.course_code IS NOT NULL AND g.course_name IS NOT NULL
    ON CONFLICT DO NOTHING;
    INSERT INTO academic.course_enrollments(owner,grade_id,course_id)
    SELECT g.owner,g.id,c.id FROM academic.grades g JOIN school_identity i ON i.id=g.owner
    JOIN campus.courses c ON c.school=i.school AND c.term=g.scope AND c.code=g.course_code
        AND c.name=g.course_name AND c.department=coalesce(g.department,'')
    WHERE g.owner=person ON CONFLICT(grade_id) DO UPDATE SET course_id=excluded.course_id
    WHERE academic.course_enrollments.course_id<>excluded.course_id;
END $$;
