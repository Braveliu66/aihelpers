CREATE SCHEMA friendship;
CREATE TABLE friendship.settings (
    singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),
    config jsonb NOT NULL
);
INSERT INTO friendship.settings(config) VALUES ($config$
{
 "version": 1,
 "threshold": 70,
 "relaxed": 50,
 "friendWeights": [
  35,
  30,
  15,
  10,
  10
 ],
 "partnerWeights": [
  30,
  25,
  15,
  15,
  15
 ],
 "skipWeeks": 12,
 "revealMinute": 1200,
 "closeBefore": 30,
 "decisionHours": 72,
 "items": [
  {"id":"q1","dimension":"values","text":"朋友之间你更重视什么？","options":["稳定陪伴","共同成长","新鲜体验"]},
  {"id":"q2","dimension":"communication","text":"相处时你更喜欢？","options":["主动分享","耐心倾听","两者都喜欢"]},
  {"id":"q3","dimension":"expectations","text":"你喜欢的联系频率？","options":["偶尔聊聊","每周几次","每天分享"]},
  {"id":"q4","dimension":"pace","text":"周末一般怎么过？","options":["随心安排","大致计划","提前计划"]},
  {"id":"q5","dimension":"communication","text":"朋友遇到烦心事时，你会？","options":["安静陪伴","先听对方需要","一起想办法"]},
  {"id":"q6","dimension":"values","text":"面对新的挑战时你偏好？","options":["稳妥推进","平衡取舍","大胆尝试"]},
  {"id":"q7","dimension":"expectations","text":"好朋友之间需要多少独处时间？","options":["经常一起","适度独处","充分独处"]},
  {"id":"q8","dimension":"communication","text":"遇到分歧时你倾向于？","options":["马上沟通","等双方准备好","先独自冷静"]},
  {"id":"q9","dimension":"pace","text":"你更享受一天中的？","options":["清晨","午后","夜晚"]},
  {"id":"q10","dimension":"values","text":"遇到不同观点时你最希望？","options":["互相尊重","交换理由","一起求证"]},
  {"id":"q11","dimension":"expectations","text":"你最期待的友情是？","options":["分享日常","一起体验","深入交流"]},
  {"id":"q12","dimension":"pace","text":"你喜欢怎样推进目标？","options":["享受过程","阶段回顾","按计划打卡"]},
  {"id":"q13","dimension":"communication","text":"收到很长的消息你喜欢？","options":["分段回复","想好再答","找机会当面说"]},
  {"id":"q14","dimension":"values","text":"收获一个空闲下午，你想？","options":["好好休息","和朋友一起","探索新事物"]},
  {"id":"q15","dimension":"pace","text":"要去一座新城市，你会？","options":["到处走走","挑几个地方","做详细攻略"]},
  {"id":"q16","dimension":"expectations","text":"你希望怎样被鼓励？","options":["听我倾诉","肯定进步","给出建议"]},
  {"id":"q17","dimension":"values","text":"挑选社团时更在意？","options":["相处氛围","共同爱好","学习机会"]},
  {"id":"q18","dimension":"communication","text":"和新朋友熟悉起来你会？","options":["先听听看","从兴趣开始","主动找话题"]},
  {"id":"q19","dimension":"pace","text":"你偏好的聚会规模？","options":["两人","小圈子","热闹的大聚会"]},
  {"id":"q20","dimension":"expectations","text":"约好活动后希望？","options":["保留弹性","提前确认","严格准时"]}
 ],
 "weeklyQuestion": "最近有什么小事让你觉得开心？",
 "weeklyOptions": [
  "发现了一首喜欢的歌",
  "完成了一个小目标",
  "和朋友分享了一顿饭",
  "看到了漂亮的晚霞"
 ],
 "activities": [
  {"id":"自习","name":"自习","category":"学习"},
  {"id":"考研","name":"考研","category":"学习"},
  {"id":"四六级","name":"四六级","category":"学习"},
  {"id":"考公","name":"考公","category":"学习"},
  {"id":"期末复习","name":"期末复习","category":"学习"},
  {"id":"badminton","name":"羽毛球","category":"运动"},
  {"id":"篮球","name":"篮球","category":"运动"},
  {"id":"跑步","name":"跑步","category":"运动"},
  {"id":"健身","name":"健身","category":"运动"},
  {"id":"乒乓球","name":"乒乓球","category":"运动"},
  {"id":"饭搭子","name":"饭搭子","category":"美食"},
  {"id":"探店","name":"探店","category":"美食"},
  {"id":"游戏","name":"游戏","category":"娱乐"},
  {"id":"电影","name":"电影","category":"娱乐"},
  {"id":"桌游","name":"桌游","category":"娱乐"},
  {"id":"唱歌","name":"唱歌","category":"娱乐"},
  {"id":"摄影","name":"摄影","category":"出行"},
  {"id":"散步","name":"散步","category":"出行"},
  {"id":"骑行","name":"骑行","category":"出行"},
  {"id":"周末出游","name":"周末出游","category":"出行"},
  {"id":"编程","name":"编程","category":"成长"},
  {"id":"科研","name":"科研","category":"成长"},
  {"id":"竞赛","name":"竞赛","category":"成长"},
  {"id":"英语口语","name":"英语口语","category":"成长"},
  {"id":"音乐","name":"音乐","category":"兴趣"},
  {"id":"绘画","name":"绘画","category":"兴趣"},
  {"id":"乐器","name":"乐器","category":"兴趣"},
  {"id":"阅读","name":"阅读","category":"兴趣"},
  {"id":"校园志愿活动","name":"校园志愿活动","category":"其他"},
  {"id":"社团活动","name":"社团活动","category":"其他"}
 ],
 "tags": [
  "自习",
  "考研",
  "四六级",
  "考公",
  "期末复习",
  "羽毛球",
  "篮球",
  "跑步",
  "健身",
  "乒乓球",
  "饭搭子",
  "探店",
  "游戏",
  "电影",
  "桌游",
  "唱歌",
  "摄影",
  "散步",
  "骑行",
  "周末出游",
  "编程",
  "科研",
  "竞赛",
  "英语口语",
  "音乐",
  "绘画",
  "乐器",
  "阅读",
  "校园志愿活动",
  "社团活动",
  "享受运动",
  "轻松娱乐",
  "共同进步",
  "长期坚持",
  "互相监督",
  "随缘体验",
  "真诚",
  "尊重",
  "包容",
  "独立",
  "稳定",
  "共同成长",
  "分享生活",
  "人工智能",
  "旅行",
  "美食",
  "运动",
  "学习",
  "社交",
  "慢热",
  "主动分享",
  "喜欢倾听",
  "喜欢深入交流",
  "尊重独处时间",
  "喜欢独处",
  "及时沟通",
  "偶尔联系",
  "每天分享",
  "规律",
  "适度",
  "随性",
  "有计划",
  "早起",
  "晚睡"
 ]
}
$config$::jsonb);

