-- 仅供 test-service.ps1 的临时数据库。由 live_smoke.py 先走注册流程创建普通账号。
-- 脚本是单条原子语句，任何断言失败都不会留下部分数据。
DO $fixture$
DECLARE
    uid bigint;
    sid bigint;
    msg uuid := '00000000-0000-4000-8000-000000000901';
    today_cn date := (now() AT TIME ZONE 'Asia/Shanghai')::date;
    monday date := date_trunc('week',today_cn::timestamp)::date;
    term_name text := to_char(today_cn,'YYYY') || CASE WHEN extract(month FROM today_cn)<8 THEN '春' ELSE '秋' END;
    headline text := '本地日报：课件阅读与引用';
BEGIN
    IF current_database() <> 'aihelper_test' THEN
        RAISE EXCEPTION 'Test fixtures require aihelper_test';
    END IF;
    SELECT id INTO STRICT uid FROM app_account
      WHERE username='测试同学' AND school_subject IS NULL AND NOT disabled;
    IF EXISTS (SELECT FROM school_identity WHERE student<>'fixture-webstudent' OR account_id IS DISTINCT FROM uid)
       OR EXISTS (SELECT FROM campus.feed_source WHERE enabled AND approval IS DISTINCT FROM 'web-test-fixed')
       OR EXISTS (SELECT FROM ai_daily_source WHERE enabled AND etag IS DISTINCT FROM 'web-test-fixed') THEN
        RAISE EXCEPTION 'Expected a fresh disposable student test database';
    END IF;

    INSERT INTO school_identity(school,student,profile_id,account_id)
    VALUES('hitwh','fixture-webstudent',uuidv7(),uid)
    ON CONFLICT(school,student) DO UPDATE SET active=true
    RETURNING id INTO sid;

    INSERT INTO academic.students(owner,scope,item,data)
    VALUES(sid,'current','profile','{
        "姓名":"测试同学","学号":"fixture-webstudent","学籍状态":"在读","性别":"女",
        "学校":"哈尔滨工业大学","校区":"威海","学院":"测试学院","专业":"测试专业","班级":"测试班","年级":"2025"
    }')
    ON CONFLICT(owner) DO NOTHING;
    PERFORM academic.link_student(sid);
    INSERT INTO academic.enrollment_verification(account,subject,source,requested_at,checked_at,valid_until,gender,grade,college,enrolled)
    SELECT account,subject,'web-test-fixed',NULL,now(),now()+interval '2 hours','female','2025','测试学院',true
    FROM academic.verification_subject WHERE account=uid
    ON CONFLICT(account) DO UPDATE SET checked_at=now(),valid_until=excluded.valid_until;

    INSERT INTO academic.academic_terms(owner,current_term) VALUES(sid,term_name)
    ON CONFLICT(owner) DO UPDATE SET current_term=excluded.current_term;
    INSERT INTO academic.schedules(owner,scope,item,data)
    VALUES(sid,term_name,'第1周',jsonb_build_object(
        'term',term_name,'week','第1周',
        'dates',(SELECT jsonb_agg(to_char(monday+i,'MM/DD') ORDER BY i) FROM generate_series(0,6) AS i),
        'entries',jsonb_build_array(jsonb_build_object(
            'day',extract(isodow FROM today_cn)::int,'period','1-2','name','高等数学',
            'sessions',jsonb_build_array(jsonb_build_object('teacher','测试教师','place','A201'))
        ))))
    ON CONFLICT(owner,scope,item) DO UPDATE SET data=excluded.data,checked_at=now();
    INSERT INTO academic.exam_arrangements(owner,scope,item,data)
    VALUES(sid,term_name,'math-final',jsonb_build_object(
        '课程代码','TEST-MATH','课程名称','高等数学','考试地点','B302','座位号','12',
        '考试具体时间',to_char(today_cn+5,'YYYY-MM-DD')||' 09:00-11:00',
        'type','期末考试','start','09:00','end','11:00','pending',false))
    ON CONFLICT(owner,scope,item) DO UPDATE SET data=excluded.data,checked_at=now();

    -- 仅让真实读取视图展示本地合成记录。采集工作进程关闭，来源暂停且永不到期执行。
    UPDATE campus.feed_term SET starts=monday,ends=monday+120 WHERE school='hitwh';
    UPDATE campus.feed_source SET enabled=true,approval='web-test-fixed',
      allowed_until=now()+interval '2 hours',paused=true,next_check='infinity'
      WHERE channel='notice';
    UPDATE campus.feed_source SET checked_at=now(),success_term=monday,had_items=true
      WHERE channel='notice';
    INSERT INTO campus.feed_article(school,site,channel,external_id,term_start,published,title,publisher,link,body,facts,expires)
    VALUES('hitwh','today','notice','fixture-web-notice',monday,today_cn,'关于期末考试安排的通知','测试教务处',
      'https://example.invalid/web-notice','本地合成通知，请提前十五分钟到达考场。','{}',now()+interval '2 hours')
    ON CONFLICT(school,site,channel,external_id) DO UPDATE SET verified=now(),expires=excluded.expires;

    -- 日报读取路径会在下次核实到期时发请求，固定为 infinity 后只读此份合成快照。
    UPDATE ai_daily_source SET enabled=true,checked_at=now(),issue_date=today_cn,
      next_check='infinity',last_error=NULL,etag='web-test-fixed',
      report=jsonb_build_object(
        'date',today_cn,'title',headline,'summary','从笔记回到课件原页。','url','https://example.invalid/daily',
        'items',jsonb_build_array(jsonb_build_object(
          'id','webfixture1','title',headline,'section','头条','summary','从笔记回到课件原页。',
          'source','测试编辑部','url','','original','https://example.invalid/item'
        ))
      );
    INSERT INTO management.notice(id,actor,title,body,audience)
    VALUES(msg,'web-test-fixed','学习空间开放提醒','本地测试自习室开放至晚上九点。',
           jsonb_build_object('mode','accounts','accounts',jsonb_build_array(uid)))
    ON CONFLICT(id) DO NOTHING;
    INSERT INTO management.notice_recipient(notice,account) VALUES(msg,uid)
    ON CONFLICT(notice,account) DO UPDATE SET deleted=false,delivered=NULL,opened=NULL,favorite=false;

    IF NOT EXISTS (SELECT FROM academic.friendship_identity WHERE account=uid)
      OR NOT EXISTS (SELECT FROM academic.student_directory WHERE owner=sid)
      OR NOT EXISTS (SELECT FROM campus.feed_visible WHERE external_id='fixture-web-notice')
      OR NOT EXISTS (SELECT FROM management.notice_visible WHERE account=uid AND notice=msg)
      OR NOT EXISTS (SELECT FROM ai_daily_source WHERE issue_date=today_cn AND next_check='infinity')
      OR EXISTS (SELECT FROM campus.feed_source WHERE enabled AND (NOT paused OR next_check<>'infinity'))
      OR EXISTS (SELECT FROM school_job WHERE state IN ('queued','running','partial')) THEN
        RAISE EXCEPTION 'Student fixture visibility or isolation check failed';
    END IF;
END;
$fixture$;
