-- 旧任务沿用单人约定，已有接单和私信按原申请归档。
ALTER TABLE errands.job ADD COLUMN capacity integer NOT NULL DEFAULT 1 CHECK (capacity BETWEEN 1 AND 10);
-- 部分接单后下架只保留履约双方访问权，其他申请人不再看到违规内容。
ALTER TABLE errands.job ADD COLUMN unlisted boolean NOT NULL DEFAULT false;
ALTER TABLE errands.application ADD COLUMN progress text CHECK (progress IN ('active','submitted','done','cancelled'));
UPDATE errands.application a SET progress=CASE
    WHEN j.state IN ('active','submitted','done') THEN j.state ELSE 'cancelled' END
FROM errands.job j WHERE a.job=j.id AND a.state='accepted';
ALTER TABLE errands.application
    ADD CONSTRAINT accepted_progress CHECK ((state='accepted')=(progress IS NOT NULL)),
    ADD UNIQUE(job,id);

ALTER TABLE errands.message ADD COLUMN application uuid;
UPDATE errands.message m SET application=a.id
FROM errands.application a WHERE a.job=m.job AND a.state='accepted';
ALTER TABLE errands.message
    ALTER COLUMN application SET NOT NULL,
    ADD FOREIGN KEY(job,application) REFERENCES errands.application(job,id) ON DELETE CASCADE,
    DROP CONSTRAINT message_job_account_nonce_key,
    ADD UNIQUE(application,account,nonce);
DROP INDEX errands.messages_by_job;
CREATE INDEX messages_by_application ON errands.message(application,id DESC);

DROP INDEX errands.one_helper;
CREATE INDEX accepted_by_job ON errands.application(job) WHERE state='accepted';

-- 报酬按人约定，商品预算仍按整单。已完成人员占用名额，已取消人员不占。
-- 截止时即时停止接单，无需定时任务。停招、满员后写回汇总状态，不因个人取消重开。
CREATE VIEW errands.status AS
SELECT j.*, a.filled, a.closed_state,
    CASE WHEN j.state IN ('pending','open') AND j.deadline<=extract(epoch FROM statement_timestamp())
         THEN coalesce(a.closed_state,'expired') ELSE j.state END AS effective_state
FROM errands.job j
CROSS JOIN LATERAL (
    SELECT (count(*) FILTER (WHERE progress<>'cancelled'))::integer filled,
           CASE WHEN bool_or(progress='active') THEN 'active'
                WHEN bool_or(progress='submitted') THEN 'submitted'
                WHEN bool_or(progress='done') THEN 'done'
                WHEN count(*)>0 THEN 'cancelled' END AS closed_state
    FROM errands.application WHERE job=j.id AND state='accepted'
) a;
