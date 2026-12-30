-- 保留旧服务使用的六类视图。新版按审核端声明的类别返回混合列表。
CREATE VIEW management.mobile_review_queue AS
SELECT kind,id,version,created FROM management.review_queue
UNION ALL
SELECT 'errand',j.id,j.version::text,j.created FROM errands.job j
WHERE j.state='pending' AND j.deadline>extract(epoch FROM now())
  AND EXISTS (SELECT FROM academic.verification_subject v WHERE v.account=j.owner AND v.subject=j.subject);

CREATE VIEW management.mobile_report_queue AS
SELECT kind,id,version,reason,title,created,state,post_kind,post_id,post_version
FROM management.report_queue
UNION ALL
SELECT 'errand',r.id,r.xmin::text,r.reason,'任务委托举报 · '||j.title,r.created,'pending','errand',r.job,r.post_version
FROM errands.report r JOIN errands.job j ON j.id=r.job AND j.version::text=r.post_version WHERE NOT r.done;

CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OF state OR DELETE ON errands.job
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
CREATE TRIGGER review_changed AFTER INSERT OR UPDATE OR DELETE ON errands.report
FOR EACH ROW EXECUTE FUNCTION management.review_changed();
