CREATE SCHEMA teams;
CREATE VIEW teams.identity AS
SELECT v.account,v.subject,coalesce(nullif(v.college,''),d.college,'') college,
 coalesce(nullif(v.grade,''),d.current_grade,d.reported_grade,'') grade,
 extract(epoch from v.valid_until)::bigint expires
FROM academic.verification_subject s JOIN academic.enrollment_verification v USING(account,subject)
LEFT JOIN academic.student_directory d ON d.owner=s.owner
WHERE v.enrolled AND v.checked_at<=now() AND v.valid_until>now();

CREATE TABLE teams.person(
 id uuid PRIMARY KEY DEFAULT uuidv7(), account bigint REFERENCES app_account ON DELETE CASCADE,
 subject bytea NOT NULL, suspended boolean NOT NULL DEFAULT false, UNIQUE(account,subject)
);
CREATE TABLE teams.room(
 id uuid PRIMARY KEY DEFAULT uuidv7(), leader uuid NOT NULL REFERENCES teams.person,
 transfer uuid, colleges text[] NOT NULL, info jsonb, draft jsonb, version uuid UNIQUE,
 note text NOT NULL DEFAULT '', hidden boolean NOT NULL DEFAULT false, closed boolean NOT NULL DEFAULT false,
 created bigint NOT NULL DEFAULT extract(epoch from now()), finish bigint NOT NULL,
 seats int NOT NULL DEFAULT 1, pin bigint
);
CREATE INDEX team_feed ON teams.room(((info->>'deadline')::bigint),id) WHERE NOT hidden AND NOT closed AND info IS NOT NULL;
CREATE INDEX team_finish ON teams.room(finish);
CREATE TABLE teams.member(
 room uuid REFERENCES teams.room ON DELETE CASCADE, person uuid REFERENCES teams.person,
 profile jsonb NOT NULL, since_seq bigint NOT NULL DEFAULT 0, seen bigint NOT NULL DEFAULT 0,
 confirmed bigint, muted boolean NOT NULL DEFAULT false, PRIMARY KEY(room,person)
);
CREATE INDEX team_membership ON teams.member(person,room);
CREATE TABLE teams.request(
 id uuid PRIMARY KEY DEFAULT uuidv7(), room uuid REFERENCES teams.room ON DELETE CASCADE,
 person uuid REFERENCES teams.person, state text NOT NULL DEFAULT 'pending', profile jsonb NOT NULL,
 detail jsonb NOT NULL, reason text NOT NULL DEFAULT ''
);
CREATE UNIQUE INDEX team_waiting ON teams.request(room,person) WHERE state='pending';
CREATE INDEX team_history ON teams.request(person,id DESC);
CREATE TABLE teams.post(
 seq bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, room uuid REFERENCES teams.room ON DELETE CASCADE,
 author uuid REFERENCES teams.person, name text NOT NULL, kind text NOT NULL, nonce uuid NOT NULL,
 body bytea NOT NULL, reply bigint, created bigint NOT NULL DEFAULT extract(epoch from now()),
 UNIQUE(room,author,nonce)
);
CREATE INDEX team_posts ON teams.post(room,kind,seq DESC);
CREATE TABLE teams.alert(
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, person uuid REFERENCES teams.person, room uuid REFERENCES teams.room ON DELETE CASCADE,
 label text NOT NULL
);
CREATE INDEX team_alerts ON teams.alert(person,id DESC);
CREATE TABLE teams.report(
 id uuid PRIMARY KEY DEFAULT uuidv7(), room uuid, reporter uuid, target uuid, evidence text, reason text,
 created timestamptz DEFAULT now(), done boolean NOT NULL DEFAULT false
);
CREATE FUNCTION teams.tell(who uuid,r uuid,msg text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
 IF msg<>'' THEN INSERT INTO teams.alert(person,room,label) VALUES(who,r,msg); END IF;
 PERFORM pg_notify('youpu_live',account||':teams') FROM teams.person WHERE id=who;
END $$;
CREATE FUNCTION teams.broadcast(r uuid,msg text) RETURNS void LANGUAGE sql AS $$
 SELECT teams.tell(person,r,msg) FROM teams.member WHERE room=r
$$;
CREATE FUNCTION teams.publish(r uuid,p jsonb) RETURNS void LANGUAGE plpgsql AS $$
DECLARE prev jsonb;
BEGIN
 SELECT info INTO prev FROM teams.room WHERE id=r FOR UPDATE;
 UPDATE teams.room SET info=p,draft=NULL,version=NULL,note='',finish=(p->>'end')::bigint WHERE id=r;
 IF prev IS DISTINCT FROM p AND prev IS NOT NULL THEN
    UPDATE teams.member SET confirmed=NULL WHERE room=r;
    PERFORM teams.broadcast(r,'队伍安排已更新，请核对待办');
 END IF;
END $$;
CREATE FUNCTION teams.moderate(i uuid,act text,why text) RETURNS boolean LANGUAGE plpgsql AS $$
DECLARE t teams.room; f teams.report;
BEGIN
 IF act IN ('approve','return') THEN
  SELECT * INTO t FROM teams.room WHERE version=i AND NOT hidden AND finish>extract(epoch from now()) FOR UPDATE;
  IF NOT FOUND THEN RETURN false; END IF;
  IF act='approve' THEN
    IF (t.draft->>'deadline')::bigint<=extract(epoch from now()) OR t.seats>(t.draft->>'capacity')::int THEN RETURN false; END IF;
    PERFORM teams.publish(t.id,t.draft);
  ELSE UPDATE teams.room SET note=why,version=NULL WHERE id=t.id;
  END IF;
  PERFORM teams.tell(t.leader,t.id,CASE WHEN act='approve' THEN '招募审核通过' ELSE '招募已退回' END);
 ELSIF act IN ('hide','dismiss','suspend') THEN
  UPDATE teams.report SET done=true WHERE id=i AND NOT done RETURNING * INTO f;
  IF NOT FOUND THEN RETURN false; END IF;
  IF act='hide' THEN
    UPDATE teams.room SET hidden=true,finish=least(finish,extract(epoch from now())::bigint) WHERE id=f.room;
    PERFORM teams.broadcast(f.room,'队伍已下架');
  ELSIF act='suspend' THEN
    UPDATE teams.person SET suspended=true WHERE id=f.target;
    UPDATE teams.room SET hidden=true,finish=least(finish,extract(epoch from now())::bigint) WHERE leader=f.target;
    PERFORM teams.tell(f.target,f.room,'');
  END IF;
 ELSE RETURN false; END IF;
 RETURN true;
END $$;

CREATE FUNCTION teams.card(t teams.room) RETURNS jsonb LANGUAGE sql STABLE AS $$
 SELECT coalesce(t.info,'{}')||jsonb_build_object('id',t.id,'colleges',t.colleges,'count',t.seats,
 'captain','队长·'||right(t.leader::text,5),'closed',t.closed,'finish',t.finish,'created',t.created)
$$;
CREATE FUNCTION teams.command(me uuid,r uuid,b jsonb,cipher bytea) RETURNS jsonb
LANGUAGE plpgsql SET search_path=teams,pg_catalog AS $$
DECLARE
 op text:=b->>'op'; t room; m member; a request; leader_ok boolean; joined boolean;
 stamp bigint:=floor(extract(epoch from clock_timestamp())); target uuid:=(b->>'target')::uuid;
 p jsonb:=b->'info'; scope text[]; available boolean; msg text; n bigint; ref post; uid uuid;
BEGIN
 IF op='create' THEN
    scope:=ARRAY(SELECT DISTINCT jsonb_array_elements_text(b->'colleges'));
    IF NOT scope <@ ARRAY(SELECT c.name FROM campus.colleges c JOIN campus.campuses s ON s.id=c.campus WHERE s.school='hitwh') THEN RETURN NULL; END IF;
    INSERT INTO room(leader,colleges,finish) VALUES(me,scope,(p->>'end')::bigint) RETURNING id INTO r;
    INSERT INTO member(room,person,profile) VALUES(r,me,b->'profile');
 END IF;
 -- Only the target room serializes admission, transfer, chat sequence and closure.
 SELECT * INTO t FROM room WHERE id=r AND NOT hidden FOR UPDATE;
 IF NOT FOUND THEN RETURN NULL; END IF;
 stamp:=floor(extract(epoch from clock_timestamp()));
 IF t.finish<=stamp THEN RETURN NULL; END IF;
 SELECT * INTO m FROM member WHERE room=r AND person=me;
 joined:=FOUND; leader_ok:=t.leader=me;
 available:=t.info IS NOT NULL AND NOT t.closed AND stamp<(t.info->>'deadline')::bigint;
 IF NOT joined AND (t.info IS NULL OR (cardinality(t.colleges)>0 AND NOT EXISTS(
   SELECT FROM identity i JOIN person u USING(account,subject) WHERE u.id=me AND i.college=ANY(t.colleges)))) THEN RETURN NULL; END IF;
 CASE
 WHEN op IN ('create','edit') AND leader_ok THEN
    IF (p->>'deadline')::bigint<=stamp OR (p->>'capacity')::int<t.seats OR (t.info IS NOT NULL AND t.info->>'kind'<>p->>'kind') THEN RETURN NULL; END IF;
    IF (b->>'review')::boolean THEN
      UPDATE room SET draft=p,version=uuidv7(),note='',finish=CASE WHEN info IS NULL THEN (p->>'end')::bigint ELSE finish END WHERE id=r;
    ELSE PERFORM publish(r,p); END IF;
 WHEN op='cancelDraft' AND leader_ok AND t.draft IS NOT NULL THEN
    IF t.info IS NULL THEN DELETE FROM room WHERE id=r;
    ELSE UPDATE room SET draft=NULL,version=NULL,note='' WHERE id=r; END IF;
 WHEN op='apply' AND NOT joined AND available AND t.seats<(t.info->>'capacity')::int THEN
    INSERT INTO request(room,person,profile,detail)
    SELECT r,me,b->'profile',jsonb_build_object('college',i.college,'grade',i.grade,'role',b->>'role','experience',b->>'experience','note',b->>'note')
    FROM identity i JOIN person u USING(account,subject) WHERE u.id=me ON CONFLICT DO NOTHING;
    IF NOT FOUND THEN RETURN NULL; END IF;
    PERFORM tell(t.leader,r,'收到入队申请');
 WHEN op='withdraw' AND available THEN
    UPDATE request SET state='withdrawn' WHERE room=r AND person=me AND state='pending' AND id=target;
    IF NOT FOUND THEN RETURN NULL; END IF;
    PERFORM tell(t.leader,r,'申请已撤回');
 WHEN op IN ('accept','reject') AND leader_ok AND available THEN
    SELECT * INTO a FROM request WHERE room=r AND id=target AND state='pending';
    IF NOT FOUND THEN RETURN NULL; END IF;
    IF op='accept' THEN
      IF t.seats>=(t.info->>'capacity')::int OR NOT EXISTS(SELECT FROM identity i JOIN person u USING(account,subject)
       WHERE u.id=a.person AND NOT u.suspended AND (cardinality(t.colleges)=0 OR i.college=ANY(t.colleges))) THEN RETURN NULL; END IF;
      SELECT coalesce(max(seq),0) INTO n FROM post WHERE room=r AND kind='chat';
      INSERT INTO member(room,person,profile,since_seq,seen) VALUES(r,a.person,a.profile,n,n);
      UPDATE room SET seats=seats+1 WHERE id=r;
      UPDATE request SET state='accepted' WHERE id=target;
      PERFORM tell(a.person,r,'入队申请已通过');
      IF t.seats+1=(t.info->>'capacity')::int THEN
        PERFORM broadcast(r,'队伍已满员');
        PERFORM tell(person,r,'已转候补') FROM request WHERE room=r AND state='pending';
      ELSE PERFORM broadcast(r,'新队友已加入'); END IF;
    ELSE
      UPDATE request SET state='rejected',reason=coalesce(b->>'reason','') WHERE id=target;
      PERFORM tell(a.person,r,'入队申请未通过');
    END IF;
 WHEN op='leave' AND joined AND NOT leader_ok OR op='remove' AND leader_ok AND target<>me THEN
    uid:=CASE WHEN op='leave' THEN me ELSE target END;
    DELETE FROM member WHERE room=r AND person=uid;
    IF NOT FOUND THEN RETURN NULL; END IF;
    UPDATE room SET seats=seats-1,transfer=CASE WHEN transfer=uid THEN NULL ELSE transfer END WHERE id=r;
    PERFORM tell(uid,r,CASE WHEN op='leave' THEN '已退出队伍' ELSE '已被移出队伍' END);
    PERFORM broadcast(r,'成员离队，请查看候补');
    IF available THEN PERFORM tell(person,r,'有空位，等待审批') FROM request WHERE room=r AND state='pending'; END IF;
 WHEN op='transfer' AND leader_ok AND target<>me AND EXISTS(SELECT FROM member WHERE room=r AND person=target) THEN
    UPDATE room SET transfer=target WHERE id=r;
    PERFORM tell(target,r,'请确认接任队长');
 WHEN op='handover' AND joined AND t.transfer=me THEN
    UPDATE room SET leader=me,transfer=NULL WHERE id=r;
    PERFORM broadcast(r,'队长已变更');
 WHEN op IN ('stop','end') AND leader_ok THEN
    UPDATE room SET closed=true,finish=CASE WHEN op='end' THEN stamp ELSE finish END,draft=NULL,version=NULL WHERE id=r;
    PERFORM tell(person,r,'招募已结束') FROM request WHERE room=r AND state='pending';
    UPDATE request SET state='expired' WHERE room=r AND state='pending';
    PERFORM broadcast(r,CASE WHEN op='end' THEN '队伍已解散，请处理关联待办' ELSE '已停止招募' END);
 WHEN op IN ('board','chat','pin') AND joined AND (op<>'pin' OR leader_ok) THEN
    IF b->>'reply' IS NOT NULL THEN
      SELECT * INTO ref FROM post WHERE room=r AND seq=(b->>'reply')::bigint AND kind=op AND (kind<>'chat' OR seq>m.since_seq);
      IF NOT FOUND THEN RETURN NULL; END IF;
    END IF;
    INSERT INTO post(room,author,name,kind,nonce,body,reply) VALUES(r,me,m.profile->>'nickname',op,(b->>'nonce')::uuid,cipher,ref.seq)
     ON CONFLICT DO NOTHING RETURNING seq INTO n;
    IF FOUND THEN
      IF op='pin' THEN
        UPDATE room SET pin=n WHERE id=r;
        UPDATE member SET confirmed=CASE WHEN person=me THEN n ELSE NULL END WHERE room=r;
        PERFORM broadcast(r,'队长更新了公告');
      ELSE
        PERFORM tell(person,r,CASE WHEN op='chat' AND NOT muted THEN '群聊有新消息' WHEN ref.author=person AND op='board' THEN '有人回复了留言' ELSE '' END)
          FROM member WHERE room=r AND person<>me;
      END IF;
    END IF;
 WHEN op='confirm' AND joined AND t.pin=(b->>'seq')::bigint THEN
    UPDATE member SET confirmed=t.pin WHERE room=r AND person=me;
    PERFORM tell(t.leader,r,'');
 WHEN op='mute' AND joined THEN
    UPDATE member SET muted=NOT muted WHERE room=r AND person=me;
 WHEN op='report' THEN
    uid:=t.leader;msg:=t.info::text;
    IF b->>'seq' IS NOT NULL AND joined THEN
      SELECT * INTO ref FROM post WHERE seq=(b->>'seq')::bigint AND room=r AND (kind<>'chat' OR seq>m.since_seq);
      IF NOT FOUND THEN RETURN NULL; END IF;
      uid:=ref.author;msg:=b->>'evidence';
    ELSIF target IS NOT NULL AND joined THEN
      SELECT person,profile->>'nickname' INTO uid,msg FROM member WHERE room=r AND person=target;
      IF NOT FOUND AND leader_ok THEN SELECT person,detail::text INTO uid,msg FROM request WHERE room=r AND id=target; END IF;
      IF uid IS NULL THEN RETURN NULL; END IF;
    END IF;
    INSERT INTO report(room,reporter,target,evidence,reason) VALUES(r,me,uid,msg,b->>'reason');
 ELSE RETURN NULL;
 END CASE;
 RETURN jsonb_build_object('id',r,'pending',coalesce((b->>'review')::boolean,false));
END $$;


-- Same transaction as public changes. Chat, seen cursors and pins never invalidate discovery.
CREATE TABLE teams.generation(singleton boolean PRIMARY KEY CHECK(singleton), token uuid NOT NULL);
INSERT INTO teams.generation VALUES(true,uuidv7());
CREATE FUNCTION teams.invalidate() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 UPDATE teams.generation SET token=uuidv7();
 RETURN NULL;
END $$;
CREATE TRIGGER team_changed AFTER INSERT OR UPDATE OF leader,info,hidden,closed,finish,seats OR DELETE ON teams.room
 FOR EACH STATEMENT EXECUTE FUNCTION teams.invalidate();
CREATE INDEX team_latest ON teams.room(created DESC,id) WHERE NOT hidden AND NOT closed AND info IS NOT NULL;
CREATE INDEX team_start ON teams.room(((info->>'start')::bigint),id) WHERE NOT hidden AND NOT closed AND info IS NOT NULL;