-- 学籍信息始终只读。私有草稿、已审公开文字与授权标签分开。
CREATE TABLE friendship.profile (
    account bigint PRIMARY KEY REFERENCES app_account ON DELETE CASCADE,
    public_id uuid UNIQUE NOT NULL DEFAULT gen_random_uuid(),
    nickname text NOT NULL DEFAULT ('同学'||upper(left(gen_random_uuid()::text,6))),
    avatar text NOT NULL DEFAULT 'avatar_01',
    intro text NOT NULL DEFAULT '',
    draft jsonb NOT NULL DEFAULT '{}',
    paused boolean NOT NULL DEFAULT false,
    suspended boolean NOT NULL DEFAULT false,
    revision bigint NOT NULL DEFAULT 1
);
CREATE VIEW friendship.people AS
 SELECT i.account,i.school,i.gender,i.grade,i.college,p.public_id,p.nickname,p.avatar
 FROM academic.friendship_identity i JOIN friendship.profile p USING(account)
 WHERE NOT p.paused AND NOT p.suspended AND i.school='hitwh' AND i.gender IN ('male','female');
CREATE TABLE friendship.answer (
    account bigint PRIMARY KEY REFERENCES friendship.profile ON DELETE CASCADE,
    version int NOT NULL, answers jsonb NOT NULL
);
CREATE TABLE friendship.activity_preference (
    account bigint PRIMARY KEY REFERENCES friendship.profile ON DELETE CASCADE,
    activities jsonb NOT NULL
);
CREATE TABLE friendship.portrait (
    account bigint PRIMARY KEY REFERENCES friendship.profile ON DELETE CASCADE,
    revision bigint NOT NULL, data jsonb NOT NULL
);
CREATE TABLE friendship.consent (
    id uuid PRIMARY KEY DEFAULT uuidv7(), account bigint REFERENCES friendship.profile ON DELETE CASCADE,
    purpose text NOT NULL, categories jsonb NOT NULL, at timestamptz NOT NULL DEFAULT now(),
    revoked timestamptz
);
CREATE TABLE friendship.round (
    id date PRIMARY KEY, cutoff timestamptz NOT NULL, reveal_at timestamptz NOT NULL,
    config jsonb NOT NULL, state text NOT NULL DEFAULT 'open',
    duration_ms bigint, failures integer NOT NULL DEFAULT 0
);
CREATE TABLE friendship.registration (
    account bigint REFERENCES friendship.profile ON DELETE CASCADE,
    round_id date REFERENCES friendship.round,
    data jsonb NOT NULL, card jsonb NOT NULL, revision bigint NOT NULL,
    PRIMARY KEY(round_id,account)
);
CREATE TABLE friendship.match (
    id uuid PRIMARY KEY DEFAULT uuidv7(), a bigint NOT NULL REFERENCES friendship.profile,
    b bigint NOT NULL REFERENCES friendship.profile, round_id date NOT NULL REFERENCES friendship.round,
    result jsonb NOT NULL, reveal_at timestamptz NOT NULL, expires timestamptz NOT NULL,
    void boolean NOT NULL DEFAULT false, reminded boolean NOT NULL DEFAULT false, CHECK (a<b),
    UNIQUE(id,round_id)
);
CREATE INDEX ON friendship.match(a,b,round_id);
CREATE TABLE friendship.match_member (
    match_id uuid, account bigint REFERENCES friendship.profile,
    round_id date, decision text NOT NULL DEFAULT 'pending' CHECK(decision IN ('pending','accept','decline')),
    PRIMARY KEY(round_id,account), FOREIGN KEY(match_id,round_id) REFERENCES friendship.match(id,round_id)
);
CREATE INDEX ON friendship.match_member(match_id);
CREATE TABLE friendship.block (
    account bigint REFERENCES friendship.profile, peer bigint REFERENCES friendship.profile,
    PRIMARY KEY(account,peer),CHECK(account<>peer)
);
CREATE TABLE friendship.review (
    id uuid PRIMARY KEY DEFAULT uuidv7(),account bigint REFERENCES friendship.profile,
    kind text NOT NULL, round_id date, content jsonb NOT NULL,
    state text NOT NULL DEFAULT 'pending', created timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON friendship.review(account,kind,state);
CREATE TABLE friendship.report (
    id uuid PRIMARY KEY DEFAULT uuidv7(),account bigint REFERENCES friendship.profile,
    peer bigint REFERENCES friendship.profile,reason text NOT NULL,evidence text,
    state text NOT NULL DEFAULT 'pending',reply text,appeal text,created timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE friendship.feedback (
    match_id uuid REFERENCES friendship.match,account bigint REFERENCES friendship.profile,
    rating int NOT NULL CHECK(rating BETWEEN 1 AND 5),comment text,met boolean,
    PRIMARY KEY(match_id,account)
);
CREATE TABLE friendship.model_request(
    id uuid PRIMARY KEY DEFAULT uuidv7(), account bigint REFERENCES friendship.profile,
    at timestamptz NOT NULL DEFAULT now(),state text NOT NULL DEFAULT 'pending'
);
