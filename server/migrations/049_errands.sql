-- 校内委托与组队、商品和 AI 委托分别授权。金额仅记录双方约定，不代收付。
CREATE SCHEMA errands;
CREATE TABLE errands.job (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    owner bigint NOT NULL REFERENCES app_account(id),
    subject bytea NOT NULL,
    category text NOT NULL CHECK(category IN ('跑腿','搬运','代购','辅导','其他')),
    title text NOT NULL CHECK(char_length(title) BETWEEN 1 AND 40),
    body text NOT NULL CHECK(char_length(body) BETWEEN 1 AND 500),
    area text NOT NULL CHECK(char_length(area) BETWEEN 1 AND 40),
    reward int NOT NULL CHECK(reward BETWEEN 0 AND 100000),
    budget int NOT NULL CHECK(budget BETWEEN 0 AND 100000 AND (category='代购' OR budget=0)),
    instant boolean NOT NULL CHECK(NOT instant OR category IN ('跑腿','代购')),
    deadline bigint NOT NULL,
    state text NOT NULL DEFAULT 'pending' CHECK(state IN
        ('pending','open','rejected','active','submitted','done','cancelled','removed')),
    reason text NOT NULL DEFAULT '',
    created timestamptz NOT NULL DEFAULT now(),
    version uuid NOT NULL DEFAULT uuidv7(),
    nonce uuid NOT NULL,
    UNIQUE(owner,subject,nonce)
);
CREATE INDEX job_hall ON errands.job(created DESC) WHERE state='open';
CREATE INDEX job_mine ON errands.job(owner,created DESC);

CREATE TABLE errands.application (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    job uuid NOT NULL REFERENCES errands.job ON DELETE CASCADE,
    account bigint NOT NULL REFERENCES app_account(id),
    subject bytea NOT NULL,
    note text NOT NULL DEFAULT '' CHECK(char_length(note)<=120),
    state text NOT NULL DEFAULT 'pending' CHECK(state IN ('pending','accepted','declined','withdrawn')),
    created timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX application_mine ON errands.application(account,job,created DESC);
CREATE UNIQUE INDEX one_application ON errands.application(job,account) WHERE state IN ('pending','accepted');
CREATE UNIQUE INDEX one_helper ON errands.application(job) WHERE state='accepted';

CREATE TABLE errands.message (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    job uuid NOT NULL REFERENCES errands.job ON DELETE CASCADE,
    account bigint NOT NULL REFERENCES app_account(id),
    body bytea NOT NULL,
    nonce uuid NOT NULL,
    created timestamptz NOT NULL DEFAULT now(),
    UNIQUE(job,account,nonce)
);
CREATE INDEX messages_by_job ON errands.message(job,id DESC);

CREATE TABLE errands.report (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    job uuid NOT NULL REFERENCES errands.job,
    account bigint NOT NULL REFERENCES app_account(id),
    reason text NOT NULL CHECK(char_length(reason) BETWEEN 1 AND 150),
    created timestamptz NOT NULL DEFAULT now(),
    done boolean NOT NULL DEFAULT false,
    post_version text NOT NULL,
    UNIQUE(job,account)
);
